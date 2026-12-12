package com.chua.common.support.task.backup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 备份归档门户测试：{@link BackupArchive} 的 zip 解包安全边界。
 *
 * <p>门户入口 = {@code extract(archive, directory)}；沿用真实 zip 文件，断言落在
 * 「只取 SQL/清单、拒绝路径穿越、拒绝多批次目录、拒绝重名、无 SQL 报错」。</p>
 */
class BackupArchiveTest {

    private static Path zip(Path zipFile, String... namesAndContents) throws IOException {
        Files.createDirectories(zipFile.getParent());
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zipFile),
                StandardCharsets.UTF_8)) {
            for (int i = 0; i < namesAndContents.length; i += 2) {
                out.putNextEntry(new ZipEntry(namesAndContents[i]));
                out.write(namesAndContents[i + 1].getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return zipFile;
    }

    @Test
    void extractsSqlAndManifestAndSkipsOtherFiles(@TempDir Path dir) throws Exception {
        Path archive = zip(dir.resolve("batch.zip"),
                "batch-1/database.sql", "CREATE TABLE t(id int);",
                "batch-1/manifest.json", "{}",
                "batch-1/notes.txt", "ignore me");

        Path target = Files.createDirectories(dir.resolve("out"));
        List<Path> scripts = BackupArchive.extract(archive, target);

        assertEquals(1, scripts.size(), "只应返回 .sql 脚本");
        assertEquals("database.sql", scripts.get(0).getFileName().toString());
        assertEquals("CREATE TABLE t(id int);", Files.readString(scripts.get(0)));
        assertTrue(Files.exists(target.resolve("manifest.json")), "清单必须一并解出");
        assertFalse(Files.exists(target.resolve("notes.txt")), "非 sql/清单文件不得解出");
    }

    @Test
    void rejectsPathTraversalEntry(@TempDir Path dir) throws Exception {
        Path archive = zip(dir.resolve("evil.zip"), "../evil.sql", "x");
        Path target = Files.createDirectories(dir.resolve("out"));

        IOException error = assertThrows(IOException.class, () -> BackupArchive.extract(archive, target));
        assertTrue(error.getMessage().contains("不安全"), "必须拒绝路径穿越，实际 " + error.getMessage());
        assertFalse(Files.exists(dir.resolve("evil.sql")), "穿越文件不得落盘");
    }

    @Test
    void rejectsAbsoluteOrDrivePath(@TempDir Path dir) throws Exception {
        Path absolute = zip(dir.resolve("abs.zip"), "/tmp/evil.sql", "x");
        Path drive = zip(dir.resolve("drive.zip"), "C:/evil.sql", "x");
        Path target = Files.createDirectories(dir.resolve("out"));

        assertThrows(IOException.class, () -> BackupArchive.extract(absolute, target));
        assertThrows(IOException.class, () -> BackupArchive.extract(drive, target));
    }

    @Test
    void rejectsMultipleBatchDirectories(@TempDir Path dir) throws Exception {
        Path archive = zip(dir.resolve("multi.zip"),
                "batch-1/a.sql", "A",
                "batch-2/b.sql", "B");
        Path target = Files.createDirectories(dir.resolve("out"));

        IOException error = assertThrows(IOException.class, () -> BackupArchive.extract(archive, target));
        assertTrue(error.getMessage().contains("多个目录") || error.getMessage().contains("批次"),
                "必须拒绝多批次目录，实际 " + error.getMessage());
    }

    @Test
    void rejectsDuplicateNamesAndArchiveWithoutSql(@TempDir Path dir) throws Exception {
        Path duplicate = zip(dir.resolve("dup.zip"),
                "batch-1/a.sql", "A",
                "batch-1/A.sql", "B");
        Path noSql = zip(dir.resolve("empty.zip"), "batch-1/readme.txt", "x");
        Path target = Files.createDirectories(dir.resolve("out"));

        IOException dup = assertThrows(IOException.class,
                () -> BackupArchive.extract(duplicate, target));
        assertTrue(dup.getMessage().contains("重复"), "必须拒绝重名脚本，实际 " + dup.getMessage());

        IOException empty = assertThrows(IOException.class,
                () -> BackupArchive.extract(noSql, target));
        assertTrue(empty.getMessage().contains("未找到"), "无 SQL 必须报错，实际 " + empty.getMessage());
    }
}
