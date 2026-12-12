package com.chua.common.support.task.backup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 增量备份门户测试：{@code BackupManager.backupIncremental} 只复制基线之后改动的文件。
 *
 * <p>判定口径 = 源文件 {@code lastModifiedTime > since}；用真实文件与 {@code setLastModifiedTime}
 * 造新旧，断言落在「复制了哪些文件、内容为何、空增量时 fileCount=0」。</p>
 */
class DirectoryIncrementalBackupTest {

    private static Path write(Path file, String content, long millis) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
        Files.setLastModifiedTime(file, FileTime.fromMillis(millis));
        return file;
    }

    private static BackupConfig config(Path source, Path backup) {
        return BackupConfig.builder().sourceDir(source).backupDir(backup).build();
    }

    @Test
    void copiesOnlyFilesChangedAfterBaseline(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("src");
        Path backup = dir.resolve("backup");
        long baseline = 1_700_000_000_000L;

        write(source.resolve("old.txt"), "OLD", baseline - 10_000);
        write(source.resolve("sub/new.txt"), "NEW", baseline + 10_000);
        write(source.resolve("mid.txt"), "MID", baseline);

        BackupResult result = new BackupManager().backupIncremental(config(source, backup), baseline);

        assertTrue(result.isSuccess(), "增量备份必须成功: " + result.getErrorMessage());
        assertEquals(1, result.getFileCount(), "只有基线之后改动的文件应被复制");

        Path today = backup.resolve(LocalDate.now().toString());
        assertTrue(Files.exists(today.resolve("sub/new.txt")), "基线后改动的文件必须被复制");
        assertEquals("NEW", Files.readString(today.resolve("sub/new.txt")));
        assertFalse(Files.exists(today.resolve("old.txt")), "基线前文件不得复制");
        assertFalse(Files.exists(today.resolve("mid.txt")), "恰好等于基线的文件不得复制（判定为 > since）");
    }

    @Test
    void emptyIncrementalReportsZeroFiles(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("src");
        Path backup = dir.resolve("backup");
        write(source.resolve("a.txt"), "A", 1_600_000_000_000L);

        BackupResult result = new BackupManager()
                .backupIncremental(config(source, backup), 1_700_000_000_000L);

        assertTrue(result.isSuccess(), "无变更的增量备份仍应成功: " + result.getErrorMessage());
        assertEquals(0, result.getFileCount(), "无基线后改动时 fileCount 必须为 0");
    }

    @Test
    void changedFileContentIsCopied(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("src");
        Path backup = dir.resolve("backup");
        long baseline = 1_700_000_000_000L;
        write(source.resolve("a.txt"), "v1", baseline - 1_000);

        BackupManager manager = new BackupManager();
        assertEquals(1, manager.backupIncremental(config(source, backup), baseline - 2_000)
                .getFileCount(), "v1 应在基线之后被复制");

        write(source.resolve("a.txt"), "v2-longer", baseline + 20_000);
        BackupResult second = manager.backupIncremental(config(source, backup), baseline);

        assertTrue(second.isSuccess(), "第二次增量必须成功: " + second.getErrorMessage());
        assertEquals(1, second.getFileCount());
        Path today = backup.resolve(LocalDate.now().toString());
        assertEquals("v2-longer", Files.readString(today.resolve("a.txt")),
                "改动后的新内容必须覆盖旧备份");
    }
}
