package com.chua.common.support.task.backup;

import com.chua.common.support.database.JdbcUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 恢复预检门户测试：{@link RestorePreflight} 对 H2 目标库的真实 check 链路。
 *
 * <p>门户入口 = {@code RestorePreflight.check(config)}；用真实 .sql 脚本与 H2 内存库，
 * 断言落在「空库通过 / 非空库拒绝 / skipEmptyCheck / 缺脚本 / 连不上库」这些业务结论上。</p>
 */
class RestorePreflightTest {

    private static Path script(Path dir, String name, String sql) throws Exception {
        Path file = dir.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, sql, StandardCharsets.UTF_8);
        return file;
    }

    private static DatabaseRestoreConfig config(Path script, String jdbcUrl, boolean skipEmpty) {
        return DatabaseRestoreConfig.builder()
                .jdbcUrl(jdbcUrl).username("sa").password("")
                .scriptFile(script).skipEmptyCheck(skipEmpty).build();
    }

    @Test
    void checkPassesOnEmptyH2Target(@TempDir Path dir) throws Exception {
        Path sql = script(dir, "database.sql",
                "CREATE TABLE t1(id int);\nINSERT INTO t1 VALUES (1);");

        RestorePreflight.PreflightResult result = RestorePreflight.check(
                config(sql, "jdbc:h2:mem:pf_ok;DB_CLOSE_DELAY=-1", false));

        assertTrue(result.success(), "空库预检必须通过，检查项: " + result.checks());
        assertEquals(RestorePreflight.MODE_CHECK, result.mode());
        assertEquals(2, result.statementCount(), "应统计出两条语句");
        assertTrue(result.checks().stream().allMatch(RestorePreflight.CheckItem::passed));
    }

    @Test
    void checkFailsWhenTargetIsNotEmpty(@TempDir Path dir) throws Exception {
        Path sql = script(dir, "database.sql", "CREATE TABLE t1(id int);");
        String url = "jdbc:h2:mem:pf_busy;DB_CLOSE_DELAY=-1";
        try (Connection conn = JdbcUtils.getConnection(url, "sa", "");
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE existing_table(id int)");
        }

        RestorePreflight.PreflightResult result = RestorePreflight.check(config(sql, url, false));

        assertFalse(result.success(), "目标库非空时必须拒绝恢复");
        assertTrue(result.checks().stream().anyMatch(c -> !c.passed() && c.message().contains("目标库")),
                "必须给出目标库非空的失败项，实际 " + result.checks());
    }

    @Test
    void skipEmptyCheckAllowsNonEmptyTarget(@TempDir Path dir) throws Exception {
        Path sql = script(dir, "database.sql", "CREATE TABLE t1(id int);");
        String url = "jdbc:h2:mem:pf_skip;DB_CLOSE_DELAY=-1";
        try (Connection conn = JdbcUtils.getConnection(url, "sa", "");
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE existing_table(id int)");
        }

        RestorePreflight.PreflightResult result = RestorePreflight.check(config(sql, url, true));

        assertTrue(result.success(), "skipEmptyCheck=true 时应放行，检查项: " + result.checks());
    }

    @Test
    void missingScriptFails(@TempDir Path dir) {
        Path absent = dir.resolve("absent.sql");
        RestorePreflight.PreflightResult result = RestorePreflight.check(
                config(absent, "jdbc:h2:mem:pf_missing;DB_CLOSE_DELAY=-1", false));

        assertFalse(result.success(), "脚本不存在时必须失败");
        assertTrue(result.checks().stream().anyMatch(c -> !c.passed() && c.message().contains("脚本")),
                "必须给出脚本缺失的失败项，实际 " + result.checks());
    }

    @Test
    void unreachableDatabaseFails(@TempDir Path dir) throws Exception {
        Path sql = script(dir, "database.sql", "CREATE TABLE t1(id int);");
        RestorePreflight.PreflightResult result = RestorePreflight.check(
                config(sql, "jdbc:no-such-driver:db", false));

        assertFalse(result.success(), "连不上目标库时必须失败");
        assertTrue(result.checks().stream().anyMatch(c -> !c.passed() && c.name().contains("连接")),
                "必须给出连接失败的检查项，实际 " + result.checks());
    }
}
