package com.chua.clickhouse.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.executor.SqlExecutor;
import com.chua.common.support.lang.datasource.series.SeriesEngine;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import lombok.extern.slf4j.Slf4j;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 基于 ClickHouse 的时序存储实现（{@link SeriesEngine} SPI，别名 {@code clickhouse}）。
 *
 * <h2>存储模型</h2>
 * 使用长表（EAV）结构而非宽表，以支持任意指标动态写入：
 * <pre>
 * CREATE TABLE IF NOT EXISTS monitor_metric (
 *   target      String,
 *   monitor_id  Int64,
 *   metric_name LowCardinality(String),
 *   value       Float64,
 *   ts          DateTime64(3)
 * ) ENGINE = MergeTree()
 * ORDER BY (target, monitor_id, metric_name, ts)
 * </pre>
 *
 * <p><b>宽表 vs 长表</b>：ClickHouse 官方推荐宽表（每指标一列），但时序场景指标集合不固定，
 * 宽表需 DDL 迁移；长表写入灵活、无 DDL 成本，代价是查询多一列过滤。对监控场景
 * （写入 QPS &lt; 10k/s）长表性能足够，且对调用方透明（SeriesEngine 契约不感知存储结构）。</p>
 *
 * <h2>聚合下推</h2>
 * 曲线查询直接用 ClickHouse 原生 {@code toStartOfInterval} + {@code avg} 在库侧聚合，
 * 相比 {@code DataSourceSeriesEngine} / QuestDB / InfluxDB 实现的「查回明细 + Java 降采样」，
 * 显著减少网络传输与 JVM 内存占用。{@code window} 参数映射为 {@code INTERVAL ? SECOND}。
 *
 * <h2>SPI 配置</h2>
 * <pre>{@code
 * Properties props = new Properties();
 * props.setProperty("url", "jdbc:clickhouse://127.0.0.1:8123/monitor");
 * // 或简化 HTTP 格式：props.setProperty("url", "http://127.0.0.1:8123");
 * props.setProperty("username", "default");
 * props.setProperty("password", "");
 * props.setProperty("database", "monitor");     // url 未含时的回落
 * props.setProperty("table", "monitor_metric"); // 可选，默认 monitor_metric
 * SeriesEngine engine = ServiceProvider.of(SeriesEngine.class).getNewExtension("clickhouse", props);
 * }</pre>
 *
 * <p>也支持注入已有 {@link Engine}（复用连接池），与 {@code DataSourceSeriesEngine(Engine)} 同路：
 * {@code new ClickHouseSeriesEngine(existingEngine)}。此时本类不拥有引擎生命周期。</p>
 *
 * <h2>与 monitor 装配的衔接</h2>
 * {@code SeriesEngineConfiguration} 按 {@code plugin.monitor.timeseries.engine=clickhouse}
 * 调用 {@code ServiceProvider.getNewExtension("clickhouse", props)}，传入 {@code url} /
 * {@code database} / {@code username} / {@code password}（复用
 * {@code MonitorTimeseriesProperties} 的既有字段）。
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("clickhouse")
public class ClickHouseSeriesEngine implements SeriesEngine, AutoCloseable {

    /**
     * 引擎标识（与 {@code plugin.monitor.timeseries.engine} 对应）
     */
    private static final String ENGINE_NAME = "clickhouse";

    /**
     * 单次曲线返回点数上限（超过时等距抽样）
     */
    private static final int MAX_SERIES_POINTS = 1440;

    /**
     * 默认表名
     */
    private static final String DEFAULT_TABLE = "monitor_metric";

    /**
     * 本类创建的引擎（SPI 配置路径）；注入路径为 null，关闭时不触碰外部引擎
     */
    private final Engine ownedEngine;

    /**
     * SQL 执行器
     */
    private final SqlExecutor executor;

    /**
     * 表名
     */
    private final String table;

    /**
     * 是否可用
     */
    private final boolean available;

    /**
     * 是否已关闭（关闭后 isAvailable 必须为 false）
     */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * 通过 SPI 配置构造引擎。
     *
     * <p>支持的属性键：{@code url}（必填）、{@code username}、{@code password}、
     * {@code database}（可选，url 未含时使用）、{@code table}（可选，默认 monitor_metric）。</p>
     *
     * @param properties 配置
     */
    public ClickHouseSeriesEngine(Properties properties) {
        this(properties == null ? null : properties.getProperty("url"),
                properties == null ? null : properties.getProperty("username"),
                properties == null ? null : properties.getProperty("password"),
                properties == null ? null : properties.getProperty("database"),
                properties == null ? null : properties.getProperty("table"));
    }

