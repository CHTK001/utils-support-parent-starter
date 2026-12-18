package com.chua.datasource.support.engine;

import com.chua.common.support.database.JdbcUtils;
import com.chua.common.support.lang.datasource.engine.cdc.CdcCapability;
import com.chua.common.support.lang.datasource.engine.cdc.CdcEngine;
import com.chua.common.support.lang.datasource.engine.cdc.CdcEvent;
import com.chua.common.support.lang.datasource.engine.cdc.CdcHandler;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.datasource.support.url.JdbcUrl;
import lombok.extern.slf4j.Slf4j;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * TiDB 的 {@link CdcEngine} 实现：轮询快照差异（SPI 别名 {@code tidb}）。
 *
 * <h2>为什么不是日志式</h2>
 * <p>TiDB 不提供 MySQL binlog（{@code log_bin} 恒为 OFF），日志式捕获只有 TiCDC（独立组件 + Kafka/对象存储）
 * 与 TiKV CDC 客户端两条路，都不在本仓依赖范围内。因此本实现按「定时全表快照 + 内容差异」捕获
 * INSERT / UPDATE / DELETE，能力位与日志式一致，但有三条必须写进调用方认知的差异：</p>
 * <ul>
 *   <li><b>延迟</b> = 轮询间隔（{@code cdc.interval}，默认 2000ms），不是亚秒级顺流；</li>
 *   <li><b>成本</b> = 每轮扫一遍订阅表（按主键分页），表越大越贵；{@code cdc.maxRows} 是硬顶，超了失败而不是静默漏行；</li>
 *   <li><b>进程重启后</b>增量状态丢失：下一轮当作基线重投全量（INSERT 语义），下游按主键 UPSERT 幂等消费；
 *       停机期间的变更不再单独补事件（新基线已是当前状态），要补请先做一次全量同步。</li>
 * </ul>
 *
 * <p>UPDATE / DELETE 的 {@code before} 只带主键列（差异捕获不保留旧行全量内容），语义与
 * 「按主键定位并重写」一致；需要旧行全量值的场景请在消费侧自行留底。</p>
 *
 * <p>入参里的 {@code jdbcUrl} 是 TiDB 的 JDBC 串（{@code jdbc:mysql://host:3306/db?...} 或
 * {@code jdbc:tidb://host:3306/db?...}，两者都能解析）；附加参数写在查询串里：
 * {@code cdc.interval}（毫秒）、{@code cdc.pageSize}（每页行数）、{@code cdc.maxRows}（单表行数硬顶）、
 * {@code cdc.snapshot=no_data}（首次不投全量，只建基线）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("tidb")
public class TidbCdcEngine implements CdcEngine {

    /** SPI 别名（与 {@code Dialect#protocol()} 的 tidb 对齐，Engine#cdcEngine 按它解析）。 */
    public static final String SPI_NAME = "tidb";

    /** 捕获方式标识。 */
    public static final String KIND = "tidb-snapshot-diff";

    /** 默认轮询间隔（毫秒）。 */
    private static final long DEFAULT_INTERVAL_MILLIS = 2000L;

    /** 默认每页行数。 */
    private static final int DEFAULT_PAGE_SIZE = 1000;

    /** 默认单表行数硬顶（超出即失败，避免把整库塞进堆）。 */
    private static final int DEFAULT_MAX_ROWS = 200_000;

    /** 进程内基线缓存：键是「连接串 + 表集合」，供多轮有界窗口之间续用差异状态。 */
    private static final Map<String, Map<String, TableState>> BASELINES = new ConcurrentHashMap<>(4);

    /** 基线缓存条目上限，超过即整体丢弃（下一轮重投全量，不影响幂等消费）。 */
    private static final int BASELINE_CACHE_MAX = 16;

    private volatile boolean running;

    private volatile Thread worker;

    private volatile Throwable failure;

    private final AtomicReference<String> position = new AtomicReference<>();

    private volatile long intervalMillis = DEFAULT_INTERVAL_MILLIS;

    private volatile int pageSize = DEFAULT_PAGE_SIZE;

    private volatile int maxRows = DEFAULT_MAX_ROWS;

    private volatile boolean snapshot = true;

    private volatile Consumer<Throwable> failureListener;

    @Override
    public String kind() {
        return KIND;
    }

    @Override
    public boolean supports(String protocol) {
        return protocol != null && "tidb".equals(protocol.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * 设置轮询间隔。
     *
     * @param millis 毫秒，小于等于 0 时保持默认
     */
    public void setIntervalMillis(long millis) {
        if (millis > 0) {
            this.intervalMillis = millis;
        }
    }

    /**
     * 设置每页行数。
     *
     * @param size 行数，小于等于 0 时保持默认
     */
    public void setPageSize(int size) {
        if (size > 0) {
            this.pageSize = size;
        }
    }

    /**
     * 设置单表行数硬顶。
     *
     * @param size 行数，小于等于 0 时保持默认
     */
    public void setMaxRows(int size) {
        if (size > 0) {
            this.maxRows = size;
        }
    }

    /**
     * 设置首次（无基线时）是否把全量行当 INSERT 投递。
     *
     * @param enabled true 投递（默认），false 只建基线
     */
    public void setSnapshot(boolean enabled) {
        this.snapshot = enabled;
    }

    /**
     * 注册失败回调（订阅线程内部异常时通知宿主，避免只留日志）。
     *
     * @param listener 回调，可为 null
     */
    public void onFailure(Consumer<Throwable> listener) {
        this.failureListener = listener;
    }

    /**
     * 最近一次订阅线程的失败原因。
     *
     * @return 异常，未失败或已恢复时返回 null
     */
    public Throwable failure() {
        return failure;
    }

    @Override
    public CdcCapability probe(String jdbcUrl, String username, String password, Map<String, Object> options) {
        JdbcUrl.Parsed parsed;
        try {
            parsed = JdbcUrl.parse(jdbcUrl);
        } catch (RuntimeException e) {
            return CdcCapability.unavailable("连接串不可解析: " + jdbcUrl,
                    List.of(String.valueOf(e.getMessage())),
                    List.of("传入 jdbc:mysql://host:3306/db 或 jdbc:tidb://host:4000/db 形态的连接串"),
                    List.of());
        }
        List<CdcCapability.Check> checks = new ArrayList<>();
        String user = StringUtils.isEmpty(username) ? "root" : username;
        try (Connection conn = JdbcUtils.getConnection(jdbcUrl, user, password == null ? "" : password)) {
            checks.add(new CdcCapability.Check("connect", true, parsed.host() + ":" + parsed.port(), "可建立连接"));
            String version = version(conn);
            checks.add(new CdcCapability.Check("product", isTidb(version), version, "版本串含 TiDB"));
            boolean readable = readableInformationSchema(conn);
            checks.add(new CdcCapability.Check("information_schema", readable,
                    readable ? "可读" : "不可读", "可读（解析主键需要）"));
            if (!isTidb(version)) {
                return CdcCapability.unavailable("连到 " + version + "，未识别为 TiDB",
                        List.of("版本串不含 TiDB，可能连到了 MySQL/MariaDB"),
                        List.of("TiDB 请用 jdbc:tidb:// 与 dbType=tidb；MySQL/MariaDB 用 mysql 的 binlog CDC"),
                        checks);
            }
            if (!readable) {
                return CdcCapability.unavailable("TiDB 无法读取 information_schema",
                        List.of("information_schema 查询失败（账号权限不足）"),
                        List.of("给该账号授予目标库的 SELECT 与 information_schema 读取权限"),
                        checks);
            }
            return CdcCapability.available(KIND,
                    "TiDB 无 binlog，本实现按轮询快照差异捕获（延迟=轮询间隔，成本=每轮扫表）", checks);
        } catch (Exception e) {
            return CdcCapability.unavailable("无法建立连接，CDC 可用性未知",
                    List.of(String.valueOf(e.getMessage())),
                    List.of("先确认服务端可达、账号口令正确，再重新探测"),
                    checks);
        }
    }

    /**
     * 读取服务端版本串。
     *
     * @param conn 连接
     * @return 版本串，读不到时返回空串
     */
    private static String version(Connection conn) {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT VERSION()")) {
            return rs.next() ? StringUtils.defaultString(rs.getString(1)) : "";
        } catch (SQLException e) {
            return "";
        }
    }

    /**
     * 判断版本串是否 TiDB。
     *
     * @param version 版本串
     * @return 是 TiDB 返回 true
     */
    private static boolean isTidb(String version) {
        return version != null && version.toLowerCase(Locale.ROOT).contains("tidb");
    }

    /**
     * 试读 information_schema（解析主键必需）。
     *
     * @param conn 连接
     * @return 可读返回 true
     */
    private static boolean readableInformationSchema(Connection conn) {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()")) {
            rs.next();
            return true;
        } catch (SQLException e) {
            return false;
        }
    }

    @Override
    public synchronized void subscribe(String jdbcUrl, String username, String password,
                                       Set<String> tables, String fromPosition, CdcHandler handler) throws Exception {
        if (handler == null) {
            throw new IllegalArgumentException("事件回调不能为空");
        }
        stop();
        JdbcUrl.Parsed parsed = JdbcUrl.parse(jdbcUrl);
        applyUrlOptions(parsed.tail());
        String database = parsed.database();
        List<String> wanted = wantedTables(tables, database);
        if (database == null || database.isBlank()) {
            if (wanted.isEmpty()) {
                throw new IllegalStateException("连接串未带库名且未指定表，无法确定订阅范围");
            }
            database = databaseOf(wanted.get(0));
        }
        String stateKey = stateKey(jdbcUrl, database, wanted);
        running = true;
        failure = null;
        Thread thread = new Thread(() -> loop(jdbcUrl, username, password, database, wanted, stateKey, handler),
                "tidb-cdc-" + database);
        thread.setDaemon(true);
        worker = thread;
        thread.start();
        log.info("[tidb-cdc] 已启动: database={}, tables={}, interval={}ms, pageSize={}, snapshot={}",
                database, wanted.isEmpty() ? "ALL" : wanted, intervalMillis, pageSize, snapshot);
    }

    /**
     * 从连接串查询参数读取运行参数。
     *
     * @param tail 查询串（{@code ?a=b&c=d}），可为空
     */
    private void applyUrlOptions(String tail) {
        for (Map.Entry<String, String> entry : parseTail(tail).entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            try {
                switch (key) {
                    case "cdc.interval" -> setIntervalMillis(Long.parseLong(value));
                    case "cdc.pageSize" -> setPageSize(Integer.parseInt(value));
                    case "cdc.maxRows" -> setMaxRows(Integer.parseInt(value));
                    case "cdc.snapshot" -> setSnapshot(!"no_data".equalsIgnoreCase(value));
                    default -> {
                        // 其它查询参数交给驱动，不在这里解释
                    }
                }
            } catch (NumberFormatException e) {
                log.warn("[tidb-cdc] 忽略非法参数 {}={}", key, value);
            }
        }
    }

    /**
     * 解析查询串。
     *
     * @param tail 查询串
     * @return 键值对（保持出现顺序）
     */
    private static Map<String, String> parseTail(String tail) {
        Map<String, String> result = new LinkedHashMap<>();
        if (tail == null || tail.isBlank()) {
            return result;
        }
        String normalized = tail.startsWith("?") ? tail.substring(1) : tail;
        for (String pair : normalized.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            result.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
        }
        return result;
    }

    /**
     * 归一订阅表名（支持 {@code 库.表} 与裸表名）。
     *
     * @param tables   调用方给的表集合
     * @param database 连接串里的库名
     * @return 归一后的列表（空表示整库）
     */
    private static List<String> wantedTables(Set<String> tables, String database) {
        if (tables == null || tables.isEmpty()) {
            return List.of();
        }
        Set<String> result = new LinkedHashSet<>();
        for (String table : tables) {
            if (StringUtils.isEmpty(table)) {
                continue;
            }
            String trimmed = table.trim();
            if (trimmed.contains(".")) {
                result.add(trimmed);
            } else if (database != null && !database.isBlank()) {
                result.add(database + "." + trimmed);
            } else {
                result.add(trimmed);
            }
        }
        return new ArrayList<>(result);
    }

    /**
     * 取表名里的库前缀。
     *
     * @param qualified 库.表
     * @return 库名
     */
    private static String databaseOf(String qualified) {
        int dot = qualified.indexOf('.');
        return dot > 0 ? qualified.substring(0, dot) : qualified;
    }

    /**
     * 取表名（去掉库前缀）。
     *
     * @param qualified 库.表
     * @return 表名
     */
    private static String tableOf(String qualified) {
        int dot = qualified.indexOf('.');
        return dot > 0 ? qualified.substring(dot + 1) : qualified;
    }

    /**
     * 基线缓存键。
     *
     * @param jdbcUrl  连接串
     * @param database 库名
     * @param wanted   订阅表
     * @return 缓存键
     */
    private static String stateKey(String jdbcUrl, String database, List<String> wanted) {
        List<String> sorted = new ArrayList<>(wanted);
        sorted.sort(String::compareTo);
        return jdbcUrl + "|" + database + "|" + String.join(",", sorted);
    }

    /**
     * 订阅线程主循环：每轮抓一次快照并与上一轮比较。
     *
     * @param jdbcUrl  连接串
     * @param username 账号
     * @param password 口令
     * @param database 库名
     * @param wanted   订阅表（空表示整库）
     * @param stateKey 基线缓存键
     * @param handler  事件回调
     */
    private void loop(String jdbcUrl, String username, String password, String database,
                      List<String> wanted, String stateKey, CdcHandler handler) {
        String user = StringUtils.isEmpty(username) ? "root" : username;
        while (running) {
            long started = System.currentTimeMillis();
            try (Connection conn = JdbcUtils.getConnection(jdbcUrl, user, password == null ? "" : password)) {
                cycle(conn, database, wanted, stateKey, jdbcUrl, handler);
            } catch (Exception e) {
                if (!running) {
                    return;
                }
                failure = e;
                running = false;
                log.error("[tidb-cdc] 订阅失败: database={}, msg={}", database, e.getMessage(), e);
                notifyFailure(e);
                return;
            }
            sleepQuietly(intervalMillis - (System.currentTimeMillis() - started));
        }
    }

    /**
     * 单轮：抓快照 → 与基线比较 → 投递差异 → 替换基线。
     *
     * @param conn     连接
     * @param database 库名
     * @param wanted   订阅表（空表示整库）
     * @param stateKey 基线缓存键
     * @param jdbcUrl  连接串（仅用于缓存键判重）
     * @param handler  事件回调
     * @throws Exception 读取失败
     */
    private void cycle(Connection conn, String database, List<String> wanted, String stateKey,
                       String jdbcUrl, CdcHandler handler) throws Exception {
        List<String> tables = wanted.isEmpty() ? listTables(conn, database) : wanted;
        Map<String, TableState> previous = BASELINES.get(stateKey);
        Map<String, TableState> next = new LinkedHashMap<>();
        int emitted = 0;
        for (String qualified : tables) {
            String tableDatabase = databaseOf(qualified);
            String table = tableOf(qualified);
            List<String> primaryKeys = primaryKeys(conn, tableDatabase, table);
            if (primaryKeys.isEmpty()) {
                throw new IllegalStateException("表 " + qualified + " 无主键，轮询式 CDC 无法定位行");
            }
            List<String> columns = columns(conn, tableDatabase, table);
            Map<String, RowStamp> rows = readRows(conn, tableDatabase, table, primaryKeys, columns, qualified);
            TableState before = previous == null ? null : previous.get(qualified);
            emitted += emit(qualified, tableDatabase, table, before, rows, handler);
            next.put(qualified, new TableState(rows));
        }
        if (BASELINES.size() >= BASELINE_CACHE_MAX && !BASELINES.containsKey(stateKey)) {
            BASELINES.clear();
            log.info("[tidb-cdc] 基线缓存已达上限，清空后按全量重投（下游需按主键幂等）");
        }
        BASELINES.put(stateKey, next);
        position.set("{\"ts\":" + System.currentTimeMillis() + ",\"tables\":" + next.size()
                + ",\"emitted\":" + emitted + "}");
    }

    /**
     * 投递差异事件。
     *
     * @param qualified 库.表
     * @param database  库名
     * @param table     表名
     * @param previous  上一轮状态，首次为 null
     * @param current   本轮快照
     * @param handler   事件回调
     * @return 投递的事件数
     * @throws Exception 回调失败（按至少一次语义终止订阅）
     */
    private int emit(String qualified, String database, String table, TableState previous,
                     Map<String, RowStamp> current, CdcHandler handler) throws Exception {
        int count = 0;
        if (previous == null) {
            if (!snapshot) {
                log.debug("[tidb-cdc] 首次基线（no_data）: {}", qualified);
                return 0;
            }
            for (RowStamp stamp : current.values()) {
                handler.handle(event("INSERT", database, table, Map.of(), stamp.row()));
                count++;
            }
            return count;
        }
        Map<String, RowStamp> old = previous.rows();
        for (Map.Entry<String, RowStamp> entry : old.entrySet()) {
            if (!current.containsKey(entry.getKey())) {
                handler.handle(event("DELETE", database, table, entry.getValue().pk(), Map.of()));
                count++;
            }
        }
        for (Map.Entry<String, RowStamp> entry : current.entrySet()) {
            RowStamp before = old.get(entry.getKey());
            RowStamp now = entry.getValue();
            if (before == null) {
                handler.handle(event("INSERT", database, table, Map.of(), now.row()));
                count++;
                continue;
            }
            if (before.hash() != now.hash()) {
                handler.handle(event("UPDATE", database, table, before.pk(), now.row()));
                count++;
            }
        }
        return count;
    }

    /**
     * 构造一条归一化事件。
     *
     * @param op       操作
     * @param database 库名
     * @param table    表名
     * @param before   变更前（主键列），可为空
     * @param after    变更后整行，可为空
     * @return 事件
     */
    private static CdcEvent event(String op, String database, String table,
                                  Map<String, Object> before, Map<String, Object> after) {
        return new CdcEvent(op, database, table, before, after, System.currentTimeMillis(), null);
    }

    /**
     * 列出库内全部基础表。
     *
     * @param conn     连接
     * @param database 库名
     * @return 库.表 列表
     * @throws SQLException 元数据读取失败
     */
    private static List<String> listTables(Connection conn, String database) throws SQLException {
        List<String> tables = new ArrayList<>();
        DatabaseMetaData meta = conn.getMetaData();
        try (ResultSet rs = meta.getTables(database, null, "%", new String[]{"TABLE"})) {
            while (rs.next()) {
                tables.add(database + "." + rs.getString("TABLE_NAME"));
            }
        }
        return tables;
    }

    /**
     * 读取主键列（按 KEY_SEQ 排序）。
     *
     * @param conn     连接
     * @param database 库名
     * @param table    表名
     * @return 主键列名列表（无主键返回空）
     * @throws SQLException 元数据读取失败
     */
    private static List<String> primaryKeys(Connection conn, String database, String table) throws SQLException {
        List<Map.Entry<Integer, String>> ordered = new ArrayList<>();
        try (ResultSet rs = conn.getMetaData().getPrimaryKeys(database, null, table)) {
            while (rs.next()) {
                ordered.add(Map.entry(rs.getInt("KEY_SEQ"), rs.getString("COLUMN_NAME")));
            }
        }
        ordered.sort(Map.Entry.comparingByKey());
        List<String> keys = new ArrayList<>(ordered.size());
        for (Map.Entry<Integer, String> entry : ordered) {
            keys.add(entry.getValue());
        }
        return keys;
    }

    /**
     * 读取表列名（按表定义顺序）。
     *
     * @param conn     连接
     * @param database 库名
     * @param table    表名
     * @return 列名列表
     * @throws SQLException 元数据读取失败
     */
    private static List<String> columns(Connection conn, String database, String table) throws SQLException {
        List<Map.Entry<Integer, String>> ordered = new ArrayList<>();
        try (ResultSet rs = conn.getMetaData().getColumns(database, null, table, "%")) {
            while (rs.next()) {
                ordered.add(Map.entry(rs.getInt("ORDINAL_POSITION"), rs.getString("COLUMN_NAME")));
            }
        }
        ordered.sort(Map.Entry.comparingByKey());
        List<String> names = new ArrayList<>(ordered.size());
        for (Map.Entry<Integer, String> entry : ordered) {
            names.add(entry.getValue());
        }
        return names;
    }

    /**
     * 分页读取整表并计算行摘要。
     *
     * @param conn        连接
     * @param database    库名
     * @param table       表名
     * @param primaryKeys 主键列
     * @param columns     列名
     * @param qualified   库.表（仅用于错误提示）
     * @return 主键 → 行摘要（保持查询顺序）
     * @throws SQLException 查询失败或行数超顶
     */
    private Map<String, RowStamp> readRows(Connection conn, String database, String table,
                                           List<String> primaryKeys, List<String> columns,
                                           String qualified) throws SQLException {
        String orderBy = orderBy(primaryKeys);
        if (primaryKeys.size() == 1) {
            return readByKeyset(conn, database, table, primaryKeys, columns, qualified, orderBy);
        }
        // 复合主键：按主键排序 + OFFSET 分页（TiDB 支持行值比较但方言差异大，这里取最保守写法）
        Map<String, RowStamp> rows = new LinkedHashMap<>();
        String sql = "SELECT * FROM " + quote(database) + "." + quote(table) + " ORDER BY " + orderBy
                + " LIMIT ? OFFSET ?";
        int offset = 0;
        while (true) {
            try (java.sql.PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, pageSize);
                ps.setInt(2, offset);
                int read = collect(ps, primaryKeys, rows, qualified);
                if (read < pageSize) {
                    return rows;
                }
                offset += read;
            }
        }
    }

    /**
     * 单列主键走键集分页，避免深 OFFSET 的 O(n²) 扫描。
     *
     * @param conn        连接
     * @param database    库名
     * @param table       表名
     * @param primaryKeys 主键列（单列）
     * @param columns     列名
     * @param qualified   库.表
     * @param orderBy     排序子句
     * @return 主键 → 行摘要
     * @throws SQLException 查询失败
     */
    private Map<String, RowStamp> readByKeyset(Connection conn, String database, String table,
                                               List<String> primaryKeys, List<String> columns,
                                               String qualified, String orderBy) throws SQLException {
        Map<String, RowStamp> rows = new LinkedHashMap<>();
        String pk = primaryKeys.get(0);
        String base = "SELECT * FROM " + quote(database) + "." + quote(table);
        String first = base + " ORDER BY " + orderBy + " LIMIT ?";
        String nextSql = base + " WHERE " + quote(pk) + " > ? ORDER BY " + orderBy + " LIMIT ?";
        Object last = null;
        boolean firstPage = true;
        while (true) {
            try (java.sql.PreparedStatement ps = conn.prepareStatement(firstPage ? first : nextSql)) {
                if (firstPage) {
                    ps.setInt(1, pageSize);
                } else {
                    ps.setObject(1, last);
                    ps.setInt(2, pageSize);
                }
                List<Object> keys = new ArrayList<>();
                int read = collect(ps, primaryKeys, rows, qualified, keys);
                if (read < pageSize) {
                    return rows;
                }
                // 用本页最后一行主键继续，避免 OFFSET 深翻
                last = keys.get(keys.size() - 1);
                if (last == null) {
                    return rows;
                }
                firstPage = false;
            }
        }
    }

    /**
     * 收集一页结果。
     *
     * @param ps         语句
     * @param primaryKeys 主键列
     * @param rows       结果容器
     * @param qualified  库.表
     * @return 读到行数
     * @throws SQLException 读取失败
     */
    private int collect(java.sql.PreparedStatement ps, List<String> primaryKeys,
                        Map<String, RowStamp> rows, String qualified) throws SQLException {
        return collect(ps, primaryKeys, rows, qualified, null);
    }

    /**
     * 收集一页结果，需要键集续读时同时回传主键值。
     *
     * @param ps          语句
     * @param primaryKeys 主键列
     * @param rows        结果容器
     * @param qualified   库.表
     * @param outKeys     主键值收集器，可为 null
     * @return 读到行数
     * @throws SQLException 读取失败
     */
    private int collect(java.sql.PreparedStatement ps, List<String> primaryKeys,
                        Map<String, RowStamp> rows, String qualified, List<Object> outKeys) throws SQLException {
        int read = 0;
        try (ResultSet rs = ps.executeQuery()) {
            ResultSetMetaData meta = rs.getMetaData();
            int columnCount = meta.getColumnCount();
            Set<String> pkSet = new HashSet<>(primaryKeys);
            while (rs.next()) {
                read++;
                Map<String, Object> row = new LinkedHashMap<>(Math.max(16, columnCount));
                Map<String, Object> pk = new LinkedHashMap<>(4);
                long hash = HashMix.SEED;
                for (int i = 1; i <= columnCount; i++) {
                    String name = meta.getColumnLabel(i);
                    Object value = rs.getObject(i);
                    row.put(name, value);
                    if (pkSet.contains(name)) {
                        pk.put(name, value);
                        if (outKeys != null && primaryKeys.size() == 1) {
                            outKeys.add(value);
                        }
                    }
                    hash = HashMix.mix(hash, value);
                }
                String key = keyOf(primaryKeys, pk);
                if (rows.size() >= maxRows) {
                    throw new IllegalStateException("表 " + qualified + " 行数超过上限 " + maxRows
                            + "（cdc.maxRows），请缩小订阅范围或调大上限");
                }
                rows.put(key, new RowStamp(pk, hash, row));
            }
        }
        return read;
    }

    /**
     * 行键：主键值按列顺序拼接（以不可见分隔符隔离，避免值本身含分隔符时串键）。
     *
     * @param primaryKeys 主键列
     * @param pk          主键值
     * @return 行键
     */
    private static String keyOf(List<String> primaryKeys, Map<String, Object> pk) {
        StringBuilder sb = new StringBuilder();
        for (String column : primaryKeys) {
            sb.append(normalize(pk.get(column))).append('\u0001');
        }
        return sb.toString();
    }

    /**
     * 归一单元值：数组按 Base64 展开，其余用 String.valueOf（哈希与键都按此口径）。
     *
     * @param value 原值
     * @return 文本
     */
    private static String normalize(Object value) {
        if (value == null) {
            return "\u0000";
        }
        if (value instanceof byte[] bytes) {
            return Base64.getEncoder().encodeToString(bytes);
        }
        return String.valueOf(value);
    }

    /**
     * 排序子句。
     *
     * @param primaryKeys 主键列
     * @return 子句
     */
    private static String orderBy(List<String> primaryKeys) {
        StringBuilder sb = new StringBuilder();
        for (String key : primaryKeys) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(quote(key));
        }
        return sb.toString();
    }

    /**
     * 标识符引用（反引号，MySQL/TiDB 口径）。
     *
     * @param identifier 标识符
     * @return 引用后的标识符
     */
    private static String quote(String identifier) {
        return "`" + identifier.replace("`", "``") + "`";
    }

    /**
     * 可中断的休眠。
     *
     * @param millis 毫秒
     */
    private void sleepQuietly(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }

    /**
     * 通知宿主订阅线程失败。
     *
     * @param error 异常
     */
    private void notifyFailure(Throwable error) {
        Consumer<Throwable> listener = failureListener;
        if (listener == null) {
            return;
        }
        try {
            listener.accept(error);
        } catch (Exception e) {
            log.warn("[tidb-cdc] 失败回调抛出异常: {}", e.getMessage());
        }
    }

    @Override
    public synchronized void stop() {
        running = false;
        Thread thread = worker;
        worker = null;
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(3000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public String position() {
        return position.get();
    }

    /**
     * 单表快照状态。
     *
     * @param rows 行键 → 行摘要
     */
    private record TableState(Map<String, RowStamp> rows) {
    }

    /**
     * 行摘要：主键值、内容哈希与整行（整行只在当前轮持有，基线里也只存整行用于首次投递）。
     *
     * @param pk   主键列值
     * @param hash 内容哈希
     * @param row  整行
     */
    private record RowStamp(Map<String, Object> pk, long hash, Map<String, Object> row) {

        /**
         * 紧凑构造器：行与主键都做不可变拷贝（允许 null 列值，不能用 {@link Map#copyOf}）。
         */
        private RowStamp {
            pk = immutable(pk);
            row = immutable(row);
        }

        /**
         * 允许 null 值的不可变拷贝。
         *
         * @param source 源行
         * @return 不可变副本
         */
        private static Map<String, Object> immutable(Map<String, Object> source) {
            if (source == null || source.isEmpty()) {
                return Map.of();
            }
            return java.util.Collections.unmodifiableMap(new LinkedHashMap<>(source));
        }
    }

    /**
     * 64 位内容哈希（FNV-1a 变体，逐单元混入；只用于「是否变化」判定，不参与跨实现对账）。
     */
    private static final class HashMix {

        /** 初始值。 */
        private static final long SEED = 0xcbf29ce484222325L;

        /** FNV 质数。 */
        private static final long PRIME = 0x100000001b3L;

        /**
         * 工具类不允许实例化。
         */
        private HashMix() {
        }

        /**
         * 混入一个单元值。
         *
         * @param hash  当前哈希
         * @param value 单元值
         * @return 新哈希
         */
        private static long mix(long hash, Object value) {
            String text = normalize(value);
            for (int i = 0; i < text.length(); i++) {
                hash ^= text.charAt(i);
                hash *= PRIME;
            }
            return hash * 31 + 0x9e3779b97f4a7c15L;
        }
    }
}
