package com.chua.common.support.task.backup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 备份校验门户测试：{@link BackupVerifier} 按清单核对字节数与 SHA-256。
 *
 * <p>门户入口 = {@code BackupVerifier.verify(Path)}；用真实目录 + manifest.json 构造，
 * 断言落在「校验通过 / 篡改 / 缺失 / 未登记 / 非法目标」这些业务结论上。</p>
 */
class BackupVerifierTest {

    private static Path write(Path file, String content) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    private static void writeManifest(Path dir, String... names) throws Exception {
        List<BackupManifest.FileEntry> entries = new java.util.ArrayList<>();
        for (String name : names) {
            Path file = dir.resolve(name);
            entries.add(new BackupManifest.FileEntry(name, Files.size(file),
                    BackupManifest.sha256Hex(file)));
        }
        BackupManifest manifest = new BackupManifest("monitordb", "2026-12-11T00:00:00Z",
                BackupManifest.ALGORITHM_SHA256, entries);
        write(dir.resolve(BackupManifest.MANIFEST_FILE_NAME), manifest.toJson());
    }

    @Test
    void verifiesDirectoryAgainstManifest(@TempDir Path dir) throws Exception {
        write(dir.resolve("database.sql"), "CREATE TABLE t(id int);");
        writeManifest(dir, "database.sql");

        BackupVerifier.VerificationResult result = BackupVerifier.verify(dir);
        assertTrue(result.success(), "清单与文件一致时必须通过，实际错误: " + result.errors());
        assertEquals(1, result.filesChecked());
        assertTrue(result.errors().isEmpty());
    }

    @Test
    void detectsTamperedFile(@TempDir Path dir) throws Exception {
        write(dir.resolve("database.sql"), "ORIGINAL");
        writeManifest(dir, "database.sql");
        write(dir.resolve("database.sql"), "TAMPERED-WITH-MORE-BYTES");

        BackupVerifier.VerificationResult result = BackupVerifier.verify(dir);
        assertFalse(result.success(), "内容被改动后必须校验失败");
        assertTrue(result.errors().stream().anyMatch(e -> e.contains("database.sql")),
                "错误必须指出具体文件，实际 " + result.errors());
    }

    @Test
    void detectsMissingFile(@TempDir Path dir) throws Exception {
        write(dir.resolve("database.sql"), "SQL");
        writeManifest(dir, "database.sql");
        Files.delete(dir.resolve("database.sql"));

        BackupVerifier.VerificationResult result = BackupVerifier.verify(dir);
        assertFalse(result.success());
        assertTrue(result.errors().stream().anyMatch(e -> e.contains("database.sql")),
                "必须报文件缺失，实际 " + result.errors());
    }

    @Test
    void detectsUndeclaredSqlFile(@TempDir Path dir) throws Exception {
        write(dir.resolve("database.sql"), "SQL");
        writeManifest(dir, "database.sql");
        write(dir.resolve("extra.sql"), "SELECT 1;");

        BackupVerifier.VerificationResult result = BackupVerifier.verify(dir);
        assertFalse(result.success(), "清单外多出的 .sql 必须判失败");
        assertTrue(result.errors().stream().anyMatch(e -> e.contains("extra.sql")),
                "错误必须点名未登记的脚本，实际 " + result.errors());
    }

    @Test
    void rejectsMissingOrUnsupportedTarget(@TempDir Path dir) throws Exception {
        assertFalse(BackupVerifier.verify(null).success());
        assertFalse(BackupVerifier.verify(dir.resolve("absent-dir")).success());

        Path txt = write(dir.resolve("notes.txt"), "x");
        BackupVerifier.VerificationResult unsupported = BackupVerifier.verify(txt);
        assertFalse(unsupported.success());
        assertTrue(unsupported.errors().stream().anyMatch(e -> e.contains("不支持")),
                "非目录/zip/sql 目标必须显式拒绝，实际 " + unsupported.errors());
    }
}
