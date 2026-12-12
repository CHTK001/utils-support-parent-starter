package com.chua.common.support.task.backup;

import com.chua.common.support.database.JdbcUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 恢复预检 {@code dryRun} 门户测试：{@link RestorePreflight#dryRun} 的事务回滚语义。
 *
 * <p>门户入口 = {@code RestorePreflight.dryRun(config)}。H2 因 DDL 隐式提交，
 * 在 {@code dryRun} 的事务回滚审查阶段被显式拒绝（仅能测「拒绝」）；
 * SQLite 的 DDL 与 DML 在同一事务内可一起回滚（驱动元数据三项能力齐备），
 * 因此用真实 SQLite 文件库断言「语句真执行 → 事务回滚 → 表不存在」这一业务结论。</p>
 */
class RestorePreflightDryRunTest {

    private static Path script(Path dir, String name, String sql) throws Exception {
        Path file = dir.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, sql, StandardCharsets.UTF_8);
        return file;
    }

    private static DatabaseRestoreConfig config(Path script, String jdbcUrl, boolean skipEmpty) {
        return DatabaseRestoreConfig.builder()
                .jdbcUrl(jdbcUrl).username("").password("")
                .scriptFile(script).skipEmptyCheck(skipEmpty)
                .driverClass("org.sqlite.JDBC").build();
    }

    private static boolean userTableExists(String jdbcUrl, String table) throws Exception {
        try (Connection conn = JdbcUtils.getConnection(jdbcUrl, "", "");
             Statement ignored = conn.createStatement()) {
            DatabaseMetaData meta = conn.getMetaData();
            try (ResultSet rs = meta.getTables(null, null, table, new String[]{"TABLE"})) {
                boolean found = rs.next();
                if (!found) {
                    // SQLite 元数据表名匹配大小写不敏感；未命中再用精确查询兜底
                    try (Statement stmt = conn.createStatement()) {
                        stmt.executeQuery("SELECT name FROM sqlite_master WHERE type='table' AND name='" + table + "'");
                    } catch (Exception ignored2) {
                        return false;
                    }
                    try (ResultSet r2 = conn.createStatement().executeQuery(
                            "SELECT name FROM sqlite_master WHERE type='table' AND name='" + table + "'")) {
                        return r2.next();
                    }
                }
                return true;
            }
        }
    }

    @Test
    void dryRunExecutesThenRollsBackOnTransactionalSqlite(@TempDir Path dir) throws Exception {
        Path sql = script(dir, "database.sql",
                "CREATE TABLE dry_t(id INTEGER PRIMARY KEY, name TEXT);\n"
                        + "INSERT INTO dry_t VALUES (1, 'a');\n"
                        + "insert into dry_t values (2, 'b');");
        String url = "jdbc:sqlite:" + dir.resolve("dry.db");

        RestorePreflight.PreflightResult result = RestorePreflight.dryRun(config(sql, url, false));

        assertTrue(result.success(), "空 SQLite 库的 dryRun 必须成功，检查项: " + result.checks());
        assertEquals(RestorePreflight.MODE_DRY_RUN, result.mode());
        assertEquals(3, result.statementCount(), "三条语句应全部被计数");
        assertTrue(result.checks().stream().anyMatch(c -> c.name().contains("试运行回滚") && c.passed()),
                "必须含「试运行回滚」通过项，实际 " + result.checks());
        assertFalse(userTableExists(url, "dry_t"),
                "回滚后表绝不能存在：dryRun 只试运行，不落库");
    }

    @Test
    void dryRunRejectsNonEmptyTarget(@TempDir Path dir) throws Exception {
        Path sql = script(dir, "database.sql", "CREATE TABLE dry_t2(id INTEGER PRIMARY KEY);");
        String url = "jdbc:sqlite:" + dir.resolve("dry2.db");
        try (Connection conn = JdbcUtils.getConnection(url, "", "");
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE existing(id INTEGER)");
        }

        RestorePreflight.PreflightResult result = RestorePreflight.dryRun(config(sql, url, false));

        assertFalse(result.success(), "非空目标库必须拒绝试运行");
        assertTrue(result.checks().stream().anyMatch(c -> !c.passed()),
                "必须含失败检查项，实际 " + result.checks());
        assertFalse(userTableExists(url, "dry_t2"), "被拒绝时脚本绝不能被执行");
        assertTrue(userTableExists(url, "existing"), "原表不得受影响");
    }

    @Test
    void dryRunRejectsUnsupportedStatementsBeforeExecuting(@TempDir Path dir) throws Exception {
        Path sql = script(dir, "database.sql",
                "CREATE TABLE dry_t3(id INTEGER PRIMARY KEY);\nTRUNCATE TABLE dry_t3;");
        String url = "jdbc:sqlite:" + dir.resolve("dry3.db");

        RestorePreflight.PreflightResult result = RestorePreflight.dryRun(config(sql, url, false));

        assertFalse(result.success(), "含不能保证回滚的语句时必须拒绝");
        assertTrue(result.checks().stream().anyMatch(c -> !c.passed()
                        && String.valueOf(c.message()).contains("回滚")),
                "必须给出回滚语义相关的拒绝原因，实际 " + result.checks());
        assertFalse(userTableExists(url, "dry_t3"), "拒绝时脚本绝不能被执行");
    }
}
