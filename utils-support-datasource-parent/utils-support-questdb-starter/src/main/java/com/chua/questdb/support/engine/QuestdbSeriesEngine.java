package com.chua.questdb.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.datasource.series.SeriesEngine;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.questdb.support.client.QuestdbHttpClient;
import com.chua.questdb.support.client.QuestdbWriter;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.Set;

/**
 * 基于 QuestDB 的时序存储实现（{@link SeriesEngine} SPI，别名 {@code questdb}）。
 *
 * <p><b>写入</b>：官方 Sender（ILP over HTTP），measurement = {@code target}，
 * tag = {@code monitor_id}，每个指标名一个数值列，设计时间戳列由 QuestDB 自动创建为
 * {@code timestamp}。每次 {@link #writePoint} 同步刷写，保证失败可见、不静默丢点。</p>
 *
 * <p><b>查询 / 指标发现 / 保留期清理</b>：经 HTTP {@code /exec} 执行 SQL，
 * 结果按 JSON 解析；曲线在 Java 侧按统一窗口均值降采样
 * （{@link SeriesEngine#downsample}），与 DataSource / Parquet / GreptimeDB 实现同一聚合语义。</p>
 *
 * <p>HTTP 与 ILP 两条通道统一由 {@link QuestdbHttpClient} / {@link QuestdbWriter} 承载，
 * 与 {@link QuestdbEngine} 共用同一份连接与鉴权逻辑。</p>
 *
 * <h2>SPI 配置</h2>
 * <pre>{@code
 * Properties props = new Properties();
 * props.setProperty("url", "http://127.0.0.1:9000");   // 必填，QuestDB HTTP 地址
 * props.setProperty("token", "xxx");                    // 可选，HTTP 鉴权 token
 * props.setProperty("username", "admin");               // 可选，与 password 成对使用
 * props.setProperty("password", "secret");
 * SeriesEngine engine = ServiceProvider.of(SeriesEngine.class).getNewExtension("questdb", props);
 * }</pre>
 *
 * <p>{@code database} 属性会被忽略：QuestDB 以表为存储单元，没有 InfluxDB 式的数据库概念。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi("questdb")
public class QuestdbSeriesEngine implements SeriesEngine, AutoCloseable {

    /**
     * 引擎标识（与配置 {@code monitor.timeseries.engine} 对应）
     */
    private static final String ENGINE_NAME = "questdb";

    /**
     * 监控目标 tag 列名
     */
    private static final String TAG_MONITOR_ID = "monitor_id";

    /**
     * ILP 自动创建的设计时间戳列名
     */
    private static final String DEFAULT_TIMESTAMP_COLUMN = "timestamp";

    /**
     * 单次曲线返回点数上限
     */
    private static final int MAX_SERIES_POINTS = 1440;

    /**
     * 数值列类型集合：只有数值列才可能是指标
     */
    private static final Set<String> NUMERIC_TYPES =
            Set.of("DOUBLE", "FLOAT", "LONG", "INT", "SHORT", "BYTE");

    /**
     * HTTP 查询通道
     */
    private final QuestdbHttpClient httpClient;

    /**
     * ILP 写入通道
     */
    private final QuestdbWriter writer;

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
     * @param properties 配置：url（必填）、token、username、password（可选）
     */
    public QuestdbSeriesEngine(Properties properties) {
        this(properties == null ? null : properties.getProperty("url"),
                properties == null ? null : properties.getProperty("token"),
                properties == null ? null : properties.getProperty("username"),
                properties == null ? null : properties.getProperty("password"));
    }

    /**
     * 通过完整参数构造引擎。
     *
     * @param url      QuestDB HTTP 地址
     * @param token    HTTP 鉴权 token
     * @param username HTTP 鉴权用户名
     * @param password HTTP 鉴权密码
     */
    public QuestdbSeriesEngine(String url, String token, String username, String password) {
        this.httpClient = new QuestdbHttpClient(url, token, username, password);
        this.writer = new QuestdbWriter(this.httpClient.address(), token, username, password);
        this.configured = this.httpClient.isConfigured();
        if (!configured) {
            log.warn("[SeriesEngine] QuestdbSeriesEngine 不可用：url 未配置");
        }
    }

    @Override
    public String engine() {
        return ENGINE_NAME;
    }

    @Override
    public boolean isAvailable() {
        return configured && !closed && writer.isAvailable();
    }

    @Override
    public void writePoint(String target, Long monitorId, String metricName, double value, long timestamp) {
        if (target == null || monitorId == null || metricName == null) {
            throw new IllegalArgumentException("时序写入缺少必填参数: target/monitorId/metricName");
        }
        if (!SqlName.isWord(target) || !SqlName.isWord(metricName)) {
            throw new IllegalArgumentException("非法标识符 target=" + target + " metric=" + metricName);
        }
        if (!isAvailable()) {
            throw new IllegalStateException("QuestDB 引擎不可用（未配置或已关闭），拒绝写入 target="
                    + target + " metric=" + metricName);
        }
        writer.writePoint(target, TAG_MONITOR_ID, String.valueOf(monitorId),
                metricName, value, timestamp);
    }

    @Override
    public List<String> metrics(String target, Long monitorId) {
        if (target == null) {
            throw new IllegalArgumentException("时序指标发现缺少必填参数: target");
        }
        if (!SqlName.isWord(target)) {
            throw new IllegalArgumentException("非法 target: " + target);
        }
        if (!isAvailable()) {
            return List.of();
        }
        JsonNode probe = probe(target, monitorId);
        if (probe == null) {
            return List.of();
        }
        List<String> found = numericColumns(probe, true);
        Collections.sort(found);
        return found;
    }

    @Override
    public List<List<Object>> series(String target, Long monitorId, String metricName, int hours, String window) {
        if (target == null || monitorId == null) {
            throw new IllegalArgumentException("时序查询缺少必填参数: target/monitorId");
        }
        if (!SqlName.isWord(target)) {
            throw new IllegalArgumentException("非法 target: " + target);
        }
        if (metricName != null && !SqlName.isWord(metricName)) {
            throw new IllegalArgumentException("非法 metricName: " + metricName);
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
        String timestampColumn = resolveTimestampColumn(target);
        long nowMs = System.currentTimeMillis();
        long startMs = nowMs - (long) hours * 3600_000L;
        // target/metric 已 SqlName.isWord 白名单校验，timestampColumn 为库内元数据，monitorId 为 Long，无注入面
        String sql = "SELECT \"" + timestampColumn + "\", \"" + metric + "\" FROM \"" + target
                + "\" WHERE \"" + TAG_MONITOR_ID + "\" = '" + monitorId + "' AND \"" + timestampColumn
                + "\" >= '" + QuestdbHttpClient.toIso(startMs) + "' AND \"" + timestampColumn
                + "\" <= '" + QuestdbHttpClient.toIso(nowMs) + "'";
        JsonNode response = httpClient.exec(sql, true);
        if (response == null) {
            return List.of();
        }
        List<Object[]> points = toPoints(response);
        return SeriesEngine.downsample(points, SeriesEngine.windowMillis(window), MAX_SERIES_POINTS);
    }

    @Override
    public int purge(String target, Long monitorId, String metricName, long beforeMillis) {
        if (target == null) {
            throw new IllegalArgumentException("时序清理缺少必填参数: target");
        }
        if (!SqlName.isWord(target)) {
            throw new IllegalArgumentException("非法 target: " + target);
        }
        if (metricName != null && !SqlName.isWord(metricName)) {
            throw new IllegalArgumentException("非法 metricName: " + metricName);
        }
        if (!isAvailable()) {
            return 0;
        }
        String timestampColumn = resolveTimestampColumn(target);
        StringBuilder sql = new StringBuilder("DELETE FROM \"").append(target)
                .append("\" WHERE \"").append(timestampColumn).append("\" < '")
                .append(QuestdbHttpClient.toIso(beforeMillis)).append('\'');
        if (monitorId != null) {
            sql.append(" AND \"").append(TAG_MONITOR_ID).append("\" = '").append(monitorId).append('\'');
        }
        JsonNode response = httpClient.exec(sql.toString(), true);
        if (response == null) {
            // 表不存在 = 没有可清理的数据
            return 0;
        }
        // QuestDB 的 DELETE 不返回受影响行数，只能如实回报 -1（已清理、无法精确统计），
        // 绝不能返回 0——那会让调用方误以为「后端不支持清理」而放弃保留期策略
        log.info("[SeriesEngine] QuestDB 保留期清理 target={} monitor={} metric={} before={}（删除条数不可统计）",
                target, monitorId, metricName, beforeMillis);
        return -1;
    }

    /**
     * 探测某 target 下某监控目标的表结构样本。
     */
    private JsonNode probe(String target, Long monitorId) {
        StringBuilder sql = new StringBuilder("SELECT * FROM \"").append(target).append('"');
        if (monitorId != null) {
            sql.append(" WHERE \"").append(TAG_MONITOR_ID).append("\" = '").append(monitorId).append('\'');
        }
        sql.append(" LIMIT 1");
        return httpClient.exec(sql.toString(), true);
    }

    /**
     * 解析本次查询唯一对应的指标名：无数据 null，多个指标抛异常并列出候选。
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
     * 解析 target 的设计时间戳列名。
     */
    private String resolveTimestampColumn(String target) {
        // target 已在 series()/purge() 入口经 SqlName.isWord 白名单校验，无外部输入
        JsonNode response = httpClient.exec("SELECT * FROM \"" + target + "\" LIMIT 1", true);
        if (response == null) {
            return DEFAULT_TIMESTAMP_COLUMN;
        }
        JsonNode columns = response.get("columns");
        JsonNode designated = response.get("timestamp");
        if (columns != null && designated != null && designated.isInt()) {
            int index = designated.asInt();
            if (index >= 0 && index < columns.size()) {
                JsonNode name = columns.get(index).get("name");
                if (name != null && !name.asText().isEmpty()) {
                    return name.asText();
                }
            }
        }
        if (columns != null) {
            for (JsonNode column : columns) {
                if ("TIMESTAMP".equalsIgnoreCase(column.path("type").asText())) {
                    return column.path("name").asText(DEFAULT_TIMESTAMP_COLUMN);
                }
            }
        }
        return DEFAULT_TIMESTAMP_COLUMN;
    }

    /**
     * 从响应中提取指标列名（数值类型 + 样本行非空）。
     */
    private List<String> numericColumns(JsonNode response, boolean rowScoped) {
        List<String> result = Wraps.list();
        JsonNode columns = response.get("columns");
        if (columns == null) {
            return result;
        }
        JsonNode dataset = response.get("dataset");
        JsonNode sampleRow = dataset != null && dataset.isArray() && !dataset.isEmpty()
                ? dataset.get(0) : null;
        for (int i = 0; i < columns.size(); i++) {
            JsonNode column = columns.get(i);
            if (!NUMERIC_TYPES.contains(column.path("type").asText().toUpperCase())) {
                continue;
            }
            if (rowScoped && sampleRow != null && sampleRow.get(i) != null && sampleRow.get(i).isNull()) {
                continue;
            }
            JsonNode name = column.get("name");
            if (name != null && !name.asText().isEmpty()) {
                result.add(name.asText());
            }
        }
        return result;
    }

    /**
     * 把 {@code [时间戳, 指标值]} 两列数据集展平为点列表。
     */
    private List<Object[]> toPoints(JsonNode response) {
        List<Object[]> points = Wraps.list();
        JsonNode dataset = response.get("dataset");
        if (dataset == null || !dataset.isArray()) {
            return points;
        }
        int dropped = 0;
        for (JsonNode row : dataset) {
            Long ts = row.size() > 0 ? toEpochMillis(row.get(0)) : null;
            JsonNode value = row.size() > 1 ? row.get(1) : null;
            if (ts != null && value != null && value.isNumber()) {
                points.add(new Object[]{ts, value.doubleValue()});
            } else {
                dropped++;
            }
        }
        // 坏点被静默丢弃会让曲线残缺却看起来像「没数据」，必须留下可观测痕迹
        if (dropped > 0) {
            log.warn("[SeriesEngine] 丢弃无法解析的 QuestDB 点 target={} 丢弃={} 保留={}",
                    response.path("query").asText(""), dropped, points.size());
        }
        return points;
    }

    /**
     * 将时间单元格转换为毫秒时间戳（ISO 字符串或 epoch 微秒数字）。
     */
    private Long toEpochMillis(JsonNode cell) {
        if (cell == null) {
            return null;
        }
        if (cell.isTextual()) {
            try {
                return Instant.parse(cell.asText()).toEpochMilli();
            } catch (RuntimeException e) {
                return null;
            }
        }
        if (cell.isNumber()) {
            return cell.asLong() / 1000L;
        }
        return null;
    }

    /**
     * 关闭底层资源：先标记关闭态，再释放写入器与 HTTP 客户端。
     */
    @Override
    public void close() {
        closed = true;
        writer.close();
        httpClient.close();
    }
}