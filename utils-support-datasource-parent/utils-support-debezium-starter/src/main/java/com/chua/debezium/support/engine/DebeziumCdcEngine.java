package com.chua.debezium.support.engine;

import com.chua.common.support.lang.datasource.engine.cdc.CdcCapability;
import com.chua.common.support.lang.datasource.engine.cdc.CdcEngine;
import com.chua.common.support.lang.datasource.engine.cdc.CdcEvent;
import com.chua.common.support.lang.datasource.engine.cdc.CdcHandler;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.collection.DataHandler;
import com.chua.debezium.support.collector.DebeziumOffsetStore;
import com.chua.debezium.support.collector.DebeziumPassiveCollector;
import com.chua.datasource.support.url.JdbcUrl;
import lombok.extern.slf4j.Slf4j;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 基于 Debezium 的 {@link CdcEngine} 实现（mysql / postgresql / sqlserver 三协议共用一份）。
 *
 * <p>探针：按协议查服务端变量（MySQL 的 log_bin/binlog_format/binlog_row_image、
 * PostgreSQL 的 wal_level、SQL Server 的 CDC 开关），只读、不订阅、不改配置；
 * 连不上返回不可用并给出原因，不抛裸异常。</p>
 *
 * <p>订阅：内部复用 {@link DebeziumPassiveCollector} 的事件归一化（payload 信封 → op/before/after），
 * 适配为 {@link CdcEvent} 后回调；位点经 {@link DebeziumOffsetStore} 透传，重启续读语义与采集器一致。
 * 本类不另写第二份 JSON 映射（R4）。</p>
 *
 * <p>SPI 别名为协议名（{@code mysql} / {@code postgresql} / {@code sqlserver}），
 * 每个别名一个实例（按协议构造 connector.class）。Oracle 连接器维持 provided 现状，未登记。</p>
 */
@Slf4j
@Spi("debezium")
public class DebeziumCdcEngine implements CdcEngine {

    /** SPI 别名（协议名）—— SPI 索引按此登记三行。 */
    public static final String SPI_NAME = "debezium";

    private static final Map<String, String> CONNECTOR_BY_PROTOCOL = Map.of(
            "mysql", "io.debezium.connector.mysql.MySqlConnector",
            "postgresql", "io.debezium.connector.postgresql.PostgresConnector",
            "sqlserver", "io.debezium.connector.sqlserver.SqlServerConnector");

    private final String protocol;
    private volatile DebeziumPassiveCollector collector;
    private final AtomicReference<String> position = new AtomicReference<>();
    private final Set<String> subscribedTables = new CopyOnWriteArraySet<>();

    /** SPI 无参构造：默认 mysql 协议（索引别名行另有带参构造经 getNewExtension 传入）。 */
    public DebeziumCdcEngine() {
        this("mysql");
    }

    /**
     * 按协议构造。
     *
     * @param protocol 协议名（mysql / postgresql / sqlserver）
     */
    public DebeziumCdcEngine(String protocol) {
        this.protocol = protocol == null || protocol.isBlank() ? "mysql" : protocol.toLowerCase(java.util.Locale.ROOT);
    }

    @Override
    public String kind() {
        return switch (protocol) {
            case "postgresql" -> "postgresql-wal";
            case "sqlserver" -> "sqlserver-cdc";
            default -> "mysql-binlog";
        };
    }

    @Override
    public boolean supports(String protocolName) {
        return protocolName != null && protocol.equalsIgnoreCase(protocolName.trim());
    }

    @Override
    public CdcCapability probe(String jdbcUrl, String username, String password, Map<String, Object> options) {
        JdbcUrl.Parsed parsed;
        try {
            parsed = JdbcUrl.parse(jdbcUrl);
        } catch (RuntimeException e) {
            return CdcCapability.unavailable("连接串不可解析: " + jdbcUrl,
                    List.of(e.getMessage()), List.of("传入 jdbc:<protocol>://host:port/db 形态的连接串"), List.of());
        }
        if (!supports(parsed.protocol())) {
            return CdcCapability.unavailable("协议 " + parsed.protocol() + " 不由本实现接管",
                    List.of("connector 不支持该协议"), List.of("选择对应协议的 CDC 实现"), List.of());
        }
        String user = username == null || username.isBlank() ? "root" : username;
        try (Connection conn = DriverManager.getConnection(jdbcUrl, user, password == null ? "" : password)) {
            return switch (protocol) {
                case "postgresql" -> probePostgres(conn);
                case "sqlserver" -> probeSqlServer(conn, parsed);
                default -> probeMysql(conn);
            };
        } catch (Exception e) {
            return CdcCapability.unavailable("无法建立连接，CDC 可用性未知",
                    List.of(String.valueOf(e.getMessage())),
                    List.of("先确认服务端可达、账号口令正确，再重新探测"), List.of());
        }
    }

