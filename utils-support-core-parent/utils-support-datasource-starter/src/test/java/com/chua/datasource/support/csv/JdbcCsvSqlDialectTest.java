package com.chua.datasource.support.csv;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CSV 直灌各方言的**语句形状**门户测试：真实调用 {@link JdbcCsvLoader#load} / {@link JdbcCsvLoader#truncate}，
 * 只把数据库这一外部依赖替换成记录型 JDBC 驱动（语句被记录，不真正落库）。
 *
 * <p>为什么不连真库：MySQL / DuckDB 目标本轮不可用（不允许私自起容器），但「拼错表名引用、
 * 漏掉 {@code IGNORE 1 LINES}、把 {@code HEADER true} 写丢、URL 没补 {@code allowLoadLocalInfile}」
 * 这类回归必须在 CI 就能拦住。真实落库仍属 §6 未完成项。</p>
 *
 * <p>PostgreSQL 走 pgjdbc 的 {@code CopyManager}（反射），无法用普通 JDBC 替身覆盖，
 * 由 {@code PostgresqlCsvLoader} 的驱动缺失分支与后续真库回归负责。</p>
 *
 * @author CH
 * @since 4.0.0.44
 */
class JdbcCsvSqlDialectTest {

    private static final String URL_PREFIX = "jdbc:recording:";

    /**
     * 记录到的语句（按调用顺序）
     */
    private static final List<String> SQL = new ArrayList<>();

    /**
     * 记录到的最近一次连接属性
     */
    private static Properties lastProps = new Properties();

    private static Driver driver;

    private final ServiceProvider<JdbcCsvLoader> provider = ServiceProvider.of(JdbcCsvLoader.class);

    @BeforeAll
    static void installDriver() throws Exception {
        driver = new RecordingDriver();
        DriverManager.registerDriver(driver);
    }

    @AfterAll
    static void removeDriver() throws Exception {
        if (driver != null) {
            DriverManager.deregisterDriver(driver);
        }
    }

    @Test
    void mysqlShouldBuildLoadDataLocalInfileStatement() throws Exception {
        reset();
        Path csv = csvFile();
        JdbcCsvLoader mysql = provider.getExtension("mysql");
        assertNotNull(mysql);
        long written = mysql.load(target("jdbc:recording:mysql"), "db.tbl", List.of("id", "name"), csv, "UTF-8");
        assertEquals(1L, written, "驱动回报的更新行数应透传");
        assertEquals(1, SQL.size());
        String sql = SQL.get(0);
        assertTrue(sql.startsWith("LOAD DATA LOCAL INFILE '"), "必须是 LOCAL INFILE: " + sql);
        assertTrue(sql.contains("INTO TABLE `db`.`tbl`"), "库.表要逐段加反引号: " + sql);
        assertTrue(sql.contains("IGNORE 1 LINES (`id`, `name`)"), "必须跳过表头并带列清单: " + sql);
        assertTrue(sql.contains("ENCLOSED BY '\"'"), "双引号包裹规则不能丢: " + sql);
        assertEquals("true", lastProps.getProperty("allowLoadLocalInfile"), "连接属性必须允许 LOCAL 读取");
        assertEquals("UTF-8", lastProps.getProperty("characterEncoding"));
    }

    @Test
    void h2ShouldBuildCsvreadInsertSelect() throws Exception {
        reset();
        Path csv = csvFile();
        JdbcCsvLoader h2 = provider.getExtension("h2");
        assertNotNull(h2);
        h2.load(target("jdbc:recording:h2"), "probe", List.of("id", "name"), csv, "UTF-8");
        assertEquals(1, SQL.size());
        String sql = SQL.get(0);
        assertTrue(sql.startsWith("INSERT INTO probe (id, name) SELECT * FROM CSVREAD("),
                "H2 必须是 CSVREAD 表函数 + INSERT SELECT: " + sql);
        assertTrue(sql.contains("NULL, 'charset=UTF-8'"),
                "列清单必须传 NULL（由表头给列名，否则表头会当成数据行）: " + sql);
        assertTrue(sql.contains(csv.toString().replace("'", "''")), "文件路径要原样进字面量: " + sql);
    }

    @Test
    void duckdbShouldBuildCopyFromFile() throws Exception {
        reset();
        Path csv = csvFile();
        JdbcCsvLoader duckdb = provider.getExtension("duckdb");
        assertNotNull(duckdb);
        duckdb.load(target("jdbc:recording:duckdb"), "tbl", List.of("id", "name"), csv, "UTF-8");
        assertEquals(1, SQL.size());
        String sql = SQL.get(0);
        assertTrue(sql.startsWith("COPY tbl (id, name) FROM '"), "DuckDB 必须是 COPY ... FROM 文件: " + sql);
        assertTrue(sql.contains("(FORMAT CSV, HEADER true)"), "必须声明 CSV 格式与表头: " + sql);
        assertTrue(sql.contains(csv.toAbsolutePath().toString().replace('\\', '/')),
                "路径必须用正斜杠: " + sql);
    }

    @Test
    void truncateShouldFollowDialect() throws Exception {
        reset();
        provider.getExtension("mysql").truncate(target("jdbc:recording:mysql"), "db.tbl");
        assertEquals(List.of("TRUNCATE TABLE db.tbl"), SQL, "默认清表用 TRUNCATE TABLE");
        reset();
        provider.getExtension("duckdb").truncate(target("jdbc:recording:duckdb"), "tbl");
        assertEquals(List.of("DELETE FROM tbl"), SQL, "DuckDB 不支持 TRUNCATE，必须退化成 DELETE");
    }

    private void reset() {
        SQL.clear();
        lastProps = new Properties();
    }

    private JdbcCsvTarget target(String url) {
        return new JdbcCsvTarget(url, "u", "p", null);
    }

    private Path csvFile() throws Exception {
        Path file = Files.createTempFile("csv-dialect-probe", ".csv");
        Files.writeString(file, "id,name\n1,a\n", StandardCharsets.UTF_8);
        file.toFile().deleteOnExit();
        return file;
    }

    /**
     * 记录型驱动：只接受 {@code jdbc:recording:} 前缀，返回记录语句的代理连接。
     */
    private static final class RecordingDriver implements Driver {

        @Override
        public Connection connect(String url, Properties info) throws SQLException {
            if (!acceptsURL(url)) {
                return null;
            }
            lastProps = new Properties();
            if (info != null) {
                lastProps.putAll(info);
            }
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "createStatement":
                            case "prepareStatement":
                                return statement();
                            case "isClosed":
                                return false;
                            case "toString":
                                return "RecordingConnection";
                            default:
                                return defaultValue(method.getReturnType());
                        }
                    });
        }

        @Override
        public boolean acceptsURL(String url) {
            return url != null && url.startsWith(URL_PREFIX);
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }

        @Override
        public int getMajorVersion() {
            return 1;
        }

        @Override
        public int getMinorVersion() {
            return 0;
        }

        @Override
        public boolean jdbcCompliant() {
            return false;
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            return Logger.getGlobal();
        }
    }

    /**
     * 记录 {@code execute}/{@code executeUpdate} 的语句代理。
     *
     * @return 语句代理
     */
    private static Statement statement() {
        return (Statement) Proxy.newProxyInstance(Statement.class.getClassLoader(),
                new Class<?>[]{Statement.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "execute":
                        case "executeUpdate":
                            SQL.add(String.valueOf(args[0]));
                            return method.getName().equals("execute") ? Boolean.TRUE : 1;
                        case "getUpdateCount":
                            return 1;
                        case "isClosed":
                            return false;
                        case "toString":
                            return "RecordingStatement";
                        default:
                            return defaultValue(method.getReturnType());
                    }
                });
    }

    /**
     * 代理方法的默认返回值（基本类型给零值，其余 null）。
     *
     * @param type 返回类型
     * @return 默认值
     */
    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0D;
        }
        if (type == float.class) {
            return 0F;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == char.class) {
            return '\0';
        }
        return 0;
    }
}
