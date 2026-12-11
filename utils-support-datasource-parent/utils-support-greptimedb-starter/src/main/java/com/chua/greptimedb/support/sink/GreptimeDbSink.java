package com.chua.greptimedb.support.sink;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.sink.DataSink;
import com.chua.greptimedb.support.client.GreptimeJdbcClient;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Map;

/**
 * GreptimeDB Sink — 把管线数据经 MySQL 协议 {@code INSERT} 落地到时序库。
 *
 * <p>为什么走 SQL 而不是 gRPC ingester：{@code DataSink.write} 是逐条调用，
 * gRPC {@code Table} 需要按 schema 攒批，逐条建 Table 反而更贵；SQL {@code INSERT}
 * 已在 {@code GreptimeJdbcClient} 里做好连接复用与失效重建，与 {@code GreptimeDbSeriesEngine}
 * 共用同一套通道。</p>
 *
 * <p><b>前提</b>：目标表需提前创建（GreptimeDB 的自动建表只发生在 gRPC/ILP 写入路径）。
 * 表不存在时 {@link #write} 返回 {@code false} 并把服务端错误记进日志，
 * 不谎报成功、也不静默丢弃。</p>
 *
 * <h2>配置（管线 DSL 的 sink 配置，优先于实例配置）</h2>
 * <pre>
 * {"type": "greptimedb", "url": "127.0.0.1:4001", "database": "public",
 *  "username": "", "password": "", "table": "datalake_event"}
 * </pre>
 *
 * <p>未配置 {@code table} 时依次取 {@code envelope.pipelineId}、{@code datalake_event}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("greptimedb")
public class GreptimeDbSink implements DataSink {

    /**
     * 默认表名
     */
    private static final String DEFAULT_TABLE = "datalake_event";

    /**
     * JDBC 客户端（可注入，便于宿主复用或测试替换外部数据库）
     */
    private volatile GreptimeJdbcClient client;

    /**
     * 实例级表名
     */
    private volatile String table;

    /**
     * 无参构造：连接由管线配置或 {@link #withClient(GreptimeJdbcClient)} 提供。
     */
    public GreptimeDbSink() {
    }

    /**
     * 注入已有客户端构造。
     *
     * @param client GreptimeDB JDBC 客户端
     */
    public GreptimeDbSink(GreptimeJdbcClient client) {
        this.client = client;
    }

    /**
     * 注入客户端（宿主复用连接池时使用）。
     *
     * @param client GreptimeDB JDBC 客户端
     * @return this
     */
    public GreptimeDbSink withClient(GreptimeJdbcClient client) {
        this.client = client;
        return this;
    }

    /**
     * 设置实例级表名。
     *
     * @param table 表名
     * @return this
     */
    public GreptimeDbSink withTable(String table) {
        this.table = table;
        return this;
    }

    @Override
    public String type() {
        return "greptimedb";
    }

    @Override
    public void start() {
        log.info("[datalake-sink] GreptimeDbSink 启动, table={}", table);
    }

    @Override
    public void stop() {
        GreptimeJdbcClient current = this.client;
        if (current != null) {
            current.close();
        }
        log.info("[datalake-sink] GreptimeDbSink 停止");
    }

    @Override
    public boolean write(DataEnvelope envelope, Map<String, Object> config) {
        Map<String, Object> row = envelope == null ? null : envelope.getParsed();
        if (row == null || row.isEmpty()) {
            log.warn("[datalake-sink] GreptimeDbSink 跳过空数据: traceId={}",
                    envelope == null ? null : envelope.getTraceId());
            return false;
        }
        GreptimeJdbcClient target = resolveClient(config);
        String targetTable = resolveTable(envelope, config);
        if (target == null || targetTable == null) {
            log.error("[datalake-sink] GreptimeDbSink 未配置连接或目标表, 数据未写入: traceId={}",
                    envelope.getTraceId());
            return false;
        }
        List<String> columns = Wraps.list();
        List<Object> values = Wraps.list();
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            // CDC 元数据列不属于目标表结构
            if (entry.getKey().startsWith("_cdc_")) {
                continue;
            }
            columns.add(SqlName.check(camelToSnake(entry.getKey()), "列名"));
            values.add(toColumnValue(entry.getValue()));
        }
        if (columns.isEmpty()) {
            log.warn("[datalake-sink] GreptimeDbSink 无可写入列: traceId={}", envelope.getTraceId());
            return false;
        }
        String safeTable = SqlName.check(targetTable, "表名");
        StringBuilder sql = new StringBuilder("INSERT INTO ").append(safeTable).append(" (");
        sql.append(String.join(", ", columns)).append(") VALUES (");
        for (int i = 0; i < columns.size(); i++) {
            sql.append(i == 0 ? "?" : ", ?");
        }
        sql.append(')');
        try {
            target.update(sql.toString(), values);
            return true;
        } catch (Exception e) {
            log.error("[datalake-sink] GreptimeDbSink 写入失败: table={}, traceId={}, cause={}",
                    safeTable, envelope.getTraceId(), e.getMessage(), e);
            return false;
        }
    }

    @Override
    public com.chua.common.support.lang.datasource.engine.EngineDataSource<?> getDataSource() {
        // 访问型 Sink：不对外暴露可查询数据源
        return null;
    }

    /**
     * 取连接：已注入优先；否则按本次配置或实例配置创建。
     */
    private GreptimeJdbcClient resolveClient(Map<String, Object> config) {
        GreptimeJdbcClient existing = this.client;
        if (existing != null) {
            return existing;
        }
        String url = text(config, "url");
        if (StringUtils.isBlank(url)) {
            return null;
        }
        String database = text(config, "database");
        String username = text(config, "username");
        String password = text(config, "password");
        try {
            String jdbcUrl = url.trim().startsWith("jdbc:")
                    ? url.trim()
                    : GreptimeJdbcClient.jdbcUrlFromEndpoint(url, database);
            synchronized (this) {
                if (this.client == null) {
                    this.client = new GreptimeJdbcClient(jdbcUrl, username, password);
                }
                return this.client;
            }
        } catch (RuntimeException e) {
            log.error("[datalake-sink] GreptimeDbSink 连接创建失败: url={}", url, e);
            return null;
        }
    }

    /**
     * 取目标表：config 优先，其次 envelope.pipelineId，最后默认表。
     */
    private String resolveTable(DataEnvelope envelope, Map<String, Object> config) {
        String fromConfig = text(config, "table");
        if (StringUtils.isNotBlank(fromConfig)) {
            return fromConfig;
        }
        if (StringUtils.isNotBlank(table)) {
            return table;
        }
        if (envelope != null && StringUtils.isNotBlank(envelope.getPipelineId())) {
            return envelope.getPipelineId();
        }
        return DEFAULT_TABLE;
    }

    /**
     * 读取字符串型配置（排除空白）。
     */
    private static String text(Map<String, Object> config, String key) {
        Object value = config == null ? null : config.get(key);
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 列名统一为 snake_小写，避免同一字段写成两列。
     */
    private static String camelToSnake(String name) {
        StringBuilder sb = new StringBuilder();
        for (char ch : name.toCharArray()) {
            if (Character.isUpperCase(ch)) {
                sb.append('_').append(Character.toLowerCase(ch));
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    /**
     * 嵌套结构没有对应的列类型可放，按 JSON 文本落列。
     */
    private static Object toColumnValue(Object value) {
        if (value instanceof Map || value instanceof Iterable || value instanceof Object[]) {
            return Json.toJson(value);
        }
        return value;
    }
}