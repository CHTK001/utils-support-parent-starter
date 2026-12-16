package com.chua.datasource.support.csv;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CSV 落地 + 分批导入的门户测试：真实 H2 内存库、真实分段文件，不 mock。
 *
 * <p>覆盖：分段滚动的行数与段数、跨段顺序、失败可重试的遗留分段（{@code importPending}）、
 * 特殊字符与 NULL/空串往返、按 URL 解析实现。H2 用作唯一目标库是因为本模块测试态就带 H2，
 * 不需要外部服务；同一套 {@link JdbcCsvSpooler} 逻辑对其它方言一致。</p>
 *
 * @author CH
 * @since 4.0.0.44
 */
class JdbcCsvSpoolerTest {

    private static final String URL = "jdbc:h2:mem:csv_spool_probe;DB_CLOSE_DELAY=-1";

    private final JdbcCsvTarget target = new JdbcCsvTarget(URL, "sa", "", null);

    private final JdbcCsvLoader loader = ServiceProvider.of(JdbcCsvLoader.class).getExtension("h2");

    private Path spoolDir;

    @BeforeEach
    void setUp() throws Exception {
        assertNotNull(loader, "H2 CSV 导入实现应已注册");
        try (Connection connection = java.sql.DriverManager.getConnection(URL, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS spool_probe");
            statement.execute("CREATE TABLE spool_probe (id INT, name VARCHAR(200), note VARCHAR(200))");
            statement.execute("DROP TABLE IF EXISTS spool_retry");
            statement.execute("CREATE TABLE spool_retry (id INT, name VARCHAR(200))");
        }
        spoolDir = Files.createTempDirectory("csv-spool-probe");
    }

    @AfterEach
    void tearDown() throws Exception {
        if (spoolDir == null || !Files.exists(spoolDir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(spoolDir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception ignored) {
                    // 临时目录清理失败不影响断言
                }
            });
        }
    }

    @Test
    void spoolShouldImportPerPartAndPreserveOrder() throws Exception {
        int totalRows = 2500;
        int rowsPerPart = 1000;
        long rolloverRows = 0L;
        try (JdbcCsvSpooler spooler = new JdbcCsvSpooler(loader, target, "spool_probe",
                java.util.List.of("id", "name", "note"), spoolDir, rowsPerPart, "UTF-8")) {
            for (int i = 1; i <= totalRows; i++) {
                rolloverRows += spooler.append(rowOf(i));
            }
            assertEquals(2000L, rolloverRows, "前两段应在写满时立即导入，不等全量结束");
            long total = spooler.finish();
            assertEquals(totalRows, total, "finish() 返回累计导入行数（含已滚动的分段）");
            assertEquals(3, spooler.partsImported(), "2500 行按 1000 行一段应落 3 段");
            assertEquals(totalRows, spooler.importedRows());
        }
        assertEquals(0L, countFiles(spoolDir), "成功导入的分段文件应已清理");

        try (Connection connection = java.sql.DriverManager.getConnection(URL, "sa", "");
             Statement statement = connection.createStatement()) {
            try (ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM spool_probe")) {
                rs.next();
                assertEquals(totalRows, rs.getInt(1), "目标表行数应等于分段导入合计");
            }
            try (ResultSet rs = statement.executeQuery(
                    "SELECT MIN(id), MAX(id), SUM(CASE WHEN name = 'name-1' THEN 1 ELSE 0 END) FROM spool_probe")) {
                rs.next();
                assertEquals(1, rs.getInt(1));
                assertEquals(totalRows, rs.getInt(2));
                assertEquals(1, rs.getInt(3));
            }
            try (ResultSet rs = statement.executeQuery("SELECT note FROM spool_probe WHERE id = 1")) {
                rs.next();
                assertEquals("", rs.getString(1), "显式空串应往返为空串（引号包裹形态）");
            }
            try (ResultSet rs = statement.executeQuery("SELECT note FROM spool_probe WHERE id = 3")) {
                rs.next();
                assertNull(rs.getString(1), "NULL 应往返为 NULL（不加引号的空字段）");
            }
            try (ResultSet rs = statement.executeQuery("SELECT note FROM spool_probe WHERE id = 2")) {
                rs.next();
                assertEquals("a,\"b\"\nc", rs.getString(1), "含逗号/引号/换行的值应原样往返");
            }
        }
    }

