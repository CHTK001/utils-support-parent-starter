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
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sql.DataSource;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
    void httpUrlFormsApplyCredentialsAndRejectNonHttpSchemes() throws Exception {
        try (StubGateway gateway = new StubGateway()) {
            gateway.respond(200, "{\"columns\":[\"n\"],\"rows\":[{\"n\":1}],\"total\":1}");
            HttpEngine engine = gateway.newEngine("default", "/mydb?user=u1&password=p1&timeout=1500");
            try {
                List<Map<String, Object>> rows = engine.querySql("select 1 as n");
                assertEquals(1, rows.size());
                assertEquals(1, ((Number) firstValueIgnoreCase(rows.get(0), "n")).intValue());
                assertEquals("/query", gateway.lastPath(), "HTTP 引擎请求落到 /query 端点");
                assertEquals("u1", gateway.lastHeader("x-oauth-token"), "URL user 参数作为 x-oauth-token 透传");
                assertEquals("Bearer p1", gateway.lastHeader("Authorization"), "URL password 参数作为 Bearer 透传");

                engine.addDataSource("explicit",
                        gateway.baseUrl() + "/mydb?user=fromQuery&password=qpw&timeout=abc", "alice", "secret");
                engine.setDefaultDataSourceName("explicit");
                assertEquals(1, engine.querySql("select 1 as n").size(),
                        "非法 timeout 参数不得阻断数据源装配");
                assertEquals("alice", gateway.lastHeader("x-oauth-token"), "显式用户名优先于 URL 查询参数");
                assertEquals("Bearer secret", gateway.lastHeader("Authorization"), "显式密码优先于 URL 查询参数");

                try (Connection conn = new HttpDriver().connect(
                        "jdbc:http://127.0.0.1:" + gateway.port() + "/mydb?timeoutMs=5000", new Properties())) {
                    assertEquals("mydb", conn.getCatalog(), "路径第一段解析为库名");
                }

                assertThrows(IllegalArgumentException.class,
                        () -> engine.addDataSource("mysql", "jdbc:mysql://127.0.0.1:3306/monitordb"),
                        "非 http 地址必须拒绝");
                assertThrows(IllegalArgumentException.class,
                        () -> engine.addDataSource("nohost", "http://"), "缺 host 必须拒绝");
                assertThrows(IllegalArgumentException.class,
                        () -> engine.addDataSource("nohost2", "https:///db"), "缺 host 必须拒绝");
            } finally {
                engine.close();
            }
        }
    }

    @Test
    void responseEnvelopeVariantsParseThroughPortal() throws Exception {
        try (StubGateway gateway = new StubGateway()) {
            HttpEngine engine = gateway.newEngine("default", "/db");
            try {
                gateway.respond(200, "{\"code\":\"00000\",\"data\":{\"columns\":[\"a\"],"
                        + "\"rows\":[{\"a\":9}],\"total\":1}}");
                List<Map<String, Object>> rows = engine.querySql("select 9 as a");
                assertEquals(1, rows.size());
                assertEquals(9, ((Number) rows.get(0).get("a")).intValue(), "ReturnResult 双层信封应取 data 业务信封");

                gateway.respond(200, "{\"columns\":[\"id\",\"name\"],\"rows\":[[1,\"A\"],[2,\"B\"]]}");
                rows = engine.querySql("select id, name from t");
                assertEquals(2, rows.size(), "数组行按 columns 顺序映射");
                assertEquals(1, ((Number) rows.get(0).get("id")).intValue());
                assertEquals("A", rows.get(0).get("name"));

                gateway.respond(200, "{\"rows\":[{\"x\":1}]}");
                rows = engine.querySql("select x from t");
                assertEquals(1, rows.size(), "缺列定义时按对象键补齐，不静默丢行");
                assertEquals(1, ((Number) rows.get(0).get("x")).intValue());

                gateway.respond(200, "{\"columns\":[\"id\",\"name\"],\"rows\":[{\"id\":3,\"name\":null}]}");
                rows = engine.querySql("select id, name from t");
                assertTrue(rows.get(0).containsKey("name"), "null 列保留键");
                assertNull(rows.get(0).get("name"));

                gateway.respond(200, "{\"columns\":[\"v\"],\"rows\":[{\"v\":null}],\"total\":1}");
                rows = engine.querySql("select ? as v", (Object) null);
                assertTrue(rows.get(0).containsKey("v"), "null 绑定参数必须按位置保留");
                assertNull(rows.get(0).get("v"));

                gateway.respond(200, "{\"affectedRows\":3}");
                assertEquals(3, engine.executeSql("update t set a = 1"));
                gateway.respond(200, "{}");
                assertEquals(0, engine.executeSql("update t set a = 1"), "缺失受影响行数按 0，不抛错");
                gateway.respond(200, "{\"batchResults\":[1,0,2]}");
                List<Object[]> batch = new java.util.ArrayList<>();
                batch.add(new Object[]{1});
                batch.add(new Object[]{2});
                batch.add(new Object[]{3});
                assertArrayEquals(new int[]{1, 0, 2}, engine.batchSql("insert into t values (?)", batch));
                gateway.respond(200, "{\"affectedRows\":4}");
                List<Object[]> single = new java.util.ArrayList<>();
                single.add(new Object[]{1});
                assertArrayEquals(new int[]{4}, engine.batchSql("insert into t values (?)", single),
                        "单条 affectedRows 回落为一组");
            } finally {
                engine.close();
            }
        }
    }

    @Test
    void responseErrorsSurfaceWithStatusAndCodeThroughPortal() throws Exception {
        try (StubGateway gateway = new StubGateway()) {
            HttpEngine engine = gateway.newEngine("default", "/db");
            try {
                gateway.respond(200, "{\"error\":{\"code\":\"E1\",\"message\":\"boom\"}}");
                HttpDataParser.HttpDataException ex = assertThrows(HttpDataParser.HttpDataException.class,
                        () -> engine.querySql("select 1"));
                assertEquals(200, ex.status());
                assertEquals("E1", ex.code());
                assertTrue(ex.getMessage().contains("boom"));

                gateway.respond(200, "{\"code\":\"500\",\"success\":false,\"msg\":\"denied\"}");
                ex = assertThrows(HttpDataParser.HttpDataException.class, () -> engine.querySql("select 1"));
                assertEquals("500", ex.code());
                assertTrue(ex.getMessage().contains("denied"));

                gateway.respond(500, "{\"error\":{\"code\":\"SQL_ERROR\",\"message\":\"syntax error\"}}");
                ex = assertThrows(HttpDataParser.HttpDataException.class, () -> engine.querySql("select 1"));
                assertEquals(500, ex.status());
                assertEquals("SQL_ERROR", ex.code());
                assertTrue(ex.getMessage().contains("syntax error"));

                gateway.respond(502, "");
                ex = assertThrows(HttpDataParser.HttpDataException.class, () -> engine.querySql("select 1"));
                assertEquals(502, ex.status());
                assertTrue(ex.getMessage().contains("502"));

                gateway.respond(200, "<html>not json</html>");
                ex = assertThrows(HttpDataParser.HttpDataException.class, () -> engine.querySql("select 1"));
                assertEquals("INVALID_JSON", ex.code(), "HTML 错误页不得静默解析成空结果");

                gateway.respond(200, "   ");
                ex = assertThrows(HttpDataParser.HttpDataException.class, () -> engine.querySql("select 1"));
                assertEquals("EMPTY_RESPONSE", ex.code());
            } finally {
                engine.close();
            }
        }
    }

    @Test
    void typedColumnsAndEntityMappingWorkThroughPortal() throws Exception {
        HttpTestGateway gateway = new HttpTestGateway("jdbc:h2:mem:conv" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        HttpEngine engine = (HttpEngine) ServiceProvider.of(Engine.class).getNewExtension("http");
        try {
            gateway.initSchema("CREATE TABLE conv (id INT PRIMARY KEY, name VARCHAR(32), "
                    + "amount DECIMAL(10,2), active TINYINT, born DATE, created TIMESTAMP, "
                    + "payload VARBINARY(16), level VARCHAR(8))");
            gateway.initSchema("INSERT INTO conv VALUES (1, 'Alice', 3.50, 1, DATE '2024-01-02', "
                    + "TIMESTAMP '2024-01-02 03:04:05', X'010203', 'HIGH')");
            gateway.initSchema("INSERT INTO conv (id, name) VALUES (2, 'Bob')");
            engine.addDataSource("default", gateway.baseUrl() + "/conv");

            List<ConvRow> rows = engine.querySql("select * from conv order by id", ConvRow.class);
            assertEquals(2, rows.size());
            ConvRow first = rows.get(0);
            assertEquals(1, first.getId());
            assertEquals("Alice", first.getName());
            assertEquals(0, first.getAmount().compareTo(new BigDecimal("3.50")));
            assertEquals(Boolean.TRUE, first.getActive(), "数字 1 转布尔 true（MySQL tinyint 口径）");
            assertEquals(LocalDate.parse("2024-01-02"), first.getBorn());
            assertEquals(LocalDateTime.parse("2024-01-02T03:04:05"), first.getCreated());
            assertArrayEquals(new byte[]{1, 2, 3}, first.getPayload(), "$bytes 标记必须还原为字节数组");
            assertEquals(Level.HIGH, first.getLevel());

            ConvRow second = rows.get(1);
            assertEquals("Bob", second.getName());
            assertNull(second.getAmount(), "null 列跳过赋值，保持默认 null");
            assertNull(second.getPayload());

            byte[] written = {9, 8, 7};
            assertEquals(1, engine.executeSql("insert into conv (id, payload) values (?, ?)", 3, written));
            List<ConvRow> readBack = engine.querySql(
                    "select id, payload from conv where id = ?", ConvRow.class, 3);
            assertEquals(1, readBack.size());
            assertArrayEquals(written, readBack.get(0).getPayload(), "写入参数线缆编码后回读必须逐字节一致");
        } finally {
            engine.close();
            gateway.close();
        }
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

    /** 测试用 HTTP 桩：只替换外部网关端点，返回可控响应信封。 */
    private static final class StubGateway implements AutoCloseable {
        private final HttpServer server;
        private final AtomicInteger status = new AtomicInteger(200);
        private final AtomicReference<String> body = new AtomicReference<>("{}");
        private final AtomicReference<String> lastPath = new AtomicReference<>();
        private final AtomicReference<Map<String, String>> lastHeaders = new AtomicReference<>(Map.of());

        StubGateway() throws Exception {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            for (String path : List.of("/query", "/execute", "/batch")) {
                server.createContext(path, this::handle);
            }
            server.start();
        }

        private void handle(com.sun.net.httpserver.HttpExchange exchange) throws java.io.IOException {
            lastPath.set(exchange.getRequestURI().getPath());
            Map<String, String> headers = new java.util.LinkedHashMap<>();
            exchange.getRequestHeaders().forEach((key, values) ->
                    headers.put(key.toLowerCase(java.util.Locale.ROOT), values.isEmpty() ? null : values.getFirst()));
            lastHeaders.set(headers);
            exchange.getRequestBody().readAllBytes();
            byte[] bytes = body.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
            exchange.sendResponseHeaders(status.get(), bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            }
        }

        void respond(int code, String json) {
            status.set(code);
            body.set(json);
        }

        String baseUrl() {
            return "http://127.0.0.1:" + port();
        }

        int port() {
            return server.getAddress().getPort();
        }

        String lastPath() {
            return lastPath.get();
        }

        String lastHeader(String name) {
            return lastHeaders.get().get(name.toLowerCase(java.util.Locale.ROOT));
        }

        HttpEngine newEngine(String name, String pathAndQuery) {
            HttpEngine engine = (HttpEngine) ServiceProvider.of(Engine.class).getNewExtension("http");
            engine.addDataSource(name, baseUrl() + pathAndQuery);
            return engine;
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    /** 类型转换实体：字段类型覆盖数字/布尔/时间/字节/枚举。 */
    public enum Level {
        HIGH, LOW
    }

    public static class ConvRow {
        private Integer id;
        private String name;
        private BigDecimal amount;
        private Boolean active;
        private LocalDate born;
        private LocalDateTime created;
        private byte[] payload;
        private Level level;

        public Integer getId() {
            return id;
        }

        public String getName() {
            return name;
        }

        public BigDecimal getAmount() {
            return amount;
        }

        public Boolean getActive() {
            return active;
        }

        public LocalDate getBorn() {
            return born;
        }

        public LocalDateTime getCreated() {
            return created;
        }

        public byte[] getPayload() {
            return payload;
        }

        public Level getLevel() {
            return level;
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
