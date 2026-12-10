package com.chua.greptimedb.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.datasource.series.SeriesEngine;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.greptimedb.support.client.GreptimeJdbcClient;
import com.chua.greptimedb.support.client.GreptimeJdbcClient.JdbcResult;
import lombok.extern.slf4j.Slf4j;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 基于 GreptimeDB 的时序存储实现（{@link SeriesEngine} SPI，别名 {@code greptimedb}）。
 *
 * <p>GreptimeDB 本身就是时序数据库，因此这里不做「查明细 + Java 降采样」，而是把窗口聚合
 * 下推成 {@code date_bin(interval, ts, origin) + AVG(value)}，只回聚合点。</p>
 *
 * <h2>存储模型</h2>
 * 一个 {@code target} 一张表，建表语句固定为：
 * <pre>
 * CREATE TABLE IF NOT EXISTS &lt;target&gt; (
 *   ts          TIMESTAMP TIME INDEX,
 *   monitor_id  BIGINT,
 *   metric      VARCHAR,
 *   value       DOUBLE,
 *   PRIMARY KEY (monitor_id, metric)
 * )
 * </pre>
 * {@code TIME INDEX} 是 GreptimeDB 的必需时间列；{@code PRIMARY KEY} 把
 * {@code (monitor_id, metric)} 声明为 tag，从而以「同 tag + 同时间戳」为覆盖键，
 * 避免不同指标在同一毫秒互相覆盖。
 *
 * <h2>SPI 配置</h2>
 * <pre>{@code
 * Properties props = new Properties();
 * props.setProperty("url", "127.0.0.1:4001");   // gRPC 端点或完整 jdbc:mysql://... 地址
 * props.setProperty("database", "public");
 * props.setProperty("username", "");            // 无鉴权可留空
 * props.setProperty("password", "");
 * SeriesEngine engine = ServiceProvider.of(SeriesEngine.class).getNewExtension("greptimedb", props);
 * }</pre>
 *
 * <p><b>写入与查询都走 MySQL 协议（4002 端口）</b>：与 {@link GreptimeDbEngine} 的查询通道一致，
 * 由 {@link GreptimeJdbcClient} 负责连接复用与失效重建；gRPC ingester 仍归
 * {@link GreptimeDbEngine#write(io.greptime.models.Table)} 使用。</p>
 *
 * <h2>未实测说明</h2>
 * 本机没有 GreptimeDB 实例：{@code date_bin} 聚合与 {@code PRIMARY KEY} 建表语句
 * 按 GreptimeDB 文档口径编写，<b>真实链路属未实测</b>；单元测试只验证 SQL 拼装、
 * 结果映射与错误分支（用替身替换外部数据库）。
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("greptimedb")
public class GreptimeDbSeriesEngine implements SeriesEngine, AutoCloseable {

    /**
     * 引擎标识
     */
    private static final String ENGINE_NAME = "greptimedb";

    /**
     * 单次曲线返回点数上限（SQL 已按窗口聚合，这里只做兜底抽样）
     */
    private static final int MAX_SERIES_POINTS = 1440;

    /**
     * 建表模板；表名经 {@link SqlName#isWord(String)} 校验后替换
     */
    private static final String CREATE_TABLE_SQL =
            "CREATE TABLE IF NOT EXISTS %s ("
                    + "ts TIMESTAMP TIME INDEX, "
                    + "monitor_id BIGINT, "
                    + "metric VARCHAR, "
                    + "value DOUBLE, "
                    + "PRIMARY KEY (monitor_id, metric))";

    /**
     * JDBC 客户端（MySQL 协议）
     */
    private final GreptimeJdbcClient client;

    /**
     * 是否可用
     */
    private final boolean available;

    /**
     * 是否已关闭
     */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * 已确认存在的表（避免每个采集点都执行一次 CREATE TABLE IF NOT EXISTS）
     */
    private final Set<String> ensuredTables = ConcurrentHashMap.newKeySet();

    /**
     * 通过 SPI 配置构造引擎。
     *
     * @param properties 配置：url（必填，端点或 jdbc URL）、database、username、password
     */
    public GreptimeDbSeriesEngine(Properties properties) {
        this(properties == null ? null : properties.getProperty("url"),
                properties == null ? null : properties.getProperty("database"),
                properties == null ? null : properties.getProperty("username"),
                properties == null ? null : properties.getProperty("password"));
    }

    /**
     * 通过完整参数构造引擎（SPI 配置路径）。
     *
     * @param url      gRPC 端点（如 {@code 127.0.0.1:4001}）或完整 {@code jdbc:mysql://...}
     * @param database 数据库名（可为空，缺省 public）
     * @param username 用户名（空表示无鉴权）
     * @param password 密码
     */
    public GreptimeDbSeriesEngine(String url, String database, String username, String password) {
        GreptimeJdbcClient created = null;
        if (StringUtils.isNotBlank(url)) {
            try {
                String jdbcUrl = url.trim().startsWith("jdbc:")
                        ? url.trim()
                        : GreptimeJdbcClient.jdbcUrlFromEndpoint(url, database);
                created = new GreptimeJdbcClient(jdbcUrl, username, password);
            } catch (RuntimeException e) {
                log.error("[SeriesEngine] GreptimeDbSeriesEngine 初始化失败 url={}", url, e);
            }
        } else {
            log.warn("[SeriesEngine] GreptimeDbSeriesEngine 不可用：url 未配置");
        }
        this.client = created;
        this.available = created != null;
    }

    /**
     * 通过注入已有 JDBC 客户端构造引擎（宿主复用连接，或测试替换外部数据库）。
     *
     * <p>本类不拥有该客户端的生命周期之外的额外资源，但 {@link #close()} 会关闭它——
     * 它与引擎同生共死，请勿在多处共享同一实例。</p>
     *
     * @param client GreptimeDB JDBC 客户端
     */
    public GreptimeDbSeriesEngine(GreptimeJdbcClient client) {
        this.client = client;
        this.available = client != null;
        if (!available) {
            log.warn("[SeriesEngine] GreptimeDbSeriesEngine 不可用：JDBC 客户端为空");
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
        requireIdentifier(target, "target");
        requireIdentifier(metricName, "metricName");
        if (!isAvailable()) {
            throw new IllegalStateException("GreptimeDbSeriesEngine 不可用（未配置连接或已关闭）");
        }
        ensureTable(target);
        String sql = "INSERT INTO " + target + " (ts, monitor_id, metric, value) VALUES (?, ?, ?, ?)";
        try {
            client.update(sql, List.of(new Timestamp(timestamp), monitorId, metricName, value));
        } catch (Exception e) {
            // 表结构被外部改动等场景：让下次写入重新执行一次建表
            ensuredTables.remove(target);
            throw new IllegalStateException("GreptimeDB 时序写入失败 target=" + target
                    + " metric=" + metricName + ": " + e.getMessage(), e);
        }
    }

    @Override
    public List<String> metrics(String target, Long monitorId) {
        if (target == null) {
            throw new IllegalArgumentException("时序指标发现缺少必填参数: target");
        }
        requireIdentifier(target, "target");
        if (!isAvailable()) {
            return List.of();
        }
        String sql = "SELECT DISTINCT metric FROM " + target
                + (monitorId == null ? "" : " WHERE monitor_id = ?");
        try {
            JdbcResult result = monitorId == null
                    ? client.query(sql, List.of())
                    : client.query(sql, List.of(monitorId));
            List<String> found = Wraps.list(result.rows().size());
            for (Object[] row : result.rows()) {
                if (row.length > 0 && row[0] != null) {
                    found.add(String.valueOf(row[0]));
                }
            }
            found.sort(String::compareTo);
            return found;
        } catch (Exception e) {
            if (isMissingTable(e)) {
                return List.of();
            }
            throw new IllegalStateException("GreptimeDB 指标发现失败 target=" + target + ": " + e.getMessage(), e);
        }
    }

    @Override
    public List<List<Object>> series(String target, Long monitorId, String metricName, int hours, String window) {
        if (target == null || monitorId == null) {
            throw new IllegalArgumentException("时序查询缺少必填参数: target/monitorId");
        }
        requireIdentifier(target, "target");
        if (metricName != null) {
            requireIdentifier(metricName, "metricName");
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
        // windowSeconds 由已校验入参换算而来（long），无注入面；target/metric 已过白名单
        String sql = "SELECT date_bin(INTERVAL '" + windowSeconds + " SECOND', ts,"
                + " TIMESTAMP '1970-01-01 00:00:00') AS bucket, AVG(value) AS avg_value FROM "
                + target + " WHERE monitor_id = ? AND metric = ? AND ts >= ? AND ts <= ?"
                + " GROUP BY bucket ORDER BY bucket ASC";
        try {
            JdbcResult result = client.query(sql, List.of(monitorId, metric,
                    new Timestamp(startMs), new Timestamp(nowMs)));
            List<List<Object>> curve = Wraps.list(result.rows().size());
            for (Object[] row : result.rows()) {
                Long bucket = row.length > 0 ? toEpochMillis(row[0]) : null;
                Object value = row.length > 1 ? row[1] : null;
                if (bucket != null && value instanceof Number number) {
                    List<Object> point = Wraps.list(2);
                    point.add(bucket);
                    point.add(number.doubleValue());
                    curve.add(point);
                }
            }
            return sample(curve);
        } catch (Exception e) {
            if (isMissingTable(e)) {
                return List.of();
            }
            throw new IllegalStateException("GreptimeDB 曲线查询失败 target=" + target + ": " + e.getMessage(), e);
        }
    }

    @Override
    public int purge(String target, Long monitorId, String metricName, long beforeMillis) {
        if (target == null) {
            throw new IllegalArgumentException("时序清理缺少必填参数: target");
        }
        requireIdentifier(target, "target");
        if (metricName != null) {
            requireIdentifier(metricName, "metricName");
        }
        if (!isAvailable()) {
            return 0;
        }
        StringBuilder sql = new StringBuilder("DELETE FROM ").append(target).append(" WHERE ts < ?");
        List<Object> params = Wraps.list();
        params.add(new Timestamp(beforeMillis));
        if (monitorId != null) {
            sql.append(" AND monitor_id = ?");
            params.add(monitorId);
        }
        if (metricName != null) {
            sql.append(" AND metric = ?");
            params.add(metricName);
        }
        try {
            int deleted = client.update(sql.toString(), params);
            log.info("[SeriesEngine] GreptimeDB 保留期清理 target={} monitor={} metric={} before={} 删除={}",
                    target, monitorId, metricName, beforeMillis, deleted);
            return deleted;
        } catch (Exception e) {
            if (isMissingTable(e)) {
                return 0;
            }
            throw new IllegalStateException("GreptimeDB 时序清理失败 target=" + target + ": " + e.getMessage(), e);
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        if (client != null) {
            client.close();
        }
        ensuredTables.clear();
        log.info("[SeriesEngine] GreptimeDbSeriesEngine 已关闭");
    }

    /**
     * 确保 target 对应的表存在（每个 target 只执行一次 DDL）。
     *
     * @param target 已校验的表名
     */
    private void ensureTable(String target) {
        if (ensuredTables.contains(target)) {
            return;
        }
        try {
            client.update(String.format(CREATE_TABLE_SQL, target), List.of());
            ensuredTables.add(target);
        } catch (Exception e) {
            // 建表失败必须显式抛出：否则后续 INSERT 会因缺表反复失败且看不出根因
            throw new IllegalStateException("GreptimeDB 建表失败 target=" + target + ": " + e.getMessage(), e);
        }
    }

    /**
     * 解析唯一指标名（{@code metricName == null} 时调用）。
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
     * 超出上限时等距抽样（窗口聚合后通常远低于上限）。
     */
    private static List<List<Object>> sample(List<List<Object>> curve) {
        if (curve.size() <= MAX_SERIES_POINTS) {
            return curve;
        }
        int step = (int) Math.ceil((double) curve.size() / MAX_SERIES_POINTS);
        List<List<Object>> sampled = Wraps.list();
        for (int i = 0; i < curve.size(); i += step) {
            sampled.add(curve.get(i));
        }
        return sampled;
    }

    /**
     * 校验 SQL 标识符（表名/指标名会拼进 SQL 文本）。
     */
    private static void requireIdentifier(String value, String field) {
        if (!SqlName.isWord(value)) {
            throw new IllegalArgumentException("非法 " + field + ": " + value);
        }
    }

    /**
     * 判断异常是否为「表不存在」。
     */
    private static boolean isMissingTable(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String message = t.getMessage();
            if (message != null && (message.contains("doesn't exist")
                    || message.contains("does not exist")
                    || message.contains("Table not found")
                    || message.contains("Unknown table"))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 时间结果转毫秒时间戳（Timestamp / LocalDateTime / OffsetDateTime / Instant / Number 都兼容）。
     */
    private static Long toEpochMillis(Object value) {
        if (value instanceof Timestamp ts) {
            return ts.getTime();
        }
        if (value instanceof java.util.Date date) {
            return date.getTime();
        }
        if (value instanceof LocalDateTime ldt) {
            return ldt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        }
        if (value instanceof OffsetDateTime odt) {
            return odt.toInstant().toEpochMilli();
        }
        if (value instanceof Instant instant) {
            return instant.toEpochMilli();
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        return null;
    }

    /**
     * 状态快照（供宿主/诊断展示，不参与契约）。
     *
     * @return 状态键值对
     */
    public Map<String, Object> status() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("engine", ENGINE_NAME);
        status.put("available", isAvailable());
        status.put("tables", ensuredTables.size());
        return status;
    }
}