    @Test
    void closeShouldKeepPartAndImportPendingShouldRetryIt() throws Exception {
        try (JdbcCsvSpooler spooler = new JdbcCsvSpooler(loader, target, "spool_retry",
                java.util.List.of("id", "name"), spoolDir, 1000, "UTF-8")) {
            for (int i = 1; i <= 5; i++) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", i);
                row.put("name", "retry-" + i);
                spooler.append(row);
            }
            spooler.close();
        }
        assertEquals(1L, countFiles(spoolDir), "close() 只落盘不导入，应留下 1 个分段");
        try (Connection connection = java.sql.DriverManager.getConnection(URL, "sa", "");
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM spool_retry")) {
            rs.next();
            assertEquals(0, rs.getInt(1), "close() 不应触发导入");
        }
        try (JdbcCsvSpooler retry = new JdbcCsvSpooler(loader, target, "spool_retry",
                java.util.List.of("id", "name"), spoolDir, 1000, "UTF-8")) {
            assertEquals(5L, retry.importPending(), "遗留分段应被补导 5 行");
            assertEquals(1, retry.partsImported());
            assertEquals(5L, retry.importedRows());
        }
        assertEquals(0L, countFiles(spoolDir), "补导成功后分段文件应清理");
        try (Connection connection = java.sql.DriverManager.getConnection(URL, "sa", "");
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM spool_retry")) {
            rs.next();
            assertEquals(5, rs.getInt(1));
        }
    }

    @Test
    void closeThenImportPendingOnSameInstanceShouldStillRetry() throws Exception {
        try (JdbcCsvSpooler spooler = new JdbcCsvSpooler(loader, target, "spool_retry",
                java.util.List.of("id", "name"), spoolDir, 1000, "UTF-8")) {
            for (int i = 1; i <= 3; i++) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", i);
                row.put("name", "same-" + i);
                spooler.append(row);
            }
            spooler.close();
            assertEquals(1L, countFiles(spoolDir), "close() 应留下 1 个待导分段");
            assertEquals(3L, spooler.importPending(),
                    "close() 之后同实例补导必须包含刚关闭的分段，不能被 currentPart 排除掉");
            assertEquals(0L, countFiles(spoolDir));
        }
        try (Connection connection = java.sql.DriverManager.getConnection(URL, "sa", "");
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM spool_retry")) {
            rs.next();
            assertEquals(3, rs.getInt(1));
        }
    }

    @Test
    void loadersShouldResolveByUrlWithoutCallerBranching() {
        assertEquals("h2", JdbcCsvLoaders.find("jdbc:h2:mem:any").name());
        assertEquals("mysql", JdbcCsvLoaders.find("jdbc:mysql://127.0.0.1:3306/db").name());
        assertEquals("mariadb", JdbcCsvLoaders.find("jdbc:mariadb://127.0.0.1:3306/db").name());
        assertEquals("postgresql", JdbcCsvLoaders.find("jdbc:postgresql://127.0.0.1:5432/db").name());
        assertEquals("duckdb", JdbcCsvLoaders.find("jdbc:duckdb:/tmp/x.duckdb").name());
        assertNull(JdbcCsvLoaders.find("jdbc:oracle:thin:@host:1521/orcl"), "未注册方言应返回 null");
        assertTrue(JdbcCsvLoaders.supports("jdbc:mysql://h:3306/d"));
    }

    private Map<String, Object> rowOf(int i) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", i);
        row.put("name", "name-" + i);
        if (i % 3 == 0) {
            row.put("note", null);
        } else if (i % 3 == 1) {
            row.put("note", "");
        } else {
            row.put("note", "a,\"b\"\nc");
        }
        return row;
    }

    private long countFiles(Path dir) throws Exception {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(Files::isRegularFile).count();
        }
    }
}
