package com.chua.sonnetdb.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.datasource.series.SeriesEngine;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.sonnetdb.support.client.SonnetdbClient;
import com.chua.sonnetdb.support.client.SonnetdbException;
import com.chua.sonnetdb.support.client.SonnetdbSettings;
import com.chua.sonnetdb.support.client.SonnetdbSqlResult;
import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

/**
 * 基于 SonnetDB 的时序存储实现（{@link SeriesEngine} SPI，别名 {@code sonnetdb}）。
 *
 * <p><b>写入</b>：走 InfluxDB 兼容的行协议 {@code POST /write?db=}（SonnetDB 设备接入通道），
 * measurement = {@code target}、tag = {@code monitor_id}、指标名 = 数值 field、时间戳精度毫秒；
 * 行协议会按需创建 / 扩展 measurement schema，不要求先手工建表。</p>
 *
 * <p><b>查询 / 指标发现 / 保留期清理</b>：走 SQL 数据面 {@code POST /v1/db/{db}/sql}；
 * 曲线在 Java 侧按统一窗口均值降采样（{@link SeriesEngine#downsample}），
 * 与 DataSource / InfluxDB / QuestDB 实现同一聚合语义。</p>
 *
 * <p>时间列固定为行协议写入的 {@code time}，tag 列固定 {@code monitor_id}；
 * 即本引擎只读取自己写入的 measurement 形状。</p>
 *
 * <h2>SPI 配置</h2>
 * <pre>{@code
 * Properties props = new Properties();
 * props.setProperty("url", "http://127.0.0.1:5080/metrics"); // 必填，路径首段即库名
 * props.setProperty("database", "metrics");                   // 可选，显式库名优先
 * props.setProperty("token", "xxx");                          // 可选，Bearer token
 * props.setProperty("username", "admin");                     // 可选，与 password 成对走 Basic
 * props.setProperty("password", "secret");
 * SeriesEngine engine = ServiceProvider.of(SeriesEngine.class).getNewExtension("sonnetdb", props);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("sonnetdb")
public class SonnetdbSeriesEngine implements SeriesEngine, AutoCloseable {

    /**
     * 引擎标识（与配置 {@code monitor.timeseries.engine} 对应）
     */
    private static final String ENGINE_NAME = "sonnetdb";

    /**
     * 监控目标 tag 列名
     */
    private static final String TAG_MONITOR_ID = "monitor_id";

    /**
     * 行协议写入的时间列名
     */
    private static final String COLUMN_TIME = "time";

    /**
     * 单次曲线返回点数上限
     */
    private static final int MAX_SERIES_POINTS = 1440;

    /**
     * HTTP 客户端
     */
    private final SonnetdbClient client;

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
     * @param properties 配置：url（必填）、database、token、username、password（可选）
     */
    public SonnetdbSeriesEngine(Properties properties) {
        this(toSettings(properties));
    }

    /**
     * 通过连接配置构造引擎。
     *
     * @param settings 连接配置
     */
    public SonnetdbSeriesEngine(SonnetdbSettings settings) {
        SonnetdbSettings resolved = settings;
        if (resolved != null && StringUtils.isBlank(resolved.database())) {
            // 时序数据面必须按库寻址：缺库时按明确异常提示，不静默改寻址
            log.warn("[SeriesEngine] SonnetdbSeriesEngine 未配置数据库名，写入/查询将显式失败");
        }
        this.client = SonnetdbClient.of(resolved);
        this.configured = resolved != null && resolved.isConfigured() && resolved.database() != null;
        if (!configured) {
            log.warn("[SeriesEngine] SonnetdbSeriesEngine 不可用：url 或 database 未配置");
        }
    }

    /**
     * 便捷构造：地址（可带库路径）+ token。
     *
     * @param url   服务端地址
     * @param token Bearer token，可空
     */
    public SonnetdbSeriesEngine(String url, String token) {
        this(SonnetdbSettings.of(url, null, token));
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
            throw new IllegalStateException("SonnetDB 时序引擎不可用（未配置或已关闭），拒绝写入 target="
                    + target + " metric=" + metricName);
        }
        // 行协议：measurement,tag=value field=value timestamp；target/metric 已过裸词白名单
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
            sql.append(" WHERE ").append(TAG_MONITOR_ID).append(" = ").append(quote(String.valueOf(monitorId)));
        }
        sql.append(" LIMIT 1");
        SonnetdbSqlResult sample;
        try {
            sample = client.sql(sql.toString());
        } catch (SonnetdbException e) {
            // 指标发现是配套能力：measurement 尚未创建（服务端报 sql_error）等同「无数据」
            log.debug("[SeriesEngine] SonnetDB 指标发现无结果 target={} monitor={}: {}", target, monitorId,
                    e.getMessage());
            return List.of();
        }
        if (!sample.hasRows()) {
            return List.of();
        }
        // 指标发现按「样本行里是数值的列」判定：行协议写入的数值 field 会在 NDJSON 中还原成 JSON number
        List<Object> row = sample.rows().get(0);
        Set<String> numeric = new LinkedHashSet<>();
        for (int i = 0; i < sample.columns().size() && i < row.size(); i++) {
            String column = sample.columns().get(i);
            if (isStructuralColumn(column)) {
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
        // 指标维度是强约束：一条曲线只能对应一个指标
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
        SonnetdbSqlResult result = client.sql(sql);
        List<Object[]> points = Wraps.list(result.rows().size());
        for (List<Object> row : result.rows()) {
            if (row.size() < 2 || !(row.get(0) instanceof Number ts) || !(row.get(1) instanceof Number value)) {
                continue;
            }
            points.add(new Object[]{ts, value});
        }
        return SeriesEngine.downsample(points, SeriesEngine.windowMillis(window), MAX_SERIES_POINTS);
    }

    /**
     * 保留期清理：删除时间点之前的行。
     *
     * <p>SonnetDB 时序行内多字段共存（同一 {@code time} + {@code monitor_id} 的一行含全部指标），
     * 因此清理按「时间点整行」执行，与 QuestDB 实现同口径；{@code metricName} 只做合法性校验，
     * 不参与过滤（按指标剔除单列会破坏同行的其它指标）。</p>
     *
     * @param target       目标 measurement
     * @param monitorId    监控目标标识；null 表示该 measurement 下全部目标
     * @param metricName   指标名；仅校验，不参与过滤
     * @param beforeMillis 删除该毫秒时间戳之前的点
     * @return 删除点数；服务端未回报行数时返回 -1（已执行、无法精确统计）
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
            sql.append(" AND ").append(TAG_MONITOR_ID).append(" = ").append(quote(String.valueOf(monitorId)));
        }
        int affected = client.sql(sql.toString()).recordsAffected();
        if (affected > 0) {
            return affected;
        }
        // 服务端未回报行数：如实回报「已清理、条数不可统计」，不能返回 0（0 = 后端不支持清理）
        log.info("[SeriesEngine] SonnetDB 保留期清理 target={} monitor={} metric={} before={}（删除条数不可统计）",
                target, monitorId, metricName, beforeMillis);
        return -1;
    }

    /**
     * 关闭底层客户端；关闭后拒绝后续写入，查询返回空结果。
     */
    @Override
    public void close() {
        closed = true;
        client.close();
    }

    /**
     * 解析本次查询唯一对应的指标名：无数据返回 null，多个指标抛异常并列出候选。
     *
     * @param target    目标 measurement
     * @param monitorId 监控目标标识
     * @return 指标名；无数据返回 null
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
     * 结构列（时间、tag）不参与指标发现。
     *
     * @param column 列名
     * @return 结构列返回 true
     */
    private static boolean isStructuralColumn(String column) {
        return column != null
                && (COLUMN_TIME.equalsIgnoreCase(column) || TAG_MONITOR_ID.equalsIgnoreCase(column));
    }

    /**
     * 行协议数值格式化：始终带小数点（避免同一 field 先写整型再写浮点造成 schema 冲突），
     * 且不用科学计数法。
     *
     * @param value 指标值
     * @return 行协议数值文本
     */
    private static String formatValue(double value) {
        return BigDecimal.valueOf(value).toPlainString();
    }

    /**
     * SQL 字符串字面量（单引号转义）。
     *
     * @param text 原文
     * @return 字面量
     */
    private static String quote(String text) {
        return '\'' + text.replace("'", "''") + '\'';
    }

    /**
     * 从 SPI 属性构造连接配置。
     *
     * @param properties 配置
     * @return 连接配置
     */
    private static SonnetdbSettings toSettings(Properties properties) {
        if (properties == null) {
            throw new IllegalArgumentException("SonnetDB SeriesEngine 缺少配置（url 必填）");
        }
        return new SonnetdbSettings(
                properties.getProperty("url"),
                properties.getProperty("database"),
                properties.getProperty("token"),
                properties.getProperty("username"),
                properties.getProperty("password"),
                null, null);
    }
}
