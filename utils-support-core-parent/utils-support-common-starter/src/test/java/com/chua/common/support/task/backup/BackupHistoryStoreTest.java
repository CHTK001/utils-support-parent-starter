package com.chua.common.support.task.backup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 备份历史门户测试：{@link BackupHistoryStore} 的 JSONL 实现。
 *
 * <p>门户入口 = {@code append(record)} / {@code list(limit)}；JSONL 落在备份根目录，
 * 断言落在「倒序返回、limit 生效、跨实例可见、坏行跳过、空串归一为 null」。</p>
 */
class BackupHistoryStoreTest {

    private static BackupHistoryRecord record(String id, String startTime, String backupPath, String error) {
        return new BackupHistoryRecord(id, "monitordb", true, backupPath, null,
                1, 10L, 5L, startTime, startTime, error);
    }

    @Test
    void appendsAndListsNewestFirstWithLimit(@TempDir Path dir) {
        BackupHistoryStore store = new JsonlBackupHistoryStore(dir);
        store.append(record("1", "2026-12-12T00:00:01", "/b1", null));
        store.append(record("2", "2026-12-12T00:00:02", "/b2", null));
        store.append(record("3", "2026-12-12T00:00:03", "/b3", null));

        List<BackupHistoryRecord> latestTwo = store.list(2);
        assertEquals(2, latestTwo.size(), "limit=2 只应返回两条");
        assertEquals(List.of("3", "2"), latestTwo.stream().map(BackupHistoryRecord::id).toList(),
                "必须按写入时间倒序返回");

        List<BackupHistoryRecord> all = store.list(10);
        assertEquals(List.of("3", "2", "1"), all.stream().map(BackupHistoryRecord::id).toList());
    }

    @Test
    void historyPersistsAcrossInstances(@TempDir Path dir) {
        new JsonlBackupHistoryStore(dir).append(record("1", "2026-12-12T00:00:01", "/b1", null));

        BackupHistoryStore reopened = new JsonlBackupHistoryStore(dir);
        List<BackupHistoryRecord> records = reopened.list(1);
        assertEquals(1, records.size());
        assertEquals("1", records.get(0).id());
        assertEquals("/b1", records.get(0).backupPath());
    }

    @Test
    void nonPositiveLimitReturnsEmpty(@TempDir Path dir) {
        BackupHistoryStore store = new JsonlBackupHistoryStore(dir);
        store.append(record("1", "2026-12-12T00:00:01", "/b1", null));

        assertTrue(store.list(0).isEmpty(), "limit=0 必须返回空列表");
        assertTrue(store.list(-1).isEmpty(), "limit<0 必须返回空列表");
    }

    @Test
    void corruptedLineIsSkipped(@TempDir Path dir) throws Exception {
        BackupHistoryStore store = new JsonlBackupHistoryStore(dir);
        store.append(record("1", "2026-12-12T00:00:01", "/b1", null));
        Files.writeString(dir.resolve(JsonlBackupHistoryStore.HISTORY_FILE_NAME),
                "not-a-json-line\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        List<BackupHistoryRecord> records = store.list(10);
        assertEquals(1, records.size(), "坏行必须跳过，保留合法记录");
        assertEquals("1", records.get(0).id());
    }

    @Test
    void blankFieldsBecomeNullAndEmptyStoreIsEmpty(@TempDir Path dir) {
        BackupHistoryStore store = new JsonlBackupHistoryStore(dir);
        assertTrue(store.list(10).isEmpty(), "文件不存在时必须返回空列表");

        store.append(record("1", "2026-12-12T00:00:01", " ", " "));
        BackupHistoryRecord saved = store.list(1).get(0);
        assertNull(saved.backupPath(), "空白路径必须归一为 null");
        assertNull(saved.errorMessage(), "空白错误信息必须归一为 null");
    }
}
