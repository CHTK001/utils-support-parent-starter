package com.chua.common.support.task.backup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 轮询目录备份门户测试：{@link PolledDirectoryBackup} 把轮询目录里已处理的文件转成
 * insert 记录落盘。
 *
 * <p>门户入口 = {@code BackupProvider.execute(BackupConfig)}
 * （{@link PolledDirectoryBackup#type()} = {@code polled}）；
 * 落盘结构 = {@code {backupDir}/{yyyy-MM-dd}/{sourceDir 名}/{原文件名}.insert.json}。
 * 默认转换器把原文原样嵌入 {@code data}；已是 {@code .insert.json} 的文件跳过；
 * 转换器返回 {@code null} 表示跳过该文件；源目录不存在时成功且 0 文件。</p>
 */
class PolledDirectoryBackupTest {

    private static BackupConfig config(Path source, Path backup) {
        return BackupConfig.builder().sourceDir(source).backupDir(backup).build();
    }

    private static Path todayRoot(Path backup) {
        return backup.resolve(LocalDate.now().toString());
    }

    @Test
    void transformsProcessedFilesIntoInsertRecords(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("inbox");
        Path backup = dir.resolve("backup");
        Files.createDirectories(source);
        Files.writeString(source.resolve("msg-001.json"), "{\"amount\":42}", StandardCharsets.UTF_8);

        BackupResult result = new PolledDirectoryBackup().execute(config(source, backup));

        assertTrue(result.isSuccess(), "备份必须成功: " + result.getErrorMessage());
        assertEquals("polled", new PolledDirectoryBackup().type());
        assertEquals(1, result.getFileCount(), "一个源文件应产出一个 insert 记录");

        Path written = todayRoot(backup).resolve("inbox").resolve("msg-001.json.insert.json");
        assertTrue(Files.exists(written), "insert 记录必须按日期/源目录名落盘: " + written);
        String content = Files.readString(written, StandardCharsets.UTF_8);
        assertTrue(content.contains("\"type\":\"insert\""), "必须标记 insert 类型: " + content);
        assertTrue(content.contains("\"source\":\"msg-001.json\""), "必须带源文件名: " + content);
        assertTrue(content.contains("\"data\":{\"amount\":42}"), "原文必须原样嵌入 data: " + content);
    }

    @Test
    void nestedFilesAreFlattenedByName(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("inbox");
        Path backup = dir.resolve("backup");
        Files.createDirectories(source.resolve("sub"));
        Files.writeString(source.resolve("top.txt"), "TOP", StandardCharsets.UTF_8);
        Files.writeString(source.resolve("sub/deep.txt"), "DEEP", StandardCharsets.UTF_8);

        BackupResult result = new PolledDirectoryBackup().execute(config(source, backup));

        assertTrue(result.isSuccess(), "备份必须成功: " + result.getErrorMessage());
        assertEquals(2, result.getFileCount(), "顶层与嵌套文件都应被备份");
        Path root = todayRoot(backup).resolve("inbox");
        assertTrue(Files.exists(root.resolve("top.txt.insert.json")));
        // walkFileTree 递归但只用文件名作备份名：嵌套文件平铺到源目录名下
        assertTrue(Files.exists(root.resolve("deep.txt.insert.json")),
                "嵌套文件应以文件名落到源目录名下");
        assertTrue(Files.readString(root.resolve("deep.txt.insert.json")).contains("\"data\":DEEP"));
    }

    @Test
    void alreadyBackedUpFilesAreSkipped(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("inbox");
        Path backup = dir.resolve("backup");
        Files.createDirectories(source);
        Files.writeString(source.resolve("old.json.insert.json"), "OLD", StandardCharsets.UTF_8);
        Files.writeString(source.resolve("fresh.json"), "{\"x\":1}", StandardCharsets.UTF_8);

        BackupResult result = new PolledDirectoryBackup().execute(config(source, backup));

        assertTrue(result.isSuccess(), "备份必须成功: " + result.getErrorMessage());
        assertEquals(1, result.getFileCount(), ".insert.json 文件必须跳过，只有 fresh 产出记录");
        assertFalse(Files.exists(todayRoot(backup).resolve("inbox").resolve("old.json.insert.json.insert.json")),
                "已备份文件不得二次备份");
    }

    @Test
    void nullTransformSkipsFile(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("inbox");
        Path backup = dir.resolve("backup");
        Files.createDirectories(source);
        Files.writeString(source.resolve("skip.txt"), "SKIP-ME", StandardCharsets.UTF_8);
        Files.writeString(source.resolve("keep.txt"), "KEEP-ME", StandardCharsets.UTF_8);

        PolledDirectoryBackup provider = new PolledDirectoryBackup((fileName, content) ->
                fileName.startsWith("skip") ? null : "TRANSFORMED:" + content);
        BackupResult result = provider.execute(config(source, backup));

        assertTrue(result.isSuccess(), "备份必须成功: " + result.getErrorMessage());
        assertEquals(1, result.getFileCount(), "转换返回 null 的文件必须跳过");
        Path root = todayRoot(backup).resolve("inbox");
        assertFalse(Files.exists(root.resolve("skip.txt.insert.json")), "被跳过的文件不得落盘");
        assertEquals("TRANSFORMED:KEEP-ME", Files.readString(root.resolve("keep.txt.insert.json")));
    }

    @Test
    void missingSourceDirSucceedsWithZeroFiles(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("does-not-exist");
        Path backup = dir.resolve("backup");

        BackupResult result = new PolledDirectoryBackup().execute(config(source, backup));

        assertTrue(result.isSuccess(), "源目录不存在应成功而非失败: " + result.getErrorMessage());
        assertEquals(0, result.getFileCount(), "无源文件时 fileCount 必须为 0");
        assertEquals(List.of(), result.getFiles());
    }
}
