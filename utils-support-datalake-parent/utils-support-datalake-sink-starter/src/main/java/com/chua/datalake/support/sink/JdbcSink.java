package com.chua.datalake.support.sink;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.engine.ShardKey;
import com.chua.common.support.lang.datasource.engine.ShardRule;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.sink.DataSink;
import lombok.extern.slf4j.Slf4j;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.chua.common.support.utils.CollectionUtils;

/**
 * JDBC Sink — 落盘到关系型数据库。
 *
 * <p>{@link #write(DataEnvelope, Map)} 把 {@code envelope.parsed} 的一层字段拼成
 * 参数化 {@code INSERT} 写入目标表：表名与列名一律走
 * {@link SqlName} 的保守白名单，
 * 值全部用占位符绑定，配置值不会拼进 SQL 文本。</p>
 *
 * <p>目标有两种给法，优先级为「本次 config &gt; 实例配置」：</p>
 * <ul>
 *   <li>{@code table} — 目标表名；{@code dataSource} — {@link DataSource} 实例</li>
 *   <li>实例级 {@link #withTable(String)} / {@link #withDataSource(DataSource)}</li>
 * </ul>
 *
 * <p>分表分库（可选）：配置 {@code shard}（对象）或平铺键
 * {@code shardKey/shardColumn/shardSize} 后，写入按分片键路由到物理表，物理表不存在时
 * 按样本行自动补建；规则复用 {@link Engine} 的分片注册表（同一份 {@link ShardRule}），
 * 不在本类另造一套路由。分片键四粒度：按天/按月/按小时（默认按天，时间列优先取行内
 * {@code shardColumn} 列，缺列时用信封接收时刻兜底）、按数值主键（{@code NUMBER}，只接受整数
 * 或数字字符串，非整数直接拒绝）。未配置分片时保持原单表直写行为不变。</p>
 *
 * <p>两者任一缺失时 {@link #write} 返回 {@code false} 并记录错误，不再谎报落库成功。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi("jdbc")
public class JdbcSink implements DataSink {

    /**
     * 实例级目标表
     */
    private volatile String table;
    /**
     * 实例级数据源
     */
    private volatile DataSource dataSource;

    /**
     * 写入一条数据到目标表。
     *
     * @param envelope 数据信封
     * @param config   可携带 {@code table} 与 {@code dataSource} 覆盖实例配置
     * @return true 表示影响行数为 1
     */
    @Override
    public boolean write(DataEnvelope envelope, Map<String, Object> config) {
        Map<String, Object> row = envelope == null ? null : envelope.getParsed();
        if (CollectionUtils.isEmpty(row)) {
            log.warn("[datalake-sink] JdbcSink 跳过空数据: traceId={}",
                    envelope == null ? null : envelope.getTraceId());
            return false;
        }
        DataSource target = resolveDataSource(config);
        String targetTable = resolveTable(config);
        if (target == null || targetTable == null) {
            log.error("[datalake-sink] JdbcSink 未配置落库目标（需要 table 与 dataSource），数据未写入: traceId={}",
                    envelope.getTraceId());
            return false;
        }

        List<String> columns = Wraps.list(row.size());
        List<Object> values = Wraps.list(row.size());
        Map<String, Object> cleanRow = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            // CDC 元数据列（_cdc_op 等）不属于目标表结构
            if (entry.getKey().startsWith("_cdc_")) {
                continue;
            }
            columns.add(SqlName.check(entry.getKey(), "列名"));
            values.add(toColumnValue(entry.getValue()));
            cleanRow.put(entry.getKey(), toColumnValue(entry.getValue()));
        }
        if (columns.isEmpty()) {
            log.warn("[datalake-sink] JdbcSink 无可写入列: traceId={}", envelope.getTraceId());
            return false;
        }

        // 分片模式：按分片键路由到物理表（自动补建），未配置分片时保持单表直写
        ShardRule shardRule = shardRuleOf(config, targetTable);
        if (shardRule != null) {
            return writeSharded(envelope, target, shardRule, cleanRow);
        }

        String safeTable = SqlName.check(targetTable, "表名");
        var sql = new StringBuilder("INSERT INTO ").append(safeTable).append(" (");
        sql.append(String.join(", ", columns));
        sql.append(") VALUES (");
        for (int i = 0; i < columns.size(); i++) {
            sql.append(i == 0 ? "?" : ", ?");
        }
        sql.append(')');

        try (Connection connection = target.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            for (int i = 0; i < values.size(); i++) {
                statement.setObject(i + 1, values.get(i));
            }
            int affected = statement.executeUpdate();
            if (affected != 1) {
                log.error("[datalake-sink] JdbcSink 写入影响行数异常: table={}, affected={}, traceId={}",
                        safeTable, affected, envelope.getTraceId());
                return false;
            }
            return true;
        } catch (SQLException e) {
            log.error("[datalake-sink] JdbcSink 写入失败: table={}, traceId={}, cause={}",
                    safeTable, envelope.getTraceId(), e.getMessage(), e);
            return false;
        }
    }

    /**
     * 分片写入：按规则算物理表名，物理表不存在时按样本行自动补建后插入。
     *
     * <p>时间型分片行内缺分片列时用信封接收时刻兜底并补列写入（保证分片列在物理表里）；
     * 数值型只接受整数键，非整数直接拒绝（不猜片）。失败返回 false 并留痕。</p>
     *
     * @param envelope 信封
     * @param target   数据源
     * @param rule     分片规则
     * @param cleanRow 已清洗行（列已校验、嵌套值已转 JSON 文本）
     * @return true 表示已写入目标物理表
     */
    private boolean writeSharded(DataEnvelope envelope, DataSource target, ShardRule rule,
                                 Map<String, Object> cleanRow) {
        Map<String, Object> row = new java.util.LinkedHashMap<>(cleanRow);
        Object shardValue = findColumnValue(row, rule.column());
        if (rule.key().isTimeBased()) {
            if (shardValue == null) {
                LocalDateTime ingest = envelope.getTimestamp() > 0
                        ? LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(envelope.getTimestamp()),
                                java.time.ZoneId.of(rule.zoneId()))
                        : LocalDateTime.now(java.time.ZoneId.of(rule.zoneId()));
                shardValue = Timestamp.valueOf(ingest);
                row.put(rule.column(), shardValue);
            }
        } else if (shardValue == null) {
            log.error("[datalake-sink] JdbcSink 数值分片缺少分片列「{}」，数据未写入: traceId={}",
                    rule.column(), envelope.getTraceId());
            return false;
        }
        String physical;
        try {
            physical = SqlName.check(rule.tableNameOf(shardValue), "物理表名");
        } catch (IllegalArgumentException e) {
            log.error("[datalake-sink] JdbcSink 分片键不合法，数据未写入: traceId={}, cause={}",
                    envelope.getTraceId(), e.getMessage());
            return false;
        }
        // 规则登记到 Engine 分片注册表（同一份规则供后续分片查询共用）；登记失败不挡本次直写
        Engine engine = engineFor(target);
        if (engine != null) {
            try {
                engine.registerShardRule(rule);
            } catch (RuntimeException ignored) {
                // 引擎不支持分片注册时仍走本类直写补建，不静默丢数
            }
        }
        List<String> cols = new ArrayList<>(row.size());
        List<Object> vals = new ArrayList<>(row.size());
        for (Map.Entry<String, Object> e : row.entrySet()) {
            cols.add(SqlName.check(e.getKey(), "列名"));
            vals.add(e.getValue());
        }
        if (!tableExists(target, physical)) {
            if (!createPhysicalTable(target, physical, row)) {
                return false;
            }
        }
        var sql = new StringBuilder("INSERT INTO ").append(physical).append(" (");
        sql.append(String.join(", ", cols));
        sql.append(") VALUES (");
        for (int i = 0; i < cols.size(); i++) {
            sql.append(i == 0 ? "?" : ", ?");
        }
        sql.append(')');
        try (Connection connection = target.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            for (int i = 0; i < vals.size(); i++) {
                statement.setObject(i + 1, vals.get(i));
            }
            int affected = statement.executeUpdate();
            if (affected != 1) {
                log.error("[datalake-sink] JdbcSink 分片写入影响行数异常: table={}, affected={}, traceId={}",
                        physical, affected, envelope.getTraceId());
                return false;
            }
            envelope.addTrace("[Sink/shard] written to type=jdbc table=" + physical);
            return true;
        } catch (SQLException e) {
            log.error("[datalake-sink] JdbcSink 分片写入失败: table={}, traceId={}, cause={}",
                    physical, envelope.getTraceId(), e.getMessage(), e);
            return false;
        }
    }

    /**
     * 按大小写不敏感取列值。
     */
    private static Object findColumnValue(Map<String, Object> row, String column) {
        Object direct = row.get(column);
        if (direct != null) {
            return direct;
        }
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(column)) {
                return e.getValue();
            }
        }
        return null;
    }

    /**
     * 物理表是否存在（JDBC 元数据，大小写不敏感兜底）。
     */
    private static boolean tableExists(DataSource target, String physicalTable) {
        try (Connection conn = target.getConnection()) {
            java.sql.DatabaseMetaData meta = conn.getMetaData();
            String catalog = conn.getCatalog();
            String schema = conn.getSchema();
            String[] types = {"TABLE"};
            String[] candidates = {
                    physicalTable,
                    physicalTable.toUpperCase(java.util.Locale.ROOT),
                    physicalTable.toLowerCase(java.util.Locale.ROOT)
            };
            for (String candidate : candidates) {
                try (var rs = meta.getTables(catalog, schema, candidate, types)) {
                    if (rs.next()) {
                        return true;
                    }
                }
            }
            try (var rs = meta.getTables(catalog, schema, null, types)) {
                while (rs.next()) {
                    String name = rs.getString("TABLE_NAME");
                    if (name != null && name.equalsIgnoreCase(physicalTable)) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Exception e) {
            throw new RuntimeException("检查分片表是否存在失败: " + physicalTable, e);
        }
    }

    /**
     * 按样本行补建物理分片表（列型按值类型推导，与 Engine 自动建表同口径）。
     */
    private static boolean createPhysicalTable(DataSource target, String physicalTable, Map<String, Object> sampleRow) {
        String ddl = buildCreateTableDdl(physicalTable, sampleRow);
        try (Connection conn = target.getConnection(); java.sql.Statement st = conn.createStatement()) {
            st.execute(ddl);
            return true;
        } catch (Exception e) {
            log.error("[datalake-sink] JdbcSink 补建分片表失败: table={}, cause={}", physicalTable, e.getMessage(), e);
            return false;
        }
    }

    private static String buildCreateTableDdl(String physicalTable, Map<String, Object> sampleRow) {
        String safe = SqlName.check(physicalTable, "物理表名");
        StringBuilder sb = new StringBuilder("CREATE TABLE IF NOT EXISTS ").append(safe).append(" (");
        int i = 0;
        for (Map.Entry<String, Object> e : sampleRow.entrySet()) {
            if (i++ > 0) {
                sb.append(", ");
            }
            sb.append(SqlName.checkSimple(e.getKey(), "列名")).append(" ").append(sqlTypeOf(e.getValue()));
        }
        return sb.append(")").toString();
    }

    private static String sqlTypeOf(Object v) {
        if (v instanceof Number) {
            return "BIGINT";
        }
        if (v instanceof Boolean) {
            return "BOOLEAN";
        }
        if (v instanceof LocalDateTime || v instanceof Timestamp || v instanceof java.util.Date) {
            return "TIMESTAMP";
        }
        if (v instanceof byte[]) {
            return "BLOB";
        }
        return "TEXT";
    }

    /**
     * 解析分片规则：优先 {@code shard} 对象，其次平铺键 {@code shardKey/shardColumn/shardSize}；
     * 都没有时返回 null（单表模式）。时间型缺列名默认 {@code ingest_time}，数值型缺列名拒绝并返回 null。
     */
    private static ShardRule shardRuleOf(Map<String, Object> config, String logicTable) {
        if (config == null || logicTable == null || logicTable.isBlank()) {
            return null;
        }
        Object shardObj = config.get("shard");
        Map<String, Object> shard = shardObj instanceof Map<?, ?> map ? stringMap(map) : null;
        String keyText = firstText(shard, config, "shardKey", "key", "type");
        String column = firstText(shard, config, "shardColumn", "column");
        Long size = firstLong(shard, config, "shardSize", "size");
        boolean enabled = true;
        Object enabledObj = shard != null ? shard.get("enabled") : config.get("shardEnabled");
        if (enabledObj != null) {
            enabled = Boolean.parseBoolean(String.valueOf(enabledObj));
        }
        if (!enabled) {
            return null;
        }
        if (keyText == null && column == null && shardObj == null
                && !config.containsKey("shardKey") && !config.containsKey("shardColumn")) {
            return null;
        }
        ShardKey key;
        try {
            key = ShardKey.of(keyText == null ? "DAY" : keyText);
        } catch (IllegalArgumentException e) {
            log.warn("[datalake-sink] JdbcSink 分片键不合法，按单表写入: {}", e.getMessage());
            return null;
        }
        if (key == ShardKey.NUMBER) {
            if (column == null) {
                log.warn("[datalake-sink] JdbcSink 数值分片缺少分片列，按单表写入");
                return null;
            }
            long shardSize = size == null || size <= 0 ? 100000L : size;
            return new ShardRule(logicTable, key, column, shardSize, "Asia/Shanghai");
        }
        return new ShardRule(logicTable, key, column == null ? "ingest_time" : column, 0, "Asia/Shanghai");
    }

    private static String firstText(Map<String, Object> shard, Map<String, Object> config, String... keys) {
        for (String key : keys) {
            Object v = shard != null ? shard.get(key) : null;
            if (v == null) {
                v = config.get(key);
            }
            if (v != null && !String.valueOf(v).isBlank()) {
                return String.valueOf(v).trim();
            }
        }
        return null;
    }

    private static Long firstLong(Map<String, Object> shard, Map<String, Object> config, String... keys) {
        for (String key : keys) {
            Object v = shard != null ? shard.get(key) : null;
            if (v == null) {
                v = config.get(key);
            }
            if (v instanceof Number n) {
                return n.longValue();
            }
            if (v != null) {
                try {
                    return Long.parseLong(String.valueOf(v).trim());
                } catch (NumberFormatException ignored) {
                    // 继续尝试下一个键
                }
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> stringMap(Map<?, ?> map) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        for (Map.Entry<?, ?> e : map.entrySet()) {
            out.put(String.valueOf(e.getKey()), e.getValue());
        }
        return out;
    }

    /**
     * 按数据源产品名取 JDBC 引擎（仅用于登记分片规则）；取不到返回 null，不挡直写。
     */
    private static Engine engineFor(DataSource dataSource) {
        try (Connection conn = dataSource.getConnection()) {
            String product = conn.getMetaData().getDatabaseProductName();
            if (product != null && !product.isBlank()) {
                Engine created = Engine.create(product.trim().toLowerCase(java.util.Locale.ROOT));
                if (created != null) {
                    created.addDataSource("default", new EngineDataSource<DataSource>() {
                        private Dialect dialect;

                        @Override
                        public String name() {
                            return "default";
                        }

                        @Override
                        public DataSource getSource() {
                            return dataSource;
                        }

                        @Override
                        public EngineDataSource<DataSource> setSource(Object source) {
                            throw new UnsupportedOperationException("Sink 数据源运行期不支持替换，请重新装配");
                        }

                        @Override
                        public Dialect getDialect() {
                            return dialect;
                        }

                        @Override
                        public EngineDataSource<DataSource> setDialect(Dialect d) {
                            if (d != null) {
                                this.dialect = d;
                            }
                            return this;
                        }

                        @Override
                        public String url() {
                            return null;
                        }

                        @Override
                        public String username() {
                            return null;
                        }

                        @Override
                        public String password() {
                            return null;
                        }
                    });
                    return created;
                }
            }
        } catch (Exception e) {
            log.debug("[datalake-sink] 引擎产品推断失败: {}", e.getMessage());
        }
        return null;
    }

    /**
     * 实例级目标表。
     *
     * @param table 目标表名
     * @return 当前 sink
     */
    public JdbcSink withTable(String table) {
        this.table = table;
        return this;
    }

    /**
     * 实例级数据源。
     *
     * @param dataSource 目标数据源
     * @return 当前 sink
     */
    public JdbcSink withDataSource(DataSource dataSource) {
        this.dataSource = dataSource;
        return this;
    }

    /**
     * 类型
    */
    @Override
    public String type() {
        return "jdbc";
    }

    /**
     * 开始
    */
    @Override
    public void start() {
        log.info("[datalake-sink] JdbcSink 启动, table={}", table);
    }

    /**
     * 停止
    */
    @Override
    public void stop() {
        log.info("[datalake-sink] JdbcSink 停止");
    }

    @Override
    public EngineDataSource<?> getDataSource() {
        return null;
    }

    /**
     * 取本次写入的目标表：config 覆盖实例配置
     *
     * @param config 附加参数
     * @return 表名，缺失时 null
     */
    private String resolveTable(Map<String, Object> config) {
        Object fromConfig = config == null ? null : config.get("table");
        if (fromConfig instanceof String text && !text.isBlank()) {
            return text;
        }
        return table;
    }

    /**
     * 取本次写入的数据源：config 覆盖实例配置
     *
     * @param config 附加参数
     * @return 数据源，缺失时 null
     */
    private DataSource resolveDataSource(Map<String, Object> config) {
        Object fromConfig = config == null ? null : config.get("dataSource");
        if (fromConfig instanceof DataSource source) {
            return source;
        }
        return dataSource;
    }

    /**
     * 嵌套结构没有对应的列类型可放，按 JSON 文本落列
     *
     * @param value 原始值
     * @return 绑定值
     */
    private static Object toColumnValue(Object value) {
        if (value instanceof Map || value instanceof Iterable || value instanceof Object[]) {
            return Json.toJson(value);
        }
        return value;
    }
}
