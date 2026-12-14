package com.chua.datasource.support.engine;

import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.engine.ShardKey;
import com.chua.common.support.lang.datasource.engine.ShardRule;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Engine} 门户测试（分表 / 多数据源部分）：真实 H2 内存库、真实执行器绑定。
 *
 * <p>门户口径：调用方只经 {@link Engine} 契约使用——
 * {@code shardedInsert / shardedQuery / shardedCount / ensureShardTables}
 * 与 {@code addDataSource / setDefaultDataSourceName / getExecutor(name) /
 * dataSourceNames / removeDataSource}。断言落在业务结论：
 * 「写进哪张物理表、按区间读回几片、计数求和、未注册回退单表、
 * 命名数据源隔离、默认切换后旧执行器不串库」。</p>
 *
 * <p>分库（多物理库的 MOD/INTERVAL 路由）在本类内用「两个 H2 内存库各注册一个数据源」
 * 覆盖命名隔离；真正的计算分片（ShardingSphere 复合数据源）在
 * {@code spring-support-datasource-starter} 运行时模块，不在本门户测试范围，
 * 其覆盖见数据源运行时管理验收报告。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
class EngineShardAndMultiDataSourceTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    /** 每个用例一个独立内存库，避免物理表互相污染。 */
    private String dbName() {
        return "shardtest" + SEQ.incrementAndGet() + "_" + System.nanoTime();
    }

    /** 用真实 H2 内存库构造一个 JdbcEngine 子类实例（只为走真实 JDBC 通道）。 */
    private JdbcEngine newEngine(String... urls) {
        JdbcEngine engine = new JdbcEngine() {
            @Override
            protected <T> List<T> executeNewQuery(String where, Object[] args, Class<T> clazz, int limit, int offset) {
                return List.of();
            }
        };
        for (int i = 0; i < urls.length; i++) {
            String name = i == 0 ? "default" : "db" + i;
            engine.addDataSource(name, jdbcDataSource(name, urls[i]));
        }
        return engine;
    }

    private EngineDataSource<DataSource> jdbcDataSource(String name, String url) {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(url);
        cfg.setDriverClassName("org.h2.Driver");
        cfg.setMaximumPoolSize(2);
        HikariDataSource pool = new HikariDataSource(cfg);
        Dialect dialect = Dialect.getExtension("h2");
        return new EngineDataSource<>() {
            @Override public String name() { return name; }
            @Override public DataSource getSource() { return pool; }
            @Override public EngineDataSource<DataSource> setSource(Object source) {
                throw new UnsupportedOperationException("运行期不支持替换数据源对象");
            }
            @Override public Dialect getDialect() { return dialect; }
            @Override public EngineDataSource<DataSource> setDialect(Dialect d) { return this; }
            @Override public String url() { return url; }
            @Override public String username() { return "sa"; }
            @Override public String password() { return ""; }
        };
    }

    private String h2Url(String db) {
        return "jdbc:h2:mem:" + db + ";DB_CLOSE_DELAY=-1;MODE=MySQL";
    }

    private Map<String, Object> row(long seq, LocalDateTime ingestTime) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("seq", seq);
        r.put("ingest_time", ingestTime);
        return r;
    }

    private Map<String, Object> row(String name, long id) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("id", id);
        r.put("name", name);
        return r;
    }

    private List<String> physicalTables(Engine engine) throws Exception {
        List<String> tables = new ArrayList<>();
        Connection conn = ((JdbcEngine) engine).getJdbcConnection();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='PUBLIC' ORDER BY TABLE_NAME")) {
            while (rs.next()) {
                tables.add(rs.getString(1));
            }
        } finally {
            conn.close();
        }
        return tables;
    }

    private long countValue(Map<String, Object> row) {
        Object v = row.values().iterator().next();
        return ((Number) v).longValue();
    }

    // ==================== 分表：时间型（按天） ====================

    /**
     * 按天分表写入后，物理表按日切分；区间查询只扫命中的片；计数跨片求和。
     */
    @Test
    void dailyShardingInsertQueryCount() throws Exception {
        JdbcEngine engine = newEngine(h2Url(dbName()));
        engine.registerShardRule(ShardRule.daily("dl_event", "ingest_time"));

        int affected = engine.shardedInsert("dl_event", List.of(
                row(1L, LocalDateTime.of(2026, 12, 12, 10, 0)),
                row(2L, LocalDateTime.of(2026, 12, 12, 23, 59)),
                row(3L, LocalDateTime.of(2026, 12, 13, 0, 1)),
                row(4L, LocalDateTime.of(2026, 12, 14, 12, 0))));
        assertEquals(4, affected);

        List<String> tables = physicalTables(engine);
        assertTrue(tables.contains("DL_EVENT_20261212") || tables.contains("dl_event_20261212"),
                "12 日物理表必须存在: " + tables);
        assertTrue(tables.contains("DL_EVENT_20261213") || tables.contains("dl_event_20261213"),
                "13 日物理表必须存在: " + tables);
        assertTrue(tables.contains("DL_EVENT_20261214") || tables.contains("dl_event_20261214"),
                "14 日物理表必须存在: " + tables);

        // 两端有界区间：只扫 [12日, 14日) 两片 → 3 行
        List<Map<String, Object>> window = engine.shardedQuery("dl_event",
                LocalDateTime.of(2026, 12, 12, 0, 0), LocalDateTime.of(2026, 12, 14, 0, 0), "seq", 0);
        assertEquals(3, window.size(), "12-14 两日必须 3 行: " + window);

        // 单日区间
        List<Map<String, Object>> oneDay = engine.shardedQuery("dl_event",
                LocalDateTime.of(2026, 12, 13, 0, 0), LocalDateTime.of(2026, 12, 14, 0, 0), "seq", 0);
        assertEquals(1, oneDay.size());
        assertEquals(3L, ((Number) oneDay.get(0).getOrDefault("seq", oneDay.get(0).get("SEQ"))).longValue());

        // 计数跨片求和（含开放端 → 全部已建片）
        assertEquals(4L, engine.shardedCount("dl_event", null, null));
        assertEquals(3L, engine.shardedCount("dl_event",
                LocalDateTime.of(2026, 12, 12, 0, 0), LocalDateTime.of(2026, 12, 14, 0, 0)));

        // limit 截断 + orderBy 合并排序
        List<Map<String, Object>> limited = engine.shardedQuery("dl_event", null, null, "seq", 2);
        assertEquals(2, limited.size());
        assertEquals(1L, ((Number) limited.get(0).getOrDefault("seq", limited.get(0).get("SEQ"))).longValue());
        assertEquals(2L, ((Number) limited.get(1).getOrDefault("seq", limited.get(1).get("SEQ"))).longValue());
    }

    // ==================== 分表：时间型（按月 / 按小时） ====================

    @Test
    void monthlyAndHourlySharding() throws Exception {
        JdbcEngine engine = newEngine(h2Url(dbName()));
        engine.registerShardRule(new ShardRule("m_event", ShardKey.MONTH, "ingest_time", 0, "Asia/Shanghai"));
        engine.registerShardRule(new ShardRule("h_event", ShardKey.HOUR, "ingest_time", 0, "Asia/Shanghai"));

        engine.shardedInsert("m_event", List.of(
                row(1L, LocalDateTime.of(2026, 11, 30, 23, 0)),
                row(2L, LocalDateTime.of(2026, 12, 1, 0, 0))));
        engine.shardedInsert("h_event", List.of(
                row(1L, LocalDateTime.of(2026, 12, 12, 12, 30)),
                row(2L, LocalDateTime.of(2026, 12, 12, 13, 15))));

        List<String> tables = physicalTables(engine);
        assertTrue(tables.stream().anyMatch(t -> t.equalsIgnoreCase("m_event_202611")), tables.toString());
        assertTrue(tables.stream().anyMatch(t -> t.equalsIgnoreCase("m_event_202612")), tables.toString());
        assertTrue(tables.stream().anyMatch(t -> t.equalsIgnoreCase("h_event_2026121212")), tables.toString());
        assertTrue(tables.stream().anyMatch(t -> t.equalsIgnoreCase("h_event_2026121213")), tables.toString());

        assertEquals(2L, engine.shardedCount("m_event", null, null));
        assertEquals(2L, engine.shardedCount("h_event", null, null));
        assertEquals(1L, engine.shardedCount("h_event",
                LocalDateTime.of(2026, 12, 12, 13, 0), LocalDateTime.of(2026, 12, 12, 14, 0)));
    }

    // ==================== 分表：数值型 ====================

    @Test
    void numberShardingInsertQueryCount() {
        JdbcEngine engine = newEngine(h2Url(dbName()));
        engine.registerShardRule(new ShardRule("num_event", ShardKey.NUMBER, "id", 100, "Asia/Shanghai"));

        int affected = engine.shardedInsert("num_event", List.of(
                row("zero", 0L), row("n99", 99L), row("n100", 100L), row("n250", 250L), row("neg", -1L)));
        assertEquals(5, affected);

        assertEquals(5L, engine.shardedCount("num_event", null, null));
        List<Map<String, Object>> all = engine.shardedQuery("num_event", null, null, "id", 0);
        assertEquals(5, all.size(), "数值分片全部已建片必须扫全: " + all);

        // 负数片号：-1 落在 -1 片（floor(-1/100) = -1），独立成片且能被扫到（5 行含负数行）
        // 数值分片不按时间区间裁剪：传时间窗也返回全量已建片计数
        assertEquals(5L, engine.shardedCount("num_event",
                LocalDateTime.of(2026, 1, 1, 0, 0), LocalDateTime.of(2026, 1, 2, 0, 0)),
                "数值分片计数不按时间区间过滤（区间参数忽略），负数片必须在内");
    }

    // ==================== 分表：建表 / 未注册回退 / 缺列拒绝 ====================

    @Test
    void ensureShardTablesAndFallbacks() throws Exception {
        JdbcEngine engine = newEngine(h2Url(dbName()));
        engine.registerShardRule(ShardRule.daily("ensure_event", "ingest_time"));

        Set<String> created = engine.ensureShardTables("ensure_event",
                LocalDateTime.of(2026, 12, 12, 0, 0), LocalDateTime.of(2026, 12, 15, 0, 0));
        assertEquals(3, created.size(), "12/13/14 三片必须建齐: " + created);
        assertTrue(created.stream().anyMatch(t -> t.equalsIgnoreCase("ensure_event_20261212")));
        assertTrue(created.stream().anyMatch(t -> t.equalsIgnoreCase("ensure_event_20261214")));
        // 物理表真实存在（元数据可枚举到）
        List<String> tables = physicalTables(engine);
        assertTrue(tables.stream().anyMatch(t -> t.equalsIgnoreCase("ensure_event_20261213")), tables.toString());
        // 幂等
        Set<String> again = engine.ensureShardTables("ensure_event",
                LocalDateTime.of(2026, 12, 12, 0, 0), LocalDateTime.of(2026, 12, 15, 0, 0));
        assertEquals(3, again.size());

        // 未注册规则 → IllegalStateException（可读错误，不静默）
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> engine.ensureShardTables("no_rule_event", null, null));
        assertTrue(ex.getMessage().contains("分表规则"), ex.getMessage());

        // 未注册规则的读写退化为单表直查/直写
        engine.executeSql("CREATE TABLE plain_event (seq BIGINT, ingest_time TIMESTAMP)");
        assertEquals(1, engine.shardedInsert("plain_event", List.of(row(9L, LocalDateTime.of(2026, 12, 12, 1, 0)))));
        assertEquals(1, engine.shardedQuery("plain_event", null, null, "seq", 0).size());
        assertEquals(1L, engine.shardedCount("plain_event", null, null));

        // 缺分片列整批拒绝，不猜片
        assertThrows(IllegalArgumentException.class, () ->
                engine.shardedInsert("ensure_event", List.of(Map.of("seq", 1L))));
    }

    // ==================== 多数据源：命名隔离与默认切换 ====================

    @Test
    void multiDataSourceIsolationAndDefaultSwitch() throws Exception {
        String urlA = h2Url(dbName());
        String urlB = h2Url(dbName());
        JdbcEngine engine = newEngine(urlA, urlB);

        // 注册盘点：首个为默认，两个都在册
        assertEquals("default", engine.getDefaultDataSourceName());
        assertEquals(Set.of("default", "db1"), engine.dataSourceNames());
        assertTrue(engine.hasDataSource("db1"));
        assertFalse(engine.hasDataSource("nope"));

        // 两个库各建同名表、各写不同行
        engine.executeSql("CREATE TABLE shared_t (id BIGINT, name VARCHAR(32))");
        engine.executeSql("INSERT INTO shared_t VALUES (1, '默认库')");
        engine.getExecutor("db1").execute("CREATE TABLE shared_t (id BIGINT, name VARCHAR(32))");
        engine.getExecutor("db1").execute("INSERT INTO shared_t VALUES (2, '命名库')");

        // 默认执行器查默认库，命名执行器查命名库——不串库
        assertEquals("默认库", engine.querySql("SELECT name FROM shared_t").get(0)
                .values().iterator().next());
        assertEquals("命名库", engine.getExecutor("db1").query("SELECT name FROM shared_t").get(0)
                .values().iterator().next());

        // 切换默认后，无参执行器跟随新默认；命名执行器绑定不变
        engine.setDefaultDataSourceName("db1");
        assertEquals("命名库", engine.querySql("SELECT name FROM shared_t").get(0)
                .values().iterator().next());
        assertEquals("默认库", engine.getExecutor("default").query("SELECT name FROM shared_t").get(0)
                .values().iterator().next());
        // 切回
        engine.setDefaultDataSourceName("default");
        assertEquals("默认库", engine.querySql("SELECT name FROM shared_t").get(0)
                .values().iterator().next());

        // 方言按名取
        assertNotNull(engine.getDialect("db1"));
        assertNotNull(engine.getDialect("default"));

        // 摘除命名数据源后：盘点剩默认、命名执行器不可用、默认不受影响
        engine.removeDataSource("db1");
        assertEquals(Set.of("default"), engine.dataSourceNames());
        assertTrue(engine.getExecutor("db1") == null, "摘除后命名执行器必须为 null");
        assertEquals(1L, countValue(engine.querySql("SELECT COUNT(*) AS c FROM shared_t").get(0)));
        // 摘除不存在的名称是无操作；null 名称明确拒绝
        engine.removeDataSource("not-exists");
        assertThrows(IllegalArgumentException.class, () -> engine.removeDataSource(null));
    }

    /**
     * 多数据源 + 分表组合：分表读写只落在当前默认数据源的库上，
     * 切默认后同一逻辑表的物理表互不可见（分库隔离的底层形态）。
     */
    @Test
    void shardingAcrossNamedDataSourcesIsolated() {
        String urlA = h2Url(dbName());
        String urlB = h2Url(dbName());
        JdbcEngine engine = newEngine(urlA, urlB);
        engine.registerShardRule(ShardRule.daily("iso_event", "ingest_time"));

        engine.shardedInsert("iso_event", List.of(row(1L, LocalDateTime.of(2026, 12, 12, 10, 0))));
        engine.setDefaultDataSourceName("db1");
        // db1 库里还没有物理表 → 读空、计数 0（不串到默认库）
        assertEquals(0, engine.shardedQuery("iso_event", null, null, "seq", 0).size());
        assertEquals(0L, engine.shardedCount("iso_event", null, null));

        engine.shardedInsert("iso_event", List.of(row(2L, LocalDateTime.of(2026, 12, 12, 11, 0))));
        assertEquals(1L, engine.shardedCount("iso_event", null, null));

        // 切回默认库：只能看到自己写的那一行
        engine.setDefaultDataSourceName("default");
        assertEquals(1L, engine.shardedCount("iso_event", null, null));
        List<Map<String, Object>> rows = engine.shardedQuery("iso_event", null, null, "seq", 0);
        assertEquals(1L, ((Number) rows.get(0).getOrDefault("seq", rows.get(0).get("SEQ"))).longValue());
    }

    // ==================== 能力声明 ====================

    @Test
    void unsupportedEngineDeclaresNoSharding() {
        Engine memory = Engine.create("memory");
        assertNotNull(memory);
        assertFalse(memory.supportsSharding(), "内存引擎未实现分表必须声明 false");
        assertThrows(UnsupportedOperationException.class,
                () -> memory.registerShardRule(ShardRule.daily("x", "ingest_time")));
        assertThrows(UnsupportedOperationException.class,
                () -> memory.shardedQuery("x", null, null, null, 0));
    }
}