    /**
     * 通过完整参数构造引擎（SPI 配置路径）。
     *
     * <p>内部复用 {@link ClickHouseEngine} 已有的连接池能力，本类持有其生命周期。</p>
     *
     * @param url      ClickHouse JDBC URL 或 HTTP URL
     * @param username 用户名
     * @param password 密码
     * @param database 数据库名（当 url 未含时使用）
     * @param table    表名（null 时使用默认表）
     */
    public ClickHouseSeriesEngine(String url, String username, String password, String database, String table) {
        this.table = StringUtils.isNotBlank(table) ? table : DEFAULT_TABLE;
        if (StringUtils.isBlank(url)) {
            this.ownedEngine = null;
            this.executor = null;
            this.available = false;
            log.warn("[SeriesEngine] ClickHouseSeriesEngine 不可用：url 未配置");
            return;
        }
        Engine engine = null;
        SqlExecutor sqlExecutor = null;
        boolean ok = false;
        try {
            String[] parsed = parseJdbcUrl(url, database);
            String host = parsed[0];
            int port = Integer.parseInt(parsed[1]);
            String db = parsed[2];
            ClickHouseEngine clickHouseEngine = new ClickHouseEngine();
            clickHouseEngine.addDataSource("default", host, port, db, username, password);
            sqlExecutor = clickHouseEngine.getExecutor();
            ok = sqlExecutor != null;
            if (ok) {
                engine = clickHouseEngine;
            } else {
                log.warn("[SeriesEngine] ClickHouseSeriesEngine 不可用：SqlExecutor 为空 url={}", url);
            }
        } catch (RuntimeException e) {
            log.error("[SeriesEngine] ClickHouseSeriesEngine 初始化失败 url={}", url, e);
        }
        this.ownedEngine = engine;
        this.executor = sqlExecutor;
        this.available = ok;
    }

    /**
     * 通过注入已有 {@link Engine} 构造引擎（复用外部连接池）。
     *
     * <p>本类不拥有该引擎的生命周期，{@link #close()} 仅标记自身不可用。</p>
     *
     * @param engine 已注册 ClickHouse 数据源的引擎
     */
    public ClickHouseSeriesEngine(Engine engine) {
        this.ownedEngine = null;
        this.executor = engine != null ? engine.getExecutor() : null;
        this.table = DEFAULT_TABLE;
        this.available = this.executor != null;
        if (!available) {
            log.warn("[SeriesEngine] ClickHouseSeriesEngine 不可用：SqlExecutor 为空");
        }
    }

    @Override
    public String engine() {
        return ENGINE_NAME;
    }

