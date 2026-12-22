package com.chua.debezium.support.collector;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.collection.ConfigurableCollector;
import com.chua.datalake.support.spi.collection.DataHandler;
import com.chua.datalake.support.spi.collection.PassiveCollector;
import com.chua.debezium.support.environment.DebeziumConnectorDefaults;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.debezium.engine.ChangeEvent;
import io.debezium.engine.DebeziumEngine;
import io.debezium.engine.format.Json;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 基于 Debezium 的多数据库 CDC 被动采集器。
 *
 * <p>实现 {@link PassiveCollector}：数据源主动推送变更事件（binlog / WAL），
 * 本类把 Debezium 的原始 JSON 归一化成 {@link DataEnvelope} 后交给
 * {@link DataHandler}，由管线完成后续处理。</p>
 *
 * <h2>为什么用 Debezium</h2>
 * <p>Debezium 的 connector 覆盖 MySQL / PostgreSQL / Oracle / SQL Server / MongoDB，
 * 一个实现即可支撑多库 CDC，不必为每个数据库手写日志解析。数据库差异由
 * {@code connector.class} 选择，事件格式统一为 Debezium JSON。</p>
 *
 * <h2>位点</h2>
 * <p>Debezium 用 Kafka Connect 的 {@code OffsetBackingStore} 管理位点。本实现注入
 * {@link DebeziumOffsetStore}：启动时把 {@link #resumeFrom(String)} 给出的位点作为种子，
 * 引擎提交位点时回调 {@link DebeziumOffsetStore.Listener}，由调用方持久化。
 * 未设置监听器时位点只留在内存，进程重启会从头开始（最坏重复消费）。</p>
 *
 * <h2>事件格式</h2>
 * <p>{@code parsed} 中的键：</p>
 * <ul>
 *   <li>{@code _cdc_op}：{@code INSERT} / {@code UPDATE} / {@code DELETE}（由 {@code op} 的 c/u/d 归一）</li>
 *   <li>{@code _cdc_db} / {@code _cdc_table}：来源库 / 表</li>
 *   <li>{@code _cdc_ts}：事件时间戳（毫秒）</li>
 *   <li>{@code before} / {@code after}：变更前 / 后的整行（列名 → 值），仅对应操作有值</li>
 *   <li>原始 JSON 完整保留在 {@code _cdc_raw} 中，供需要更多字段的消费方读取</li>
 * </ul>
 *
 * <h2>注册</h2>
 * <pre>
 * META-INF/extensions/com.chua.datalake.support.spi.collection.PassiveCollector
 *   mysql=com.chua.debezium.support.collector.DebeziumPassiveCollector
 * </pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("debezium")
public class DebeziumPassiveCollector implements PassiveCollector, ConfigurableCollector {

    /**
     * 默认连接器（MySQL）。
     */
    public static final String DEFAULT_CONNECTOR = "io.debezium.connector.mysql.MySqlConnector";

    /**
     * JSON 解析器。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 协议名。
     */
    private final String protocol;

    /**
     * Debezium 引擎属性。
     */
    private volatile Properties properties;

    /**
     * 监听路径（Debezium 的 {@code database.server.name} / {@code topic.prefix}）。
     */
    private volatile String listenPath;

    /**
     * 续读起点（Debezium offset JSON），可为空。
     */
    private volatile String resumePosition;

    /**
     * 引擎。
     */
    private volatile DebeziumEngine<ChangeEvent<String, String>> engine;

    /**
     * 引擎执行器。
     */
    private volatile ExecutorService executor;

    /**
     * 位点存储（登记实例）。
     */
    private final DebeziumOffsetStore offsetStore;

    /**
     * 位点登记键（写入 Debezium 属性，供反射实例找到登记实例）。
     */
    private final String offsetStoreKey;

    /**
     * 数据处理器。
     */
    private volatile DataHandler handler;

    /**
     * 源 → 管线映射（表名或 topic）。
     */
    private final Map<String, String> mappings = new ConcurrentHashMap<>();

    /**
     * 已订阅源集合。
     */
    private final Set<String> sources = new CopyOnWriteArraySet<>();

    /**
     * 运行状态。
     */
    private volatile boolean running;

    /**
     * 事件计数。
     */
    private final AtomicLong eventCount = new AtomicLong();

    /**
     * 失败计数。
     */
    private final AtomicLong failureCount = new AtomicLong();

    /**
     * 已交付到 handler 的事件序号（drain 判定用）。
     */
    private final AtomicLong deliveredCount = new AtomicLong();

    /**
     * 构造采集器（默认监听 MySQL）。
     *
     * @param protocol       协议名（用于日志与状态）
     * @param listenPath     监听路径（Debezium 的 server name / topic prefix）
     * @param properties     Debezium 属性（含 connector.class 与连接参数）
     * @param resumePosition 续读位点 JSON，可为空
     * @param offsetListener 位点提交回调，可为空
     */
    public DebeziumPassiveCollector(String protocol,
                                    String listenPath,
                                    Properties properties,
                                    String resumePosition,
                                    DebeziumOffsetStore.Listener offsetListener) {
        this.protocol = protocol;
        this.listenPath = listenPath;
        this.properties = withDefaults(properties);
        this.resumePosition = resumePosition;
        this.offsetStore = new DebeziumOffsetStore(offsetListener);
        this.offsetStoreKey = offsetStore.register();
    }

    /**
     * 无参构造（SPI 反射实例化用）：连接器与连接参数由 {@link #configure(Map)} 注入。
     */
    public DebeziumPassiveCollector() {
        this("debezium", "debezium-passive", new Properties(), null, null);
    }

    /**
     * 服务配置里的实现参数：支持直接写 Debezium 连接器属性（如 {@code database.hostname}、
     * {@code database.include.list}、{@code table.include.list}、{@code topic.prefix}），
     * 也支持 {@code host / port / user / password / database / tables / connector} 等便捷键。
     *
     * <p>直接属性优先于便捷键；{@code properties} 子对象里的键按同样规则展开。
     * 最终统一经 {@link #withDefaults(Properties)} 归一（连接器缺省 MySQL、snapshot 旧值归一、
     * MySQL server id 与 schema history 落点补齐）。</p>
     *
     * @param values 实现参数，可为 null
     */
    @Override
    public synchronized void configure(Map<String, Object> values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        Properties merged = new Properties();
        Object nested = values.get("properties");
        if (nested instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null) {
                    putProperty(merged, String.valueOf(entry.getKey()), entry.getValue());
                }
            }
        }
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank() || CONVENIENCE_KEYS.contains(key)) {
                continue;
            }
            putProperty(merged, key, entry.getValue());
        }
        String connector = firstText(values, "connector", "connectorClass");
        if (connector != null && isBlank(merged.getProperty(DebeziumConnectorDefaults.CONNECTOR_CLASS))) {
            String mapped = DebeziumConnectorDefaults.connectorClassFor(connector);
            merged.setProperty(DebeziumConnectorDefaults.CONNECTOR_CLASS, mapped == null ? connector : mapped);
        }
        copyIfAbsent(merged, "database.hostname", firstText(values, "host", "hostname"));
        copyIfAbsent(merged, "database.port", firstText(values, "port"));
        copyIfAbsent(merged, "database.user", firstText(values, "user", "username"));
        copyIfAbsent(merged, "database.password", firstText(values, "password"));
        String database = firstText(values, "database", "dbname", "db");
        if (database != null) {
            String type = DebeziumConnectorDefaults.typeOfConnectorClass(
                    merged.getProperty(DebeziumConnectorDefaults.CONNECTOR_CLASS));
            String dbKey = switch (type == null ? "" : type.toLowerCase(Locale.ROOT)) {
                case "sqlserver" -> "database.names";
                case "postgres", "postgresql", "oracle" -> "database.dbname";
                default -> "database.include.list";
            };
            copyIfAbsent(merged, dbKey, database);
        }
        Object rawTables = values.get("table.include.list");
        if (rawTables == null) {
            rawTables = values.get("tables");
        }
        String tables = joinValue(rawTables);
        if (tables != null) {
            merged.setProperty("table.include.list", tables);
        }
        copyIfAbsent(merged, "topic.prefix", firstText(values, "topicPrefix", "topic-prefix", "serverName", "listenPath"));
        String resolvedListen = firstText(values, "listenPath");
        if (resolvedListen == null) {
            resolvedListen = merged.getProperty("topic.prefix");
        }
        if (!isBlank(resolvedListen)) {
            this.listenPath = resolvedListen;
        }
        String resume = firstText(values, "fromPosition", "resumePosition");
        if (resume != null) {
            this.resumePosition = resume;
        }
        this.properties = withDefaults(merged);
    }

    /**
     * 便捷键与采集器自身参数（不直接下发为 Debezium 属性）。
     */
    private static final Set<String> CONVENIENCE_KEYS = Set.of(
            "properties", "host", "hostname", "port", "user", "username", "password",
            "database", "dbname", "db", "tables", "topicPrefix", "topic-prefix", "serverName",
            "connector", "connectorClass", "fromPosition", "resumePosition", "listenPath",
            "pk-columns", "pkColumns", "source-id", "actor", "trace-id");

    /**
     * 写入单条属性：集合以逗号连接，Map/null 跳过。
     */
    private static void putProperty(Properties props, String key, Object value) {
        if (value == null || value instanceof Map<?, ?>) {
            return;
        }
        String text = joinValue(value);
        if (text != null) {
            props.setProperty(key, text);
        }
    }

    /**
     * 目标键缺失（或空白）时补齐。
     */
    private static void copyIfAbsent(Properties props, String key, String value) {
        if (!isBlank(value) && isBlank(props.getProperty(key))) {
            props.setProperty(key, value);
        }
    }

    /**
     * 取第一个非空白文本参数。
     */
    private static String firstText(Map<String, Object> values, String... keys) {
        for (String key : keys) {
            Object value = values.get(key);
            if (value instanceof Map<?, ?> || value instanceof Collection<?>) {
                continue;
            }
            if (value != null) {
                String text = String.valueOf(value).trim();
                if (!text.isEmpty()) {
                    return text;
                }
            }
        }
        return null;
    }

    /**
     * 标量转文本；集合按逗号连接（用于 table.include.list 等）。
     */
    private static String joinValue(Object value) {
        if (value == null || value instanceof Map<?, ?>) {
            return null;
        }
        if (value instanceof Collection<?> collection) {
            StringBuilder out = new StringBuilder();
            for (Object item : collection) {
                if (item == null) {
                    continue;
                }
                String text = String.valueOf(item).trim();
                if (text.isEmpty()) {
                    continue;
                }
                if (out.length() > 0) {
                    out.append(',');
                }
                out.append(text);
            }
            return out.length() == 0 ? null : out.toString();
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /**
     * 补齐 Debezium Engine 必需属性：
     *
     * <ul>
     *   <li>{@code connector.class}：缺省 MySQL 连接器（本模块目前随包携带 MySQL connector）</li>
     *   <li>{@code schema.history.internal}：MySQL 需要 schema history 才能启动，
     *       用 {@code FileSchemaHistory} 写到临时目录，避免启动即失败</li>
     *   <li>{@code offset.flush.interval.ms}：默认 1s 提交一次位点</li>
     *   <li>{@code snapshot.mode}：默认 {@code no_data}（不重做全量快照，
     *       续读语义由调用方控制；需要全量时显式传 {@code initial}）。
     *       旧值 {@code schema_only} / {@code schema_only_recovery} 会被自动归一为
     *       {@code no_data} / {@code recovery}（Debezium 3.x 只认新名字）</li>
     *   <li>{@code database.server.id}：MySQL 连接器必填，缺省按库名派生稳定值</li>
     *   <li>{@code name}：引擎名，缺省用 listenPath</li>
     * </ul>
     *
     * @param source 调用方给的属性，可为 null
     * @return 补齐后的属性（新对象）
     */
    private static Properties withDefaults(Properties source) {
        Properties props = source == null ? new Properties() : new Properties();
        if (source != null) {
            props.putAll(source);
        }
        props.putIfAbsent("connector.class", DEFAULT_CONNECTOR);
        props.putIfAbsent("name", "debezium-passive");
        props.putIfAbsent("offset.flush.interval.ms", "1000");
        props.putIfAbsent("snapshot.mode", "no_data");
        // 数值列默认按字符串输出（精确且可读）；显式配置的 decimal.handling.mode 优先
        props.putIfAbsent("decimal.handling.mode", "string");
        // Debezium 3.x：旧 snapshot.mode 名字会被校验拒绝，MySQL 还要求显式 server id
        DebeziumConnectorDefaults.apply(props, null,
                props.getProperty("database.include.list", props.getProperty("topic.prefix", "debezium-passive")));
        String connector = props.getProperty("connector.class", "");
        if ((connector.contains("MySqlConnector") || connector.contains("SqlServerConnector")
                || connector.contains("OracleConnector"))
                && !props.containsKey("schema.history.internal")) {
            // schema history 必须按 topic.prefix 持久化：用一次性临时文件时，
            // 带位点重启会因「offset 存在但没有 schema history」被判
            // `The db history topic is missing` 直接启动失败（2026-12-16 实测）
            java.nio.file.Path history;
            try {
                java.nio.file.Path dir = java.nio.file.Paths.get(
                        System.getProperty("java.io.tmpdir"), "chua-debezium-schema-history");
                java.nio.file.Files.createDirectories(dir);
                String name = props.getProperty("topic.prefix", props.getProperty("name", "debezium-passive"));
                history = dir.resolve(name.replaceAll("[^A-Za-z0-9_.-]", "_") + ".history");
            } catch (java.io.IOException e) {
                throw new IllegalStateException("无法创建 schema history 目录", e);
            }
            props.setProperty("schema.history.internal",
                    "io.debezium.storage.file.history.FileSchemaHistory");
            props.setProperty("schema.history.internal.file.filename", history.toString());
        }
        return props;
    }

    @Override
    public String protocol() {
        return protocol;
    }

    @Override
    public boolean supports(String databaseProduct) {
        if (databaseProduct == null || databaseProduct.isBlank()) {
            return false;
        }
        String normalized = databaseProduct.trim().toLowerCase(java.util.Locale.ROOT);
        String connector = properties == null ? DEFAULT_CONNECTOR : properties.getProperty("connector.class");
        if (DEFAULT_CONNECTOR.equals(connector)) {
            // MySQL 家族
            return normalized.contains("mysql") || normalized.contains("mariadb") || normalized.contains("tidb");
        }
        // 其他 connector 按类名前缀粗判，够路由用
        return connector != null && connector.toLowerCase(java.util.Locale.ROOT)
                .contains(normalized.replace(" ", ""));
    }

    @Override
    public synchronized void start() throws Exception {
        if (running) {
            return;
        }
        if (handler == null) {
            throw new IllegalStateException("未注入 DataHandler，无法启动采集器: " + protocol);
        }
        if (properties == null || properties.isEmpty()) {
            throw new IllegalStateException("缺少 Debezium 属性，无法启动采集器: " + protocol);
        }
        Properties props = new Properties();
        props.putAll(properties);
        props.setProperty("offset.storage", DebeziumOffsetStore.class.getName());
        props.setProperty(DebeziumOffsetStore.KEY_PROPERTY, offsetStoreKey);
        if (resumePosition != null && !resumePosition.isBlank()) {
            offsetStore.seedFromPosition(props.getProperty("name"), listenPath, resumePosition);
        }
        engine = DebeziumEngine.create(Json.class)
                .using(props)
                .notifying(this::onEvent)
                // 引擎自行终止（鉴权/连接器异常）必须能被宿主与日志感知，避免「running=true 但再无事件」
                .using((success, message, error) -> {
                    running = false;
                    if (!success || error != null) {
                        failureCount.incrementAndGet();
                        log.error("[debezium-collector] CDC 引擎终止: protocol={}, message={}", protocol, message, error);
                    } else {
                        log.info("[debezium-collector] CDC 引擎结束: protocol={}, message={}", protocol, message);
                    }
                })
                .build();
        executor = new java.util.concurrent.ThreadPoolExecutor(
                1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>(), r -> {
            Thread thread = new Thread(r, "debezium-" + listenPath);
            thread.setDaemon(true);
            return thread;
        });
        executor.execute(engine);
        running = true;
        log.info("[debezium-collector] 已启动: protocol={}, listenPath={}, connector={}",
                protocol, listenPath, props.getProperty("connector.class"));
    }

    @Override
    public boolean drain(long timeoutMillis) {
        if (!running) {
            return true;
        }
        // 引擎单线程顺序投递：已交付计数停止前进即认为排空。
        // deliveredCount 在 onEvent 的 handler.handle 之后递增；
        // engine 关闭标志未变时此循环最多等 timeoutMillis。
        long deadline = System.currentTimeMillis() + timeoutMillis;
        long last = deliveredCount.get();
        long idleMillis = 0;
        while (System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            long current = deliveredCount.get();
            if (current == last) {
                idleMillis += 50;
                if (idleMillis >= 300) {
                    return true;
                }
            } else {
                idleMillis = 0;
                last = current;
            }
        }
        return false;
    }

    /**
     * 处理一条 Debezium 变更事件。
     *
     * @param record 变更记录
     */
    private void onEvent(ChangeEvent<String, String> record) {
        String value = record == null ? null : record.value();
        if (value == null || value.isBlank()) {
            return;
        }
        try {
            JsonNode root = MAPPER.readTree(value);
            Map<String, Object> data = toRow(root);
            attachKey(data, record.key());
            String position = offsetStore.currentPosition();
            if (position != null && !position.isBlank()) {
                data.put("_cdc_position", position);
            }
            String table = String.valueOf(data.get("_cdc_table"));
            String pipelineId = resolvePipeline(table);
            if (pipelineId == null) {
                log.debug("[debezium-collector] 未配置的源，跳过: table={}", table);
                return;
            }
            DataEnvelope envelope = new DataEnvelope(data);
            envelope.setPipelineId(pipelineId);
            envelope.setTimestamp(System.currentTimeMillis());
            envelope.setTopics(Set.of(protocol.toLowerCase()));
            envelope.setTraceId("cdc-" + eventCount.incrementAndGet());
            envelope.addTrace("[CDC] op=" + data.get("_cdc_op"));
            handler.handle(pipelineId, envelope);
            deliveredCount.incrementAndGet();
        } catch (Exception e) {
            failureCount.incrementAndGet();
            log.error("[debezium-collector] 事件处理失败: {}", e.getMessage(), e);
        }
    }

    /**
     * 附加 Debezium 键（主键列 → 值），供回溯 Sink 生成稳定的主键指纹与行版本链。
     *
     * @param data    事件数据
     * @param keyJson Debezium 变更键 JSON，可为空
     */
    private static void attachKey(Map<String, Object> data, String keyJson) {
        if (keyJson == null || keyJson.isBlank()) {
            return;
        }
        try {
            JsonNode root = MAPPER.readTree(keyJson);
            JsonNode node = root.has("payload") && root.get("payload").isObject() ? root.get("payload") : root;
            if (node == null || !node.isObject() || node.size() == 0) {
                return;
            }
            Map<String, Object> key = MAPPER.convertValue(node, Map.class);
            data.put("_cdc_key", key);
            data.put("_cdc_pk", new ArrayList<>(key.keySet()));
        } catch (Exception ignored) {
            // 无主键表或非对象键不影响事件投递
        }
    }

    /**
     * 解析管线标识：先精确匹配 {@code 库.表}，再匹配裸表名。
     *
     * @param table 表名
     * @return 管线标识，未配置返回 null
     */
    private String resolvePipeline(String table) {
        String exact = mappings.get(table);
        if (exact != null) {
            return exact;
        }
        if (table == null) {
            return null;
        }
        // PG 为 库.schema.表 或 schema.表 三段式时回退到最后一段裸表名，
        // 与 subscribe 侧只注册裸表名的口径对齐（旧实现只拆第一段会错位）
        int dot = table.lastIndexOf('.');
        return dot > 0 ? mappings.get(table.substring(dot + 1)) : mappings.get(table);
    }

    /**
     * Debezium JSON → 行数据。
     *
     * <p>{@code before}/{@code after} 只在对应操作上有值；{@code stamp}/{@code ts_ms}
     * 取事件时间；原始 JSON 保留在 {@code _cdc_raw}。</p>
     *
     * @param root 根节点
     * @return 行数据
     */
    private static Map<String, Object> toRow(JsonNode root) {
        // Debezium Engine 的 JSON 是 {schema, payload} 信封；老库/纯 payload 都可能出现
        JsonNode node = root.has("payload") && root.get("payload").isObject() ? root.get("payload") : root;
        Map<String, Object> data = new LinkedHashMap<>();
        String op = node.path("op").asText("");
        data.put("_cdc_op", switch (op) {
            case "c" -> "INSERT";
            case "u" -> "UPDATE";
            case "d" -> "DELETE";
            // Debezium 的 TRUNCATE 用 't'（MySQL binlog 与 PG pgoutput 同口径），
            // 不映射会让上层把它当未知操作符丢掉
            case "t" -> "TRUNCATE";
            default -> op;
        });
        long ts = node.hasNonNull("ts_ms") ? node.get("ts_ms").asLong() : System.currentTimeMillis();
        data.put("_cdc_ts", ts);
        JsonNode source = node.path("source");
        if (source.isObject()) {
            // MySQL 系的库在 source.db；PostgreSQL 的 source 里库名在 name（topic 前缀同源），
            // 只取 db 会让 PG 的 _cdc_db 恒空、上层按库名过滤时静默丢弃全部事件
            String db = source.path("db").asText("");
            if (db.isBlank()) {
                db = source.path("name").asText("");
            }
            data.put("_cdc_db", db);
            String schema = source.path("schema").asText("");
            String table = source.path("table").asText("");
            // PG 的逻辑复制事件里表名多为 schema.table；保留全名供映射精确命中，
            // 同时把 schema 单独落下，裸表名映射仍可通过 resolvePipeline 的最后一段回退命中
            data.put("_cdc_schema", schema);
            data.put("_cdc_table", schema.isBlank() || table.contains(".") ? table : schema + "." + table);
        }
        if (node.hasNonNull("before")) {
            data.put("before", MAPPER.convertValue(node.get("before"), Map.class));
        }
        if (node.hasNonNull("after")) {
            data.put("after", MAPPER.convertValue(node.get("after"), Map.class));
        }
        data.put("_cdc_raw", root.toString());
        return data;
    }

    @Override
    public synchronized void stop() {
        if (!running) {
            return;
        }
        // 先排空在途事件，再关闭引擎，避免最后一批变更丢失
        drain(2000L);
        running = false;
        DebeziumEngine<ChangeEvent<String, String>> current = engine;
        engine = null;
        if (current != null) {
            try {
                current.close();
            } catch (Exception e) {
                log.debug("[debezium-collector] 关闭引擎失败: {}", e.getMessage());
            }
        }
        ExecutorService pool = executor;
        executor = null;
        if (pool != null) {
            pool.shutdownNow();
            try {
                pool.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        offsetStore.stop();
        offsetStore.unregister();
        log.info("[debezium-collector] 已停止: protocol={}, events={}, failures={}",
                protocol, eventCount.get(), failureCount.get());
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public void setHandler(DataHandler handler) {
        this.handler = handler;
    }

    @Override
    public void registerMapping(String source, String pipelineId) {
        if (source == null || source.isBlank() || pipelineId == null || pipelineId.isBlank()) {
            return;
        }
        mappings.put(source, pipelineId);
        sources.add(source);
    }

    @Override
    public void unregisterMapping(String source) {
        if (source != null) {
            mappings.remove(source);
            sources.remove(source);
        }
    }

    @Override
    public Map<String, String> getMappings() {
        return Map.copyOf(mappings);
    }

    @Override
    public Set<String> subscribedSources() {
        return Set.copyOf(sources);
    }

    @Override
    public Map<String, Object> getStatus() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("protocol", protocol);
        status.put("running", running);
        status.put("mappings", mappings.size());
        status.put("sources", sources);
        status.put("eventCount", eventCount.get());
        status.put("failureCount", failureCount.get());
        status.put("received", eventCount.get());
        status.put("delivered", deliveredCount.get());
        status.put("failed", failureCount.get());
        status.put("dropped", 0L);
        status.put("queueDepth", 0L);
        // 契约要求 CDC 状态带 position（宿主按位点续读/落库）
        status.put("position", offsetStore.currentPosition());
        status.put("offset", offsetStore.currentOffset());
        return status;
    }
}
