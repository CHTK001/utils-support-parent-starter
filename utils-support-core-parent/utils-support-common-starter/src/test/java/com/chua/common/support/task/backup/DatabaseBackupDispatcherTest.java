package com.chua.common.support.task.backup;

import com.chua.common.support.database.JdbcUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 数据库备份门户测试：{@link DatabaseBackupDispatcher} 的产品识别、原生/回落与入参校验。
 *
 * <p>门户入口 = {@code backupDatabase / backupTables}；H2 内存库真实建表后备份到临时目录，
 * 断言落在「备份产物存在且含 SQL」「jdbc 模式强制走 JDBC」「空表清单被拒绝」等结论上。</p>
 */
class DatabaseBackupDispatcherTest {

    private static void createTable(String url, String table) throws Exception {
        try (Connection conn = JdbcUtils.getConnection(url, "sa", "");
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE " + table + "(id int)");
            stmt.execute("INSERT INTO " + table + " VALUES (1)");
        }
    }

    private static DatabaseBackupConfig config(String url, Path backupDir) {
        return DatabaseBackupConfig.builder()
                .jdbcUrl(url).username("sa").password("")
                .backupDir(backupDir).build();
    }

    @Test
    void detectsProductsAndFileDatabases() {
        assertEquals("mysql", DatabaseProducts.detect("jdbc:mysql://h:3306/db"));
        assertEquals("mysql", DatabaseProducts.detect("jdbc:mariadb://h:3306/db"));
        assertEquals("postgresql", DatabaseProducts.detect("jdbc:postgresql://h:5432/db"));
        assertEquals("sqlserver", DatabaseProducts.detect("jdbc:sqlserver://h:1433;db"));
        assertEquals("oracle", DatabaseProducts.detect("jdbc:oracle:thin:@h:1521:orcl"));
        assertEquals("sqlite", DatabaseProducts.detect("jdbc:sqlite:/tmp/x.db"));
        assertEquals("h2", DatabaseProducts.detect("jdbc:h2:mem:x"));
        assertEquals("unknown", DatabaseProducts.detect("jdbc:unknown:x"));
        assertTrue(DatabaseProducts.isFileDatabase("jdbc:sqlite:/tmp/x.db"));
        assertTrue(DatabaseProducts.isFileDatabase("jdbc:h2:mem:x"));
        assertFalse(DatabaseProducts.isFileDatabase("jdbc:mysql://h/db"));
    }

    @Test
    void h2AutoBackupWritesSqlArtifact(@TempDir Path dir) throws Exception {
        String url = "jdbc:h2:mem:dbdisp_auto;DB_CLOSE_DELAY=-1";
        createTable(url, "t_auto");
        Path backupDir = dir.resolve("backup");

        BackupResult result = new DatabaseBackupDispatcher().backupDatabase(config(url, backupDir));

        assertTrue(result.isSuccess(), "H2 备份必须成功: " + result.getErrorMessage());
        assertTrue("h2".equals(result.getMode()) || "jdbc".equals(result.getMode()),
                "模式应为 h2 原生或 jdbc 回落，实际 " + result.getMode());
        assertNotNull(result.getBackupPath());
        assertTrue(Files.isDirectory(result.getBackupPath()), "必须产出批次目录");

        try (var walk = Files.walk(result.getBackupPath())) {
            List<Path> sqlFiles = walk.filter(p -> p.toString().toLowerCase().endsWith(".sql")).toList();
            assertFalse(sqlFiles.isEmpty(), "备份目录必须包含 .sql 产物");
            String sql = Files.readString(sqlFiles.get(0), StandardCharsets.UTF_8);
            assertTrue(sql.toUpperCase().contains("T_AUTO"),
                    "SQL 产物必须包含被备份的表 T_AUTO，实际前 200 字: "
                            + sql.substring(0, Math.min(200, sql.length())));
        }
    }

    @Test
    void jdbcModeForcesJdbcProvider(@TempDir Path dir) throws Exception {
        String url = "jdbc:h2:mem:dbdisp_jdbc;DB_CLOSE_DELAY=-1";
        createTable(url, "t_jdbc");
        DatabaseBackupConfig config = config(url, dir.resolve("backup")).toBuilder()
                .backupMode("jdbc").build();

        BackupResult result = new DatabaseBackupDispatcher().backupDatabase(config);

        assertTrue(result.isSuccess(), "jdbc 模式备份必须成功: " + result.getErrorMessage());
        assertEquals("jdbc", result.getMode(), "backupMode=jdbc 必须走 JDBC 实现");
        assertFalse(result.isFallback(), "显式 jdbc 模式不算回落");
    }

    @Test
    void backupTablesRejectsEmptyTableList(@TempDir Path dir) {
        String url = "jdbc:h2:mem:dbdisp_tables;DB_CLOSE_DELAY=-1";
        DatabaseBackupConfig config = config(url, dir.resolve("backup"));
        TableBackupConfig tableConfig = TableBackupConfig.builder().database(config).build();

        BackupResult result = new DatabaseBackupDispatcher().backupTables(tableConfig);

        assertFalse(result.isSuccess(), "未指定表清单必须失败");
        assertNotNull(result.getErrorMessage());
        assertTrue(result.getErrorMessage().contains("表"),
                "错误信息应说明缺少表清单，实际 " + result.getErrorMessage());
    }

    @Test
    void unreachableDatabaseFailsButKeepsJdbcMode(@TempDir Path dir) {
        DatabaseBackupConfig config = config("jdbc:no-such-driver:db2", dir.resolve("backup"));

        BackupResult result = new DatabaseBackupDispatcher().backupDatabase(config);

        assertFalse(result.isSuccess(), "连不上库时备份必须失败");
        assertEquals("jdbc", result.getMode(), "失败时应标明走了 JDBC 回落");
    }
}
