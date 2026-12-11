package com.chua.common.support.task.backup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 备份门户测试：{@link BackupManager} 的目录备份 / 归档 / 清理 / 恢复真实链路。
 *
 * <p>门户入口 = {@code new BackupManager()}；链路 = 源目录 → 备份根/日期目录 →
 * 历史归档 zip → 过期清理 → 按最新日期恢复。断言落在真实文件与内容上。</p>
 */
class BackupManagerTest {

    private static void write(Path file, String content) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static String read(Path file) throws Exception {
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    private static BackupConfig config(Path source, Path backup) {
        return BackupConfig.builder().sourceDir(source).backupDir(backup).build();
    }

    @Test
    void backupDirectoryCopiesOnlyIncludedFiles(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("src");
        Path backup = dir.resolve("backup");
        write(source.resolve("a.txt"), "A");
        write(source.resolve("sub/b.txt"), "BB");
        write(source.resolve("skip.log"), "LOG");
        write(source.resolve("keep.md"), "MD");

        BackupConfig config = BackupConfig.builder()
                .sourceDir(source).backupDir(backup).includePattern("*.txt").build();
        BackupResult result = new BackupManager().backupDirectory(config);

        assertTrue(result.isSuccess(), "备份必须成功: " + result.getErrorMessage());
        assertEquals(2, result.getFileCount(), "只应复制两个 .txt 文件");
        assertEquals(3L, result.getTotalSize(), "文件内容总大小应为 1 + 2 字节");

        Path today = backup.resolve(LocalDate.now().toString());
        assertEquals(today, result.getBackupPath(), "备份路径应为备份根下的日期目录");
        assertEquals("A", read(today.resolve("a.txt")));
        assertEquals("BB", read(today.resolve("sub/b.txt")), "必须保留相对目录结构");
        assertFalse(Files.exists(today.resolve("skip.log")), "未命中 include 的文件不得复制");
        assertFalse(Files.exists(today.resolve("keep.md")), "未命中 include 的文件不得复制");
    }

    @Test
    void excludePatternWinsOverInclude(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("src");
        Path backup = dir.resolve("backup");
        write(source.resolve("a.txt"), "A");
        write(source.resolve("b.txt"), "B");
        write(source.resolve("skip.log"), "LOG");

        BackupConfig config = BackupConfig.builder()
                .sourceDir(source).backupDir(backup).excludePattern("*.log").build();
        BackupResult result = new BackupManager().backupDirectory(config);

        assertTrue(result.isSuccess(), "备份必须成功: " + result.getErrorMessage());
        assertEquals(2, result.getFileCount(), "exclude 应排除 .log");
        Path today = backup.resolve(LocalDate.now().toString());
        assertFalse(Files.exists(today.resolve("skip.log")), "exclude 命中的文件不得复制");
    }

    @Test
    void archivesYesterdayDirectoryAndListsBackups(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("src");
        Path backup = dir.resolve("backup");
        write(source.resolve("a.txt"), "A");

        LocalDate yesterday = LocalDate.now().minusDays(1);
        write(backup.resolve(yesterday.toString()).resolve("old.txt"), "OLD");

        BackupConfig config = config(source, backup);
        BackupResult result = new BackupManager().backupDirectory(config);
        assertTrue(result.isSuccess(), "备份必须成功: " + result.getErrorMessage());

        Path zip = backup.resolve("archive").resolve(yesterday + ".zip");
        assertTrue(Files.exists(zip), "昨天的日期目录必须被压缩为 archive/<date>.zip");
        assertFalse(Files.exists(backup.resolve(yesterday.toString())), "压缩后原日期目录应删除");
        assertTrue(new BackupManager().listBackups(config).stream()
                        .anyMatch(p -> p.getFileName().toString().equals(yesterday + ".zip")),
                "listBackups 必须列出历史归档");

        // 关闭归档压缩：昨天目录保留，不再产出 zip
        Path backup2 = dir.resolve("backup2");
        write(backup2.resolve(yesterday.toString()).resolve("old.txt"), "OLD");
        BackupConfig noCompress = BackupConfig.builder()
                .sourceDir(source).backupDir(backup2).compressArchives(false).build();
        assertTrue(new BackupManager().backupDirectory(noCompress).isSuccess());
        assertTrue(Files.exists(backup2.resolve(yesterday.toString())), "关闭压缩后不得删除日期目录");
        assertFalse(Files.exists(backup2.resolve("archive").resolve(yesterday + ".zip")),
                "关闭压缩后不得产出归档 zip");
    }

    @Test
    void cleanExpiredRemovesOnlyArchivesBeforeCutoff(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("src");
        Path backup = dir.resolve("backup");
        write(source.resolve("a.txt"), "A");

        LocalDate old = LocalDate.now().minusDays(40);
        LocalDate recent = LocalDate.now().minusDays(1);
        write(backup.resolve("archive").resolve(old + ".zip"), "OLD");
        write(backup.resolve("archive").resolve(recent + ".zip"), "NEW");

        BackupConfig config = BackupConfig.builder()
                .sourceDir(source).backupDir(backup).retentionDays(30).build();
        int removed = new BackupManager().cleanExpired(config);

        assertEquals(1, removed, "只应删除超过保留期的归档");
        assertFalse(Files.exists(backup.resolve("archive").resolve(old + ".zip")));
        assertTrue(Files.exists(backup.resolve("archive").resolve(recent + ".zip")),
                "保留期内的归档不得删除");
    }

    @Test
    void restoreLatestRestoresBackedUpFiles(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("src");
        Path backup = dir.resolve("backup");
        write(source.resolve("a.txt"), "A");
        write(source.resolve("sub/b.txt"), "BB");

        BackupManager manager = new BackupManager();
        BackupResult backupResult = manager.backupDirectory(config(source, backup));
        assertTrue(backupResult.isSuccess(), "备份必须成功: " + backupResult.getErrorMessage());

        Path target = dir.resolve("restore");
        RestoreConfig restoreConfig = RestoreConfig.builder()
                .backupDir(backup).targetDir(target).build();
        RestoreResult restoreResult = manager.restoreLatest(restoreConfig);

        assertTrue(restoreResult.isSuccess(), "恢复必须成功: " + restoreResult.getErrorMessage());
        assertEquals(2, restoreResult.getFileCount(), "应恢复两个文件");
        assertEquals("A", read(target.resolve("a.txt")));
        assertEquals("BB", read(target.resolve("sub/b.txt")), "必须保留相对目录结构");
        assertNotNull(restoreResult.getTargetDir());
    }
}
