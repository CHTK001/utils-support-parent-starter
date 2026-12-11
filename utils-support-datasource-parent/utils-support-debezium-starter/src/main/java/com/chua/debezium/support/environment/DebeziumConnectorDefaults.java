package com.chua.debezium.support.environment;

import java.util.Map;
import java.util.Properties;

/**
 * Debezium 连接器配置的缺省值与兼容归一。
 *
 * <p>Debezium 3.x 起有两处会直接导致引擎启动失败（且失败信息只在完成回调里，
 * 不归一化时表现为「running=true 但永远收不到事件」）：</p>
 *
 * <ul>
 *   <li>{@code snapshot.mode=schema_only} 已改名为 {@code no_data}，
 *       {@code schema_only_recovery} 已改名为 {@code recovery}；旧值会被校验拒绝。</li>
 *   <li>MySQL 连接器要求显式 {@code database.server.id}，不再自动生成。</li>
 * </ul>
 *
 * <p>本类是所有 Debezium 包装（{@code DebeziumPolledDirectory}、
 * {@code DebeziumPassiveCollector}、datapool 的 CDC 支撑）的唯一归一入口，
 * 不要在各处各写一份映射（重复实现会给出不同结果）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class DebeziumConnectorDefaults {

    /**
     * 不重做数据快照（Debezium 2.5+ 对旧 {@code schema_only} 的新名字）。
     */
    public static final String SNAPSHOT_NO_DATA = "no_data";

    /**
     * 崩溃恢复式快照（Debezium 2.5+ 对旧 {@code schema_only_recovery} 的新名字）。
     */
    public static final String SNAPSHOT_RECOVERY = "recovery";

    /**
     * MySQL 复制客户端标识。
     */
    public static final String SERVER_ID = "database.server.id";

    /**
     * 连接器类名属性。
     */
    public static final String CONNECTOR_CLASS = "connector.class";

    private static final String MYSQL_CONNECTOR = "mysql";

    private DebeziumConnectorDefaults() {
    }

    /**
     * 归一化 {@code snapshot.mode}：把 Debezium 2.x 及更早的旧值换成 3.x 认可的名字。
     *
     * <p>其它取值原样返回（{@code initial} / {@code initial_only} / {@code always} /
     * {@code when_needed} / {@code configuration_based} / {@code custom} 等）。</p>
     *
     * @param mode 原值，可为 null
     * @return 归一化后的值；入参 null 时返回 null
     */
    public static String normalizeSnapshotMode(String mode) {
        if (mode == null) {
            return null;
        }
        String value = mode.trim();
        if (value.isEmpty()) {
            return value;
        }
        if ("schema_only".equalsIgnoreCase(value)) {
            return SNAPSHOT_NO_DATA;
        }
        if ("schema_only_recovery".equalsIgnoreCase(value)) {
            return SNAPSHOT_RECOVERY;
        }
        return value;
    }

    /**
     * 就地归一化属性中的 {@code snapshot.mode}。
     *
     * @param props 属性容器，可为 null
     */
    public static void applySnapshotMode(Properties props) {
        if (props == null) {
            return;
        }
        String mode = props.getProperty("snapshot.mode");
        if (mode != null) {
            props.setProperty("snapshot.mode", normalizeSnapshotMode(mode));
        }
    }

    /**
     * 就地归一化映射中的 {@code snapshot.mode}。
     *
     * @param values 映射容器，可为 null
     */
    public static void applySnapshotMode(Map<String, String> values) {
        if (values == null) {
            return;
        }
        String mode = values.get("snapshot.mode");
        if (mode != null) {
            values.put("snapshot.mode", normalizeSnapshotMode(mode));
        }
    }

    /**
     * 补齐 MySQL 系连接器必需的 {@code database.server.id}。
     *
     * <p>同一种子派生结果稳定（重启不变），不同库/不同监听路径得到不同 id。
     * 集群里多个实例监听同一个库时应由调用方显式给出 {@code database.server.id}，
     * 派生值只是「不配也能跑」的兜底。</p>
     *
     * @param props 属性容器
     * @param seed  派生种子（一般用监听路径或数据库名）
     */
    public static void applyMysqlServerId(Properties props, String seed) {
        if (props == null) {
            return;
        }
        String connector = props.getProperty(CONNECTOR_CLASS, "");
        if (!connector.toLowerCase().contains(MYSQL_CONNECTOR)) {
            return;
        }
        String current = props.getProperty(SERVER_ID);
        if (current != null && !current.isBlank()) {
            return;
        }
        props.setProperty(SERVER_ID, String.valueOf(deriveServerId(seed)));
    }

    /**
     * 统一归一：快照模式 + MySQL 复制标识。
     *
     * @param props          属性容器
     * @param connectorClass 连接器类名，可为 null（此时用属性里的值）
     * @param seed           派生种子
     */
    public static void apply(Properties props, String connectorClass, String seed) {
        if (props == null) {
            return;
        }
        if (connectorClass != null && !connectorClass.isBlank()) {
            props.setProperty(CONNECTOR_CLASS, connectorClass);
        }
        applySnapshotMode(props);
        applyMysqlServerId(props, seed);
    }

    /**
     * 把 {@code DirectoryPollerEnvironment} 里的 {@code db.*} 映射成连接器真正读取的键。
     *
     * <p>调用方可能已经显式给了 {@code connector.class}，此时包装层不会走「缺省 MySQL」
     * 分支，若不映射就会出现「配置里写了主机端口，连接器却说 database.hostname 未设置」。
     * 一律只在目标键缺失时补齐，不覆盖调用方的显式配置。</p>
     *
     * @param props         属性容器
     * @param environment   目录轮询环境（提供 {@code db.*}）
     * @param connectorType 连接器类型（mysql/postgres/oracle/sqlserver/mongodb），可为 null
     * @param seed          派生种子
     */
    public static void applyEnvironment(Properties props, Map<String, String> environment,
                                        String connectorType, String seed) {
        if (props == null || environment == null) {
            return;
        }
        String type = connectorType;
        if (type == null || type.isBlank()) {
            type = typeOfConnectorClass(props.getProperty(CONNECTOR_CLASS));
        }
        type = type == null ? "" : type.toLowerCase();

        copyIfAbsent(props, "database.hostname", environment.get("db.host"));
        copyIfAbsent(props, "database.port", environment.get("db.port"));
        copyIfAbsent(props, "database.user", environment.get("db.username"));
        copyIfAbsent(props, "database.password", environment.get("db.password"));

        String database = environment.get("db.name");
        if (database != null && !database.isBlank()) {
            switch (type) {
                case "postgres", "postgresql", "oracle" ->
                        copyIfAbsent(props, "database.dbname", database);
                case "sqlserver" ->
                        copyIfAbsent(props, "database.names", database);
                case "mongodb" -> {
                    // MongoDB 连接器读 mongodb.connection.string，由调用方自行拼装
                }
                default ->
                        copyIfAbsent(props, "database.include.list", database);
            }
        }
        apply(props, null, seed);
    }

    /**
     * 由连接器类名推断类型。
     *
     * @param connectorClass 类名
     * @return 类型名，无法识别时返回 null
     */
    public static String typeOfConnectorClass(String connectorClass) {
        if (connectorClass == null) {
            return null;
        }
        String lower = connectorClass.toLowerCase();
        if (lower.contains("mysql")) {
            return "mysql";
        }
        if (lower.contains("postgres")) {
            return "postgres";
        }
        if (lower.contains("oracle")) {
            return "oracle";
        }
        if (lower.contains("sqlserver")) {
            return "sqlserver";
        }
        if (lower.contains("mongodb")) {
            return "mongodb";
        }
        return null;
    }

    private static void copyIfAbsent(Properties props, String key, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        String current = props.getProperty(key);
        if (current == null || current.isBlank()) {
            props.setProperty(key, value);
        }
    }

    /**
     * 按连接器类型给出 Debezium 官方连接器类名。
     *
     * @param type 类型（mysql/postgres/postgresql/oracle/sqlserver/mongodb）
     * @return 类名；未知类型返回 null
     */
    public static String connectorClassFor(String type) {
        if (type == null || type.isBlank()) {
            return null;
        }
        return switch (type.trim().toLowerCase()) {
            case "mysql" -> "io.debezium.connector.mysql.MySqlConnector";
            case "postgres", "postgresql" -> "io.debezium.connector.postgresql.PostgresConnector";
            case "oracle" -> "io.debezium.connector.oracle.OracleConnector";
            case "sqlserver" -> "io.debezium.connector.sqlserver.SqlServerConnector";
            case "mongodb" -> "io.debezium.connector.mongodb.MongoDbConnector";
            default -> null;
        };
    }

    /**
     * 由种子派生一个稳定的 MySQL server id（范围 1000 ~ 1000999）。
     *
     * @param seed 种子
     * @return server id
     */
    public static int deriveServerId(String seed) {
        int hash = seed == null || seed.isBlank() ? 0 : seed.hashCode();
        return Math.floorMod(hash, 1_000_000) + 1000;
    }
}
