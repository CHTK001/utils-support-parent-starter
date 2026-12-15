package com.chua.http.support.engine;

import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.engine.AbstractEngine;
import com.chua.datasource.support.engine.FileEngine;
import com.chua.datasource.support.engine.JdbcEngine;
import com.chua.http.support.jdbc.HttpDataSource;
import com.chua.http.support.jdbc.HttpDriver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * HTTP 驱动门户测试：同一套 MySQL 官方风格电池对照三引擎。
 *
 * <p>被测门户 = {@link HttpEngine}（SPI 名 `http`）与 {@code java.sql.Driver} 双形态；
 * 对照组 = {@link JdbcEngine}（H2 直连）与 {@code FileEngine}（CSV 文件表）。
 * 三组共用同一份断言方法（{@link #battery(Engine, String)}），
 * HTTP 组额外经本机真实 HTTP 网关（H2 后端）走真实链路，不 mock 产品逻辑。</p>
 *
 * <p>数据集：`t(id,name,age,activated)` 五列同 {@code FileEngineSqlStandardTest} 口径。</p>
 */
class HttpEnginePortalTest {

    private static final String CSV =
            "id,name,age,activated\n"
            + "1,Alice,20,true\n"
            + "2,Bob,17,false\n"
            + "3,Cara,30,\n"
            + "4,,41,true\n"
            + "5,Dora,,false\n";

    private static final String CREATE_TABLE =
            "CREATE TABLE t (id INT PRIMARY KEY, name VARCHAR(64), age INT, activated BOOLEAN)";

    private static final String[] SEED = {
            "INSERT INTO t VALUES (1, 'Alice', 20, TRUE)",
            "INSERT INTO t VALUES (2, 'Bob', 17, FALSE)",
            "INSERT INTO t VALUES (3, 'Cara', 30, NULL)",
            "INSERT INTO t VALUES (4, NULL, 41, TRUE)",
            "INSERT INTO t VALUES (5, 'Dora', NULL, FALSE)",
    };

    // ---------- 装配 ----------

    private static JdbcEngine newJdbcEngine(String jdbcUrl) {
        JdbcEngine engine = new JdbcEngine() {
            @Override
            protected <T> List<T> executeNewQuery(String where, Object[] params, Class<T> clazz, int limit, int offset) {
                return List.of();
            }
        };
        Dialect dialect = Dialect.require("h2");
        EngineDataSource<DataSource> ds = new EngineDataSource<>() {
            @Override public String name() { return "default"; }
            @Override public DataSource getSource() { return directDataSource(jdbcUrl); }
            @Override public EngineDataSource<DataSource> setSource(Object s) {
                throw new UnsupportedOperationException("运行期不支持替换数据源对象");
            }
            @Override public Dialect getDialect() { return dialect; }
            @Override public EngineDataSource<DataSource> setDialect(Dialect d) { return this; }
            @Override public String url() { return jdbcUrl; }
            @Override public String username() { return "sa"; }
            @Override public String password() { return ""; }
        };
        engine.addDataSource("default", ds);
        return engine;
    }

    /** 测试用极简 DataSource：每次取连接都直连 H2（无池化，电池规模足够）。 */
    private static DataSource directDataSource(String jdbcUrl) {
        return new javax.sql.DataSource() {
            @Override public Connection getConnection() throws java.sql.SQLException {
                return DriverManager.getConnection(jdbcUrl, "sa", "");
            }
            @Override public Connection getConnection(String username, String password) throws java.sql.SQLException {
                return DriverManager.getConnection(jdbcUrl, username, password);
            }
            @Override public java.io.PrintWriter getLogWriter() { return null; }
            @Override public void setLogWriter(java.io.PrintWriter out) { }
            @Override public void setLoginTimeout(int seconds) { }
            @Override public int getLoginTimeout() { return 0; }
            @Override public java.util.logging.Logger getParentLogger() throws java.sql.SQLFeatureNotSupportedException {
                throw new java.sql.SQLFeatureNotSupportedException("测试数据源无父记录器");
            }
            @Override public <T> T unwrap(Class<T> iface) throws java.sql.SQLException {
                if (iface != null && iface.isInstance(this)) return iface.cast(this);
                throw new java.sql.SQLException("不支持解包为 " + iface);
            }
            @Override public boolean isWrapperFor(Class<?> iface) { return iface != null && iface.isInstance(this); }
        };
    }

    private static FileEngine newFileEngine(Path dir) throws Exception {
        Path csv = dir.resolve("battery.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);
        FileEngine engine = (FileEngine) ServiceProvider.of(Engine.class).getNewExtension("file");
        engine.segmentStore(false).autoSegmentThreshold(0).load("t", csv.toString());
        engine.setDefaultDataSourceName("t");
        return engine;
    }

    private record Fixture(JdbcEngine jdbc, HttpEngine http, FileEngine file, HttpTestGateway gateway,
                           String jdbcUrl) implements AutoCloseable {
        @Override
        public void close() throws Exception {
            try { jdbc.close(); } catch (Exception ignored) { }
            try { http.close(); } catch (Exception ignored) { }
            try { file.close(); } catch (Exception ignored) { }
            gateway.close();
        }
    }

    private Fixture newFixture(Path dir) throws Exception {
        String name = "httpbattery" + System.nanoTime();
        String jdbcUrl = "jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1";
        HttpTestGateway gateway = new HttpTestGateway(jdbcUrl);
        gateway.initSchema(CREATE_TABLE);
        for (String s : SEED) {
            gateway.initSchema(s);
        }
        JdbcEngine jdbc = newJdbcEngine(jdbcUrl);
        HttpEngine http = (HttpEngine) ServiceProvider.of(Engine.class).getNewExtension("http");
        assertNotNull(http, "http 引擎必须已注册（SPI http）");
        http.addDataSource("default", gateway.baseUrl() + "/testdb");
        FileEngine file = newFileEngine(dir);
        return new Fixture(jdbc, http, file, gateway, jdbcUrl);
    }

    // ---------- 同一套电池（三引擎共用断言） ----------

    private interface Battery {
        void run(Engine engine, String label) throws Exception;
    }

    private void allThree(Path dir, Battery battery) throws Exception {
        try (Fixture fx = newFixture(dir)) {
            battery.run(fx.jdbc(), "jdbc");
            battery.run(fx.http(), "http");
            battery.run(fx.file(), "file");
        }
    }

    private static void assertIds(String label, List<Map<String, Object>> rows, List<String> expected) {
        List<String> actual = rows.stream().map(r -> {
            Object v = firstValueIgnoreCase(r, "id");
            return v == null ? "null" : String.valueOf(v);
        }).toList();
        assertEquals(expected, actual, label + " 实际 " + rows);
    }

    private static Object firstValueIgnoreCase(Map<String, Object> row, String key) {
        if (row.containsKey(key)) {
            return row.get(key);
        }
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static Object onlyValue(Engine engine, String sql) {
        List<Map<String, Object>> rows = engine.querySql(sql);
        assertEquals(1, rows.size(), sql + " 必须返回单行，实际 " + rows);
        return rows.get(0).values().iterator().next();
    }

    private void battery(Engine engine, String label) {
        // SELECT 投影 / 别名
        List<Map<String, Object>> all = engine.querySql("select * from t order by id");
        assertEquals(5, all.size(), label + " select * 必须 5 行，实际 " + all);
        assertEquals("Alice", String.valueOf(firstValueIgnoreCase(all.get(0), "name")), label + " 首行 name");

        List<Map<String, Object>> projected = engine.querySql("select id, name from t where id = 3");
        assertEquals(1, projected.size(), label);
        assertEquals("Cara", String.valueOf(firstValueIgnoreCase(projected.get(0), "name")), label);

        List<Map<String, Object>> aliased = engine.querySql("select id as uid, name as n from t where id = 1");
        // H2/JDBC 路径标签默认大写（UID），File 路径小写（uid）：两种大小写都算别名生效
        assertTrue(firstValueIgnoreCase(aliased.get(0), "uid") != null, label + " 别名 uid 必须生效，实际 " + aliased);

        // WHERE 逻辑 / 比较 / NULL
        assertIds(label, engine.querySql("select id from t where age > 18 or name = 'Bob' and id = 2 order by id"),
                List.of("1", "2", "3", "4"));
        assertIds(label, engine.querySql("select id from t where not (age > 18)"), List.of("2"));
        assertIds(label, engine.querySql("select id from t where age = 20"), List.of("1"));
        assertIds(label, engine.querySql("select id from t where age != 20 order by id"), List.of("2", "3", "4"));
        assertIds(label, engine.querySql("select id from t where activated = true order by id"), List.of("1", "4"));
        assertIds(label, engine.querySql("select id from t where activated is null"), List.of("3"));
        assertIds(label, engine.querySql("select id from t where name is null"), List.of("4"));
        assertIds(label, engine.querySql("select id from t where age is not null order by id"),
                List.of("1", "2", "3", "4"));

        // BETWEEN / IN / LIKE + 参数绑定
        assertIds(label, engine.querySql("select id from t where age between 20 and 30 order by id"), List.of("1", "3"));
        assertIds(label, engine.querySql("select id from t where id in (1, 3, 5) order by id"), List.of("1", "3", "5"));
        assertIds(label, engine.querySql("select id from t where name like 'A%'"), List.of("1"));
        // LIKE 大小写口径三引擎不一致（H2 标准敏感、FileEngine 不敏感），不在同电池硬断言；
        // 见 likeCaseSensitivityPerEngine 单独用例（按引擎分别断言各自口径）。
        assertIds(label, engine.querySql("select id from t where age > ? order by id", 18), List.of("1", "3", "4"));

        // 聚合 / 计数 / 存在性
        Object cnt = onlyValue(engine, "select count(*) as c from t");
        assertTrue(cnt instanceof Number, label + " count 必须数值，实际 " + cnt);
        assertEquals(5L, ((Number) cnt).longValue(), label + " count(*) 应为 5");
        assertEquals(5L, engine.count("select count(*) from t"), label + " engine.count 应为 5");
        assertTrue(engine.exists("select id from t where id = 2"), label + " exists(2)");
        assertFalse(engine.exists("select id from t where id = 99"), label + " exists(99)");

        // DISTINCT
        List<Map<String, Object>> distinct = engine.querySql("select distinct activated from t");
        assertTrue(distinct.size() <= 3, label + " DISTINCT activated 至多 3 值，实际 " + distinct);

        // ORDER BY + LIMIT/OFFSET（原生语句通道）
        assertIds(label, engine.querySql("select id from t order by age desc limit 2"), List.of("4", "3"));
        assertIds(label, engine.querySql("select id from t order by id limit 2 offset 3"), List.of("4", "5"));

        // 分页原生查询
        List<Map<String, Object>> page = engine.queryPage("select id from t order by id", 2, 2);
        assertEquals(2, page.size(), label + " 第2页应 2 行，实际 " + page);
        assertIds(label, page, List.of("3", "4"));
    }

    private void writeBattery(Engine engine, String label) {
        // 插入 + 回读 + 更新 + 删除（只在可写载体上跑：jdbc/http；file 组由各自用例单独判定）
        int inserted = engine.executeSql("insert into t values (9, 'Eve', 25, true)");
        assertEquals(1, inserted, label + " insert 应影响 1 行");
        assertIds(label, engine.querySql("select id from t where id = 9"), List.of("9"));

        int updated = engine.executeSql("update t set age = 26 where id = 9");
        assertEquals(1, updated, label + " update 应影响 1 行");
        Object age = onlyValue(engine, "select age from t where id = 9");
        assertEquals(26, ((Number) age).intValue(), label + " 更新后 age 应为 26，实际 " + age);

        int deleted = engine.executeSql("delete from t where id = 9");
        assertEquals(1, deleted, label + " delete 应影响 1 行");
        assertTrue(engine.querySql("select id from t where id = 9").isEmpty(), label + " 删除后不应查到 id=9");
    }

    // ---------- 测试用例 ----------

    @Test
    void threeEnginesSameBattery(@TempDir Path dir) throws Exception {
        allThree(dir, this::battery);
    }

    @Test
    void likeCaseSensitivityPerEngine(@TempDir Path dir) throws Exception {
        try (Fixture fx = newFixture(dir)) {
            // H2（Jdbc 直连）与 HTTP（服务端同为 H2）：LIKE 标准敏感，'%A%' 只命中 Alice
            assertIds("jdbc", fx.jdbc().querySql("select id from t where name like '%A%' order by id"), List.of("1"));
            assertIds("http", fx.http().querySql("select id from t where name like '%A%' order by id"), List.of("1"));
            // FileEngine：LIKE 大小写不敏感，'%A%' 命中 Alice/Cara/Dora（含小写 a）
            assertIds("file", fx.file().querySql("select id from t where name like '%A%' order by id"), List.of("1", "3", "5"));
        }
    }

    @Test
    void jdbcAndHttpWriteRoundTrip(@TempDir Path dir) throws Exception {
        try (Fixture fx = newFixture(dir)) {
            writeBattery(fx.jdbc(), "jdbc");
            writeBattery(fx.http(), "http");
        }
    }

    @Test
    void httpLambdaQueryAndCount(@TempDir Path dir) throws Exception {
        try (Fixture fx = newFixture(dir)) {
            List<User> users = fx.http().query(User.class).eq(User::getName, "Alice").list();
            assertEquals(1, users.size(), "Lambda eq(name) 应命中 1 行，实际 " + users);
            assertEquals("Alice", users.get(0).name);
            assertEquals(5L, fx.http().count(fx.http().query(User.class)), "Lambda count 应为 5");

            List<User> page = fx.http().query(User.class).orderByAsc(User::getId).page(2, 2).getRecords();
            assertEquals(List.of(3L, 4L), page.stream().map(u -> u.id).toList(), "Lambda 第2页应为 id 3,4，实际 " + page);
        }
    }

    @Test
    void httpInsertAndBatch(@TempDir Path dir) throws Exception {
        try (Fixture fx = newFixture(dir)) {
            User u = new User();
            u.id = 10L;
            u.name = "Frank";
            u.age = 33;
            u.activated = true;
            assertEquals(1, fx.http().insert(User.class, u), "insert 应影响 1 行");
            assertIds("http", fx.http().querySql("select id from t where id = 10"), List.of("10"));

            int[] affected = fx.http().batchSql("insert into t values (?, ?, ?, ?)",
                    List.of(new Object[]{11L, "Gina", 28, true}, new Object[]{12L, "Hank", 29, false}));
            assertEquals(2, affected.length, "batch 应返回 2 组结果");
            assertEquals(2L, fx.http().count("select count(*) from t where id in (11, 12)"), "批量后应查到 2 行");
        }
    }

    @Test
    void httpErrorSurfacesNotSilentEmpty(@TempDir Path dir) throws Exception {
        try (Fixture fx = newFixture(dir)) {
            RuntimeException ex = assertThrows(RuntimeException.class,
                    () -> fx.http().querySql("select * from no_such_table_xyz"), "坏表查询必须抛错，不得静默空结果");
            assertTrue(String.valueOf(ex.getMessage()).contains("no_such_table")
                            || String.valueOf(ex.getMessage()).contains("NO_SUCH")
                            || ex.getCause() != null,
                    "错误信息应带对端原因，实际 " + ex.getMessage());
        }
    }

    @Test
    void driverBothUrlForms(@TempDir Path dir) throws Exception {
        try (Fixture fx = newFixture(dir)) {
            String plain = fx.gateway().baseUrl() + "/testdb";
            String jdbcForm = "jdbc:" + plain;

            HttpDriver driver = new HttpDriver();
            assertTrue(driver.acceptsURL(plain), "纯 http 地址应认领");
            assertTrue(driver.acceptsURL(jdbcForm), "jdbc:http 地址应认领");
            assertFalse(driver.acceptsURL("jdbc:h2:mem:x"), "非 http 地址不应认领");

            for (String url : List.of(plain, jdbcForm)) {
                try (Connection conn = driver.connect(url, new Properties())) {
                    assertNotNull(conn, url + " 应能建连");
                    try (PreparedStatement ps = conn.prepareStatement("select name from t where id = ?")) {
                        ps.setObject(1, 1);
                        try (ResultSet rs = ps.executeQuery()) {
                            assertTrue(rs.next(), "应有 1 行");
                            assertEquals("Alice", rs.getString(1));
                            assertEquals("Alice", rs.getString("NAME"));
                            assertEquals("Alice", rs.getString("name"));
                        }
                    }
                }
            }
        }
    }

    @Test
    void driverManagerAndDataSource(@TempDir Path dir) throws Exception {
        try (Fixture fx = newFixture(dir)) {
            String url = "jdbc:" + fx.gateway().baseUrl() + "/testdb";
            try (Connection conn = DriverManager.getConnection(url, new Properties())) {
                assertNotNull(conn, "DriverManager 应能经 HttpDriver 建连");
                assertTrue(conn.isValid(5), "连接应有效");
                try (java.sql.Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("select count(*) from t")) {
                    assertTrue(rs.next());
                    assertEquals(5, rs.getInt(1));
                }
            }

            HttpDataSource ds = new HttpDataSource(url, null, null);
            try (Connection conn = ds.getConnection()) {
                try (PreparedStatement ps = conn.prepareStatement("update t set age = ? where id = ?")) {
                    ps.setInt(1, 99);
                    ps.setLong(2, 2L);
                    assertEquals(1, ps.executeUpdate(), "预编译更新应影响 1 行");
                }
            }
            // 还原：Bob 年龄回 17，避免污染同夹具其余断言（本用例独立夹具，此处仅自证回读）
            assertEquals(99, ((Number) onlyValue(fx.http(), "select age from t where id = 2")).intValue());
        }
    }

    @Test
    void urlParserForms() {
        HttpDataParamterParser.ParsedDataSource a =
                HttpDataParamterParser.parseDataSource("http://127.0.0.1:8080/mydb?user=u1&password=p1&timeoutMs=5000", null, null);
        assertEquals("http://127.0.0.1:8080", a.baseUrl());
        assertEquals("mydb", a.database());
        assertEquals("u1", a.username());
        assertEquals("p1", a.password());
        assertEquals(5000, a.timeoutMs());

        HttpDataParamterParser.ParsedDataSource b =
                HttpDataParamterParser.parseDataSource("jdbc:https://example.com:8443/db2", "alice", "secret");
        assertEquals("https://example.com:8443", b.baseUrl());
        assertEquals("db2", b.database());
        assertEquals("alice", b.username());

        assertThrows(IllegalArgumentException.class,
                () -> HttpDataParamterParser.parseDataSource("jdbc:mysql://host/db", null, null),
                "非 http 地址应明确拒绝");
    }

    @Test
    void spiDiscovery() {
        assertTrue(ServiceProvider.of(Engine.class).getExtensions().contains("HTTP"),
                "SPI 应登记 http 别名（大写），实际 " + ServiceProvider.of(Engine.class).getExtensions());
        Engine e = ServiceProvider.of(Engine.class).getNewExtension("http");
        assertNotNull(e, "SPI http 应可实例化");
        assertTrue(e instanceof HttpEngine, "实例应为 HttpEngine，实际 " + e.getClass());
        e.close();
    }

    @Test
    void closeIdempotent(@TempDir Path dir) throws Exception {
        try (Fixture fx = newFixture(dir)) {
            fx.http().close();
            fx.http().close();
            assertTrue(fx.http().isClosed(), "关闭后应标记 closed");
            assertThrows(RuntimeException.class,
                    () -> fx.http().querySql("select * from t"), "关闭后查询应明确报错（基类抛 UnsupportedOperationException）");
        }
    }

    /** Lambda 电池用实体（列名与表 t 对齐；类名 User 是保留字，必须显式声明表名）。 */
    @com.chua.datasource.support.annotation.TableName("t")
    public static class User {
        public Long id;
        public String name;
        public Integer age;
        public Boolean activated;

        public Long getId() { return id; }
        public String getName() { return name; }
        public Integer getAge() { return age; }
        public Boolean getActivated() { return activated; }

        @Override
        public String toString() {
            return "User{id=" + id + ", name=" + name + ", age=" + age + ", activated=" + activated + "}";
        }
    }

    // AbstractEngine 要求：JdbcEngine 为抽象类，测试内匿名子类已在 newJdbcEngine 提供实现。
    static {
        // 确保 JdbcEngine 匿名子类的 executeNewQuery 签名与基类一致（编译期校验由 javac 完成）
        assertTrue(AbstractEngine.class != null);
    }
}
