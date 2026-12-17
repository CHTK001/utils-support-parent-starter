package com.chua.tdengine.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.datasource.series.SeriesEngine;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.tdengine.support.client.TdengineClient;
import com.chua.tdengine.support.client.TdengineException;
import com.chua.tdengine.support.client.TdengineResult;
import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

/**
 * 基于 TDengine 的时序存储实现（{@link SeriesEngine} SPI，别名 {@code tdengine}）。
 *
 * <p><b>写入</b>：taosAdapter 的 InfluxDB Schemaless 入口
 * {@code POST /influxdb/v1/write?db=&precision=ms}：measurement = {@code target}、
 * tag = {@code monitor_id}、指标名 = 数值 field；TDengine 按 Schemaless 规则自动建超级表/子表。</p>
 *
 * <p><b>查询 / 指标发现 / 保留期清理</b>：走 taosAdapter REST SQL（{@code POST /rest/sql/{db}}）；
 * 曲线在 Java 侧按统一窗口均值降采样（{@link SeriesEngine#downsample}）。</p>
 *
 * <p>时间列固定为 Schemaless 写入的 {@code _ts}（TDengine 3.x Schemaless 的默认时间戳列；旧版本写入的
 * {@code ts} 仅作为兼容列跳过），tag 列固定 {@code monitor_id}；
 * 即本引擎只读取自己写入的形状。真实 TDengine 实例链路未实测（本机无实例），
 * 端点与响应按 taosAdapter 公开契约实现。</p>
 *
 * <h2>SPI 配置</h2>
 * <pre>{@code
 * Properties props = new Properties();
 * props.setProperty("url", "http://127.0.0.1:6041"); // 必填，taosAdapter 地址
 * props.setProperty("database", "monitor");          // 必填
 * props.setProperty("username", "root");
 * props.setProperty("password", "taosdata");
 * SeriesEngine engine = ServiceProvider.of(SeriesEngine.class).getNewExtension("tdengine", props);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("tdengine")
public class TdengineSeriesEngine implements SeriesEngine, AutoCloseable {

    /**
     * 引擎标识
     */
    private static final String ENGINE_NAME = "tdengine";

    /**
     * 监控目标 tag 列名
     */
    private static final String TAG_MONITOR_ID = "monitor_id";

    /**
     * 时间列名（TDengine 3.x Schemaless 默认 {@code _ts}）
     */
    private static final String COLUMN_TIME = "_ts";

    /**
     * 旧版 Schemaless 可能使用的时间列名（只用于跳过，不参与查询）
     */
    private static final String LEGACY_TIME_COLUMN = "ts";

    /**
     * 单次曲线返回点数上限
     */
    private static final int MAX_SERIES_POINTS = 1440;

    /**
     * REST 客户端
     */
    private final TdengineClient client;

    /**
     * 是否已完成必要配置
     */
    private final boolean configured;

    /**
     * 是否已关闭
     */
    private volatile boolean closed;

    /**
     * 通过 SPI 配置构造引擎。
     *
     * @param properties 配置：url、database 必填，username/password 可选
     */
    public TdengineSeriesEngine(Properties properties) {
        this(properties == null ? null : properties.getProperty("url"),
                properties == null ? null : properties.getProperty("database"),
                properties == null ? null : properties.getProperty("username"),
                properties == null ? null : properties.getProperty("password"));
    }

    /**
     * 通过完整参数构造引擎。
     *
     * @param url      taosAdapter 地址
     * @param database 数据库名
     * @param username 用户名
     * @param password 密码
     */
    public TdengineSeriesEngine(String url, String database, String username, String password) {
        this.client = TdengineClient.of(url, database, username, password);
        this.configured = client.isConfigured() && client.database() != null;
        if (!configured) {
            log.warn("[SeriesEngine] TdengineSeriesEngine 不可用：url 或 database 未配置");
        }
    }

    @Override
    public String engine() {
        return ENGINE_NAME;
    }

    @Override
    public boolean isAvailable() {
        return configured && !closed;
    }

    @Override
    public void writePoint(String target, Long monitorId, String metricName, double value, long timestamp) {
        if (target == null || monitorId == null || metricName == null) {
            throw new IllegalArgumentException("时序写入缺少必填参数: target/monitorId/metricName");
        }
        if (!SqlName.isWord(target) || !SqlName.isWord(metricName)) {
            throw new IllegalArgumentException("非法标识符 target=" + target + " metric=" + metricName);
        }
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("指标值必须是有限浮点数: " + value);
        }
        if (!isAvailable()) {
            throw new IllegalStateException("TDengine 时序引擎不可用（未配置或已关闭），拒绝写入 target="
                    + target + " metric=" + metricName);
        }
        // Schemaless：measurement,tag=value field=value timestamp；target/metric 已过裸词白名单
        String line = target + ',' + TAG_MONITOR_ID + '=' + monitorId + ' '
                + metricName + '=' + formatValue(value) + ' ' + timestamp;
        client.writeLineProtocol(line, "ms");
    }

    @Override
    public List<String> metrics(String target, Long monitorId) {
        if (target == null) {
            throw new IllegalArgumentException("时序指标发现缺少必填参数: target");
        }
        SqlName.checkWord(target, "target");
        if (!isAvailable()) {
            return List.of();
        }
        StringBuilder sql = new StringBuilder("SELECT * FROM ").append(target);
        if (monitorId != null) {
            sql.append(" WHERE ").append(TAG_MONITOR_ID).append(" = ")
                    .append(quote(String.valueOf(monitorId)));
        }
        sql.append(" LIMIT 1");
        TdengineResult sample;
        try {
            sample = client.sql(sql.toString());
        } catch (TdengineException e) {
            // 超级表/子表尚未创建等同「无数据」
            log.debug("[SeriesEngine] TDengine 指标发现无结果 target={} monitor={}: {}", target, monitorId,
                    e.getMessage());
            return List.of();
        }
        if (!sample.hasRows()) {
            return List.of();
        }
        List<Object> row = sample.rows().get(0);
        Set<String> numeric = new LinkedHashSet<>();
        for (int i = 0; i < sample.columns().size() && i < row.size(); i++) {
            String column = sample.columns().get(i);
            if (COLUMN_TIME.equalsIgnoreCase(column) || LEGACY_TIME_COLUMN.equalsIgnoreCase(column)
                    || TAG_MONITOR_ID.equalsIgnoreCase(column)) {
                continue;
            }
            if (row.get(i) instanceof Number) {
                numeric.add(column);
            }
        }
        List<String> found = new ArrayList<>(numeric);
        Collections.sort(found);
        return found;
    }

    @Override
    public List<List<Object>> series(String target, Long monitorId, String metricName, int hours, String window) {
        if (target == null || monitorId == null) {
            throw new IllegalArgumentException("时序查询缺少必填参数: target/monitorId");
        }
        SqlName.checkWord(target, "target");
        if (metricName != null) {
            SqlName.checkWord(metricName, "metricName");
        }
        SeriesEngine.requirePositiveHours(hours);
        if (!isAvailable()) {
            return List.of();
        }
        String metric = metricName != null ? metricName : resolveSingleMetric(target, monitorId);
        if (metric == null) {
            return List.of();
        }
        long nowMs = System.currentTimeMillis();
        long startMs = nowMs - (long) hours * 3600_000L;
        String sql = "SELECT " + COLUMN_TIME + ", " + metric + " FROM " + target
                + " WHERE " + TAG_MONITOR_ID + " = " + quote(String.valueOf(monitorId))
                + " AND " + COLUMN_TIME + " >= " + startMs
                + " AND " + COLUMN_TIME + " <= " + nowMs
                + " ORDER BY " + COLUMN_TIME;
        List<Object[]> points = Wraps.list();
        for (List<Object> row : client.sql(sql).rows()) {
            if (row.size() < 2) {
                continue;
            }
            long ts = toEpochMillis(row.get(0));
            if (ts < 0 || !(row.get(1) instanceof Number value)) {
                continue;
            }
            points.add(new Object[]{ts, value});
        }
        return SeriesEngine.downsample(points, SeriesEngine.windowMillis(window), MAX_SERIES_POINTS);
    }

    /**
     * 保留期清理：删除时间点之前的行。
     *
     * <p>TDengine 时序行内多字段共存，清理按时间点整行执行；{@code metricName} 只做合法性校验，
     * 不参与过滤（与 QuestDB / SonnetDB 实现同口径）。</p>
     *
     * @param target       超级表/表名
     * @param monitorId    监控目标 tag；null 表示全部
     * @param metricName   指标名；仅校验
     * @param beforeMillis 删除该毫秒时间戳之前的点
     * @return 删除行数（&gt;0）；已执行但未回报返回 -1；不可用返回 0
     */
    @Override
    public int purge(String target, Long monitorId, String metricName, long beforeMillis) {
        if (target == null) {
            throw new IllegalArgumentException("时序清理缺少必填参数: target");
        }
        SqlName.checkWord(target, "target");
        if (metricName != null) {
            SqlName.checkWord(metricName, "metricName");
        }
        if (!isAvailable()) {
            return 0;
        }
        StringBuilder sql = new StringBuilder("DELETE FROM ").append(target)
                .append(" WHERE ").append(COLUMN_TIME).append(" < ").append(beforeMillis);
        if (monitorId != null) {
            sql.append(" AND ").append(TAG_MONITOR_ID).append(" = ")
                    .append(quote(String.valueOf(monitorId)));
        }
        int affected = client.sql(sql.toString()).rowsAffected();
        if (affected > 0) {
            return affected;
        }
        log.info("[SeriesEngine] TDengine 保留期清理 target={} monitor={} metric={} before={}（删除条数不可统计）",
                target, monitorId, metricName, beforeMillis);
        return -1;
    }

    /**
     * 关闭客户端。
     */
    @Override
    public void close() {
        closed = true;
        client.close();
    }

    /**
     * 解析唯一指标名：无数据返回 null，多指标抛异常并列出候选。
     *
     * @param target    目标表
     * @param monitorId 监控目标
     * @return 指标名
     */
    private String resolveSingleMetric(String target, Long monitorId) {
        List<String> found = metrics(target, monitorId);
        if (found.isEmpty()) {
            return null;
        }
        if (found.size() == 1) {
            return found.get(0);
        }
        throw new IllegalArgumentException("target=" + target + " monitor=" + monitorId + " 下存在多个指标 "
                + found + "，无法确定要查询哪条曲线；请显式传入 metricName");
    }

    /**
     * 时间列转毫秒：REST 返回 ISO-8601 字符串（{@code 2026-12-17T06:00:24.028Z}），
     * 个别客户端/驱动可能返回数值毫秒。
     *
     * @param value 时间单元格
     * @return 毫秒；无法解析返回 -1
     */
    private static long toEpochMillis(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof CharSequence text) {
            try {
                return java.time.Instant.parse(text.toString().trim()).toEpochMilli();
            } catch (RuntimeException e) {
                return -1L;
            }
        }
        return -1L;
    }

    /**
     * SQL 字符串字面量（单引号转义）；Schemaless 的 tag 落 NCHAR，按字符串比较。
     *
     * @param text 原文
     * @return 字面量
     */
    private static String quote(String text) {
        return '\'' + text.replace("'", "''") + '\'';
    }

    /**
     * 数值格式化：始终带小数点、不用科学计数法，避免同一 field 类型冲突。
     *
     * @param value 指标值
     * @return 文本
     */
    private static String formatValue(double value) {
        return BigDecimal.valueOf(value).toPlainString();
    }
}