    private CdcCapability probeMysql(Connection conn) throws Exception {
        List<CdcCapability.Check> checks = new ArrayList<>();
        Map<String, String> vars = new LinkedHashMap<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SHOW VARIABLES WHERE Variable_name IN "
                     + "('log_bin','binlog_format','binlog_row_image')")) {
            while (rs.next()) {
                vars.put(rs.getString(1), rs.getString(2));
            }
        }
        String logBin = vars.getOrDefault("log_bin", "");
        String format = vars.getOrDefault("binlog_format", "");
        String rowImage = vars.getOrDefault("binlog_row_image", "");
        checks.add(new CdcCapability.Check("log_bin", "ON".equalsIgnoreCase(logBin), logBin, "ON"));
        checks.add(new CdcCapability.Check("binlog_format", "ROW".equalsIgnoreCase(format), format, "ROW"));
        checks.add(new CdcCapability.Check("binlog_row_image", "FULL".equalsIgnoreCase(rowImage), rowImage, "FULL"));
        List<String> reasons = new ArrayList<>();
        List<String> hints = new ArrayList<>();
        if (!"ON".equalsIgnoreCase(logBin)) {
            reasons.add("log_bin=" + logBin + "（未开启二进制日志）");
            hints.add("在服务端开启 log_bin 后重启");
        }
        if (!"ROW".equalsIgnoreCase(format)) {
            reasons.add("binlog_format=" + format + "（需 ROW 格式才能还原行变更）");
            hints.add("设置 binlog_format=ROW 后重启");
        }
        if (!"FULL".equalsIgnoreCase(rowImage)) {
            reasons.add("binlog_row_image=" + rowImage + "（MINIMAL 只记被改列）");
            hints.add("设置 binlog_row_image=FULL 后重启");
        }
        if (reasons.isEmpty()) {
            return CdcCapability.available(kind(), "MySQL binlog 条件齐备（ROW + FULL）", checks);
        }
        return CdcCapability.unavailable("MySQL CDC 前置条件未齐备", reasons, hints, checks);
    }

    private CdcCapability probePostgres(Connection conn) throws Exception {
        List<CdcCapability.Check> checks = new ArrayList<>();
        String walLevel = "";
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SHOW wal_level")) {
            if (rs.next()) {
                walLevel = rs.getString(1);
            }
        }
        checks.add(new CdcCapability.Check("wal_level", "logical".equalsIgnoreCase(walLevel), walLevel, "logical"));
        if ("logical".equalsIgnoreCase(walLevel)) {
            return CdcCapability.available(kind(), "PostgreSQL 逻辑复制已开启（wal_level=logical）", checks);
        }
        return CdcCapability.unavailable("PostgreSQL CDC 前置条件未齐备",
                List.of("wal_level=" + walLevel + "（需 logical）"),
                List.of("设置 wal_level=logical 并重启服务端"),
                checks);
    }

    private CdcCapability probeSqlServer(Connection conn, JdbcUrl.Parsed parsed) throws Exception {
        List<CdcCapability.Check> checks = new ArrayList<>();
        String state = "";
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT is_cdc_enabled FROM sys.databases WHERE name = DB_NAME()")) {
            if (rs.next()) {
                state = rs.getString(1);
            }
        }
        checks.add(new CdcCapability.Check("is_cdc_enabled", "1".equals(state), state, "1"));
        if ("1".equals(state)) {
            return CdcCapability.available(kind(), "SQL Server CDC 已启用（库 " + parsed.database() + "）", checks);
        }
        return CdcCapability.unavailable("SQL Server CDC 未启用",
                List.of("is_cdc_enabled=" + state),
                List.of("执行 sp_cdc_enable_db 启用 CDC"),
                checks);
    }

    @Override
    public synchronized void subscribe(String jdbcUrl, String username, String password,
                                       Set<String> tables, String fromPosition, CdcHandler handler) throws Exception {
        if (handler == null) {
            throw new IllegalArgumentException("事件回调不能为空");
        }
        stop();
        JdbcUrl.Parsed parsed = JdbcUrl.parse(jdbcUrl);
        Properties props = new Properties();
        props.setProperty("connector.class", CONNECTOR_BY_PROTOCOL.getOrDefault(protocol,
                CONNECTOR_BY_PROTOCOL.get("mysql")));
        props.setProperty("database.hostname", parsed.host());
        props.setProperty("database.port", Integer.toString(parsed.port() > 0 ? parsed.port() : defaultPort(protocol)));
        props.setProperty("database.user", username == null || username.isBlank() ? "root" : username);
        props.setProperty("database.password", password == null ? "" : password);
        if (parsed.database() != null && !parsed.database().isBlank()) {
            if ("sqlserver".equals(protocol)) {
                // SQL Server 的库清单属性是 database.names（逗号分隔），
                // database.dbname/database.include.list 对它无效（2026-12-16 修）
                props.setProperty("database.names", parsed.database());
            } else if ("postgresql".equals(protocol)) {
                // PostgreSQL 是单库连接器，**不得**下发 database.include.list：pgoutput 解码 RELATION 时
                // TableId 的 catalog 为 null，库白名单过滤器按 catalog 判定 → 所有表被判「已过滤」、
                // 关系永不登记、变更在进 handler 前丢弃（表象 running=true 零事件，2026-12-15 定因）
                props.setProperty("database.dbname", parsed.database());
            } else {
                props.setProperty("database.dbname", parsed.database());
                // 表名带库前缀（db.table）时把该库一并加入白名单，否则跨库订阅会被静默过滤
                props.setProperty("database.include.list", withTableDatabases(parsed.database(), tables));
            }
        }
        // SQL Server 的 JDBC 驱动（10.x+）默认 encrypt=true，自签证书下连接校验必失败；
        // Debezium 不接受整条 JDBC URL，只认 database.encrypt / database.trustServerCertificate，
        // 所以要把 URL 里的这两个参数透传给连接器（2026-12-16 修）
        if ("sqlserver".equals(protocol) && parsed.tail() != null && !parsed.tail().isBlank()) {
            for (String part : parsed.tail().split(";")) {
                int eq = part.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String key = part.substring(0, eq).trim();
                String value = part.substring(eq + 1).trim();
                if ("encrypt".equalsIgnoreCase(key)) {
                    props.setProperty("database.encrypt", value);
                } else if ("trustServerCertificate".equalsIgnoreCase(key)) {
                    props.setProperty("database.trustServerCertificate", value);
                }
            }
        }
        // PG 默认走 pgoutput（PG10+ 内置插件，官方镜像自带）；decoderbufs 已不在默认镜像且需白名单
        if ("postgresql".equals(protocol)) {
            props.putIfAbsent("plugin.name", "pgoutput");
            // PG connector 的 table.include.list 只认 schema.table 两段式（写成 database.schema.table
            // 会让过滤器整条不匹配任何表 → 恒零事件）；调用方给裸表名时补 public.<表>
            if (tables != null && !tables.isEmpty()) {
                java.util.LinkedHashSet<String> include = new java.util.LinkedHashSet<>();
                java.util.LinkedHashSet<String> schemas = new java.util.LinkedHashSet<>();
                for (String t : tables) {
                    include.add(t);
                    int dot = t.lastIndexOf('.');
                    if (dot > 0) {
                        // 调用方给 schema.table 时按该 schema 放行（原先写死 public，跨 schema 订阅必零事件）
                        schemas.add(t.substring(0, dot));
                    } else {
                        include.add("public." + t);
                        schemas.add("public");
                    }
                }
                props.setProperty("table.include.list", String.join(",", include));
                props.setProperty("schema.include.list", String.join(",", schemas));
            }
        }
        String listen = (parsed.database() == null || parsed.database().isBlank()
                ? protocol : parsed.database()) + "-cdc";
        // Debezium 3.x 的 topic.prefix 为必填项，缺失时引擎启动即以配置无效终止（running 假象之外的真因）
        props.setProperty("topic.prefix", listen);
        DebeziumPassiveCollector c = new DebeziumPassiveCollector(protocol, listen, props, fromPosition, offset -> {
            if (offset != null && !offset.isEmpty()) {
                java.util.Map.Entry<java.nio.ByteBuffer, java.nio.ByteBuffer> first =
                        offset.entrySet().iterator().next();
                if (first.getValue() != null) {
                    byte[] bytes = new byte[first.getValue().remaining()];
                    first.getValue().get(bytes);
                    position.set(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
                }
            }
        });
        Set<String> wanted = tables == null || tables.isEmpty() ? Set.of() : Set.copyOf(tables);
        c.setHandler(new DataHandler() {
            @Override
            public void handle(String pipelineId, DataEnvelope envelope) {
                Map<String, Object> data = envelope.getParsed();
                String table = String.valueOf(data.getOrDefault("_cdc_table", ""));
                // PG 表名带 schema 前缀时与 wanted 的裸表名比对需取最后一段，
                // 且表名本身只保留裸名对外暴露（与 MySQL 口径一致）
                String bareTable = table.contains(".") ? table.substring(table.lastIndexOf('.') + 1) : table;
                if (!wanted.isEmpty() && !wanted.contains(table) && !wanted.contains(bareTable)
                        && !wanted.contains(parsed.database() + "." + bareTable)) {
                    log.debug("[cdc-engine] 跳过非订阅表: table={}, wanted={}", table, wanted);
                    return;
                }
                table = bareTable;
                @SuppressWarnings("unchecked")
                Map<String, Object> before = data.get("before") instanceof Map ? (Map<String, Object>) data.get("before") : Map.of();
                @SuppressWarnings("unchecked")
                Map<String, Object> after = data.get("after") instanceof Map ? (Map<String, Object>) data.get("after") : Map.of();
                Object ts = data.get("_cdc_ts");
                long tsMs = ts instanceof Number n ? n.longValue() : System.currentTimeMillis();
                try {
                    handler.handle(new CdcEvent(
                            String.valueOf(data.getOrDefault("_cdc_op", "")),
                            String.valueOf(data.getOrDefault("_cdc_db", "")),
                            table, before, after, tsMs,
                            String.valueOf(data.getOrDefault("_cdc_raw", ""))));
                } catch (Exception e) {
                    log.error("[cdc-engine] 事件回调失败 table={}: {}", table, e.getMessage(), e);
                }
            }
        });
        if (tables != null) {
            for (String t : tables) {
                c.registerMapping(t, t);
                subscribedTables.add(t);
            }
        }
        c.start();
        collector = c;
    }

    @Override
    public synchronized void stop() {
        DebeziumPassiveCollector c = collector;
        collector = null;
        subscribedTables.clear();
        if (c != null) {
            try {
                c.stop();
            } catch (RuntimeException e) {
                log.debug("[cdc-engine] 停止采集器失败: {}", e.getMessage());
            }
        }
    }

    @Override
    public String position() {
        return position.get();
    }

    /**
     * 把表名里带的库前缀并入库白名单（MySQL 族跨库订阅必需）。
     *
     * @param defaultDatabase 连接串里的库，可为空
     * @param tables          调用方给的表集合，元素可带 {@code 库.表} 前缀
     * @return 逗号分隔的库清单
     */
    private static String withTableDatabases(String defaultDatabase, Set<String> tables) {
        java.util.LinkedHashSet<String> databases = new java.util.LinkedHashSet<>();
        if (defaultDatabase != null && !defaultDatabase.isBlank()) {
            databases.add(defaultDatabase);
        }
        if (tables != null) {
            for (String table : tables) {
                int dot = table.indexOf('.');
                if (dot > 0) {
                    databases.add(table.substring(0, dot));
                }
            }
        }
        return String.join(",", databases);
    }

    private int defaultPort(String p) {
        return switch (p) {
            case "postgresql" -> 5432;
            case "sqlserver" -> 1433;
            default -> 3306;
        };
    }
}