    @Override
    public boolean isAvailable() {
        return available && !closed.get();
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
            throw new IllegalStateException("ClickHouseSeriesEngine 不可用（未配置或已关闭）");
        }
        String sql = String.format(
                "INSERT INTO %s (target, monitor_id, metric_name, value, ts) VALUES (?, ?, ?, ?, ?)",
                table);
        try {
            executor.execute(sql, target, monitorId, metricName, value, new Timestamp(timestamp));
        } catch (RuntimeException e) {
            log.error("[SeriesEngine] ClickHouse 写入失败 target={} metric={}", target, metricName, e);
            throw new IllegalStateException("ClickHouse 时序写入失败 target=" + target
                    + " metric=" + metricName + ": " + e.getMessage(), e);
        }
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
        String sql = monitorId == null
                ? String.format("SELECT DISTINCT metric_name FROM %s WHERE target = ?", table)
                : String.format("SELECT DISTINCT metric_name FROM %s WHERE target = ? AND monitor_id = ?", table);
        try {
            List<Map<String, Object>> rows = monitorId == null
                    ? executor.query(sql, target)
                    : executor.query(sql, target, monitorId);
            List<String> result = Wraps.list();
            for (Map<String, Object> row : rows) {
                Object name = row.get("metric_name");
                if (name != null) {
                    result.add(name.toString());
                }
            }
            result.sort(String::compareTo);
            return result;
        } catch (RuntimeException e) {
            // 表不存在属首次访问或空库，按无数据返回（与 QuestDB 实现语义一致）
            if (isTableNotExistsError(e)) {
                return List.of();
            }
            throw new IllegalStateException("ClickHouse 指标发现失败 target=" + target + ": " + e.getMessage(), e);
        }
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
        String metric = metricName != null ? metricName : resolveSingleMetric(target, monitorId);
        if (metric == null) {
            return List.of();
        }
        long nowMs = System.currentTimeMillis();
        long startMs = nowMs - (long) hours * 3600_000L;
        long windowSeconds = Math.max(1, SeriesEngine.windowMillis(window) / 1000);
        // ClickHouse 原生聚合：toStartOfInterval + avg 下推到 MergeTree 扫描，
        // 网络只回聚合点而非明细（比 Java 侧降采样省传输、省堆）
        String sql = String.format(
                "SELECT toStartOfInterval(ts, INTERVAL %d SECOND) AS bucket, avg(value) AS avg_value "
                        + "FROM %s WHERE target = ? AND monitor_id = ? AND metric_name = ? "
                        + "AND ts >= ? AND ts <= ? GROUP BY bucket ORDER BY bucket ASC",
                windowSeconds, table);
        try {
            List<Map<String, Object>> rows = executor.query(sql, target, monitorId, metric,
                    new Timestamp(startMs), new Timestamp(nowMs));
            List<List<Object>> result = Wraps.list();
            for (Map<String, Object> row : rows) {
                Long bucketMs = toEpochMillis(row.get("bucket"));
                Object valueObj = row.get("avg_value");
                if (bucketMs != null && valueObj instanceof Number) {
                    List<Object> pair = Wraps.list(2);
                    pair.add(bucketMs);
                    pair.add(((Number) valueObj).doubleValue());
                    result.add(pair);
                }
            }
            if (result.size() > MAX_SERIES_POINTS) {
                int step = (int) Math.ceil((double) result.size() / MAX_SERIES_POINTS);
                List<List<Object>> sampled = Wraps.list();
                for (int i = 0; i < result.size(); i += step) {
                    sampled.add(result.get(i));
                }
                return sampled;
            }
            return result;
        } catch (RuntimeException e) {
            if (isTableNotExistsError(e)) {
                return List.of();
            }
            throw new IllegalStateException("ClickHouse 曲线查询失败 target=" + target + ": " + e.getMessage(), e);
        }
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
        // ClickHouse 删除用 ALTER TABLE ... DELETE（轻量 DELETE FROM 仅 22.8+ 支持）
        StringBuilder sql = new StringBuilder("ALTER TABLE ").append(table)
                .append(" DELETE WHERE target = ? AND ts < ?");
        List<Object> params = Wraps.list();
        params.add(target);
        params.add(new Timestamp(beforeMillis));
        if (monitorId != null) {
            sql.append(" AND monitor_id = ?");
            params.add(monitorId);
        }
        if (metricName != null) {
            sql.append(" AND metric_name = ?");
            params.add(metricName);
        }
        try {
            // ALTER DELETE 是异步 mutation，JDBC 返回行数恒为 0；按契约返回 -1
            // 表示「已提交清理但无法精确统计」（返回 0 会被调用方误解为「后端不支持」）
            executor.execute(sql.toString(), params.toArray(new Object[0]));
            log.info("[SeriesEngine] ClickHouse 保留期清理已提交 target={} monitor={} metric={} before={}（异步 mutation，删除条数不可统计）",
                    target, monitorId, metricName, beforeMillis);
            return -1;
        } catch (RuntimeException e) {
            if (isTableNotExistsError(e)) {
                return 0;
            }
            log.error("[SeriesEngine] ClickHouse 保留期清理失败 target={} monitor={}", target, monitorId, e);
            throw new IllegalStateException("ClickHouse 时序清理失败 target=" + target + ": " + e.getMessage(), e);
        }
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            if (ownedEngine != null) {
                try {
                    ownedEngine.close();
                } catch (RuntimeException e) {
                    log.warn("[SeriesEngine] ClickHouse 引擎关闭异常: {}", e.getMessage(), e);
                }
            }
            log.info("[SeriesEngine] ClickHouseSeriesEngine 已关闭");
        }
    }

    /**
     * 解析唯一指标名（{@code metricName == null} 时调用）。
     *
     * <p>仅当该 {@code (target, monitorId)} 下恰好一个指标时返回，无指标返回 null，多指标抛异常。</p>
     */
    private String resolveSingleMetric(String target, Long monitorId) {
        List<String> found = metrics(target, monitorId);
        if (found.isEmpty()) {
            return null;
        }
        if (found.size() == 1) {
            return found.get(0);
        }
        throw new IllegalArgumentException("target=" + target + " monitor=" + monitorId
                + " 下存在多个指标 " + found + "，请显式传入 metricName");
    }

    /**
     * 判断异常是否为「表不存在」。
     */
    private static boolean isTableNotExistsError(Throwable e) {
        String msg = e.getMessage();
        return msg != null && (msg.contains("doesn't exist")
                || msg.contains("does not exist")
                || msg.contains("UNKNOWN_TABLE")
                || msg.contains("Table not found"));
    }

    /**
     * 从 JDBC/HTTP URL 解析 {@code [host, port, database]}。
     *
     * <p>实现下沉到 {@link ClickHouseEngineSupport} 与主动采集器共用，此处保留入口便于测试。</p>
     *
     * @param url      连接地址
     * @param database 配置的数据库名（可空）
     * @return 三元组 [host, port(字符串), database]
     */
    static String[] parseJdbcUrl(String url, String database) {
        return ClickHouseEngineSupport.parseJdbcUrl(url, database);
    }

    /**
     * 将 JDBC 时间对象转换为毫秒时间戳。
     */
    private static Long toEpochMillis(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Timestamp ts) {
            return ts.getTime();
        }
        if (value instanceof java.util.Date date) {
            return date.getTime();
        }
        if (value instanceof LocalDateTime ldt) {
            return ldt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        }
        if (value instanceof Instant instant) {
            return instant.toEpochMilli();
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        return null;
    }
}