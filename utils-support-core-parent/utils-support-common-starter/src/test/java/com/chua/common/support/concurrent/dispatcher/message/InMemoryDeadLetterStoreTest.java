package com.chua.common.support.concurrent.dispatcher.message;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 内存死信存储的排序、容量与并发一致性回归。
 */
class InMemoryDeadLetterStoreTest {

    /** 验证分页按进入顺序倒序，且淘汰最早进入的记录。 */
    @Test
    void listsNewestFirstAndEvictsOldest() {
        InMemoryDeadLetterStore store = new InMemoryDeadLetterStore(3);
        for (int i = 0; i < 4; i++) {
            store.save(record("id-" + i));
        }
        assertNull(store.find("id-0"));
        assertEquals(3, store.count());
        assertEquals(List.of("id-3", "id-2", "id-1"), ids(store));
        assertEquals(List.of("id-2"), store.list(1, 1).stream().map(DeadLetterRecord::id).toList());
        assertTrue(store.list(3, 1).isEmpty());
    }

    /** 验证重复保存不替换或重排原有记录。 */
    @Test
    void duplicateDoesNotReplaceOrReorderRecord() {
        InMemoryDeadLetterStore store = new InMemoryDeadLetterStore(2);
        DeadLetterRecord original = record("first");
        store.save(original);
        store.save(record("second"));
        store.save(record("first"));
        assertSame(original, store.find("first"));
        assertEquals(List.of("second", "first"), ids(store));
        store.save(record("third"));
        assertNull(store.find("first"));
        assertEquals(List.of("third", "second"), ids(store));
    }

    /** 验证空标识、重复删除和最小容量保持原契约。 */
    @Test
    void handlesInvalidInputsAndMinimumCapacity() {
        InMemoryDeadLetterStore store = new InMemoryDeadLetterStore(0);
        store.save(null);
        store.save(record(null));
        assertEquals(0, store.count());
        assertNull(store.find(null));
        assertFalse(store.remove(null));
        store.save(record("first"));
        store.save(record("second"));
        assertEquals(List.of("second"), ids(store));
        assertEquals(1, store.list(-1, 0).size());
        assertTrue(store.remove("second"));
        assertFalse(store.remove("second"));
        assertEquals(0, store.count());
    }

    /** 验证清空、保存与删除竞争后，分页、查询和计数保持一致。 */
    @Test
    void concurrentClearSaveAndRemoveKeepConsistentState() throws Exception {
        InMemoryDeadLetterStore store = new InMemoryDeadLetterStore(64);
        CyclicBarrier phase = new CyclicBarrier(3);
        try (var executor = new java.util.concurrent.ThreadPoolExecutor(
                2, 2, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>())) {
            Future<?> writer = executor.submit(() -> {
                for (int i = 0; i < 2000; i++) {
                    await(phase);
                    store.save(record("id-" + i));
                    await(phase);
                    await(phase);
                }
            });
            Future<?> cleaner = executor.submit(() -> {
                for (int i = 0; i < 2000; i++) {
                    await(phase);
                    if (i % 2 == 0) {
                        store.clear();
                    } else {
                        store.remove("id-" + i);
                    }
                    await(phase);
                    await(phase);
                }
            });
            try {
                for (int i = 0; i < 2000; i++) {
                    await(phase);
                    await(phase);
                    List<DeadLetterRecord> snapshot = store.list(0, 100);
                    assertEquals(snapshot.size(), store.count(), "round " + i);
                    assertEquals(snapshot.size(), snapshot.stream().map(DeadLetterRecord::id).distinct().count());
                    assertTrue(snapshot.size() <= 64);
                    for (DeadLetterRecord record : snapshot) {
                        assertSame(record, store.find(record.id()));
                    }
                    await(phase);
                }
                writer.get(10, TimeUnit.SECONDS);
                cleaner.get(10, TimeUnit.SECONDS);
            } finally {
                writer.cancel(true);
                cleaner.cancel(true);
            }
        }
    }

    /**
     * 在有界时间内等待并发测试阶段。
     * @param barrier 阶段屏障
     */
    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("Concurrent test phase failed", e);
        }
    }

    /**
     * 构造真实死信记录。
     * @param id 记录标识
     * @return 记录
     */
    private static DeadLetterRecord record(String id) {
        return new DeadLetterRecord(id, "dlq:orders", "orders", new byte[]{1}, Map.of(),
                3, "failed", LocalDateTime.now(), "memory");
    }

    /**
     * 读取完整存储顺序。
     * @param store 被测存储
     * @return 标识列表
     */
    private static List<String> ids(InMemoryDeadLetterStore store) {
        return store.list(0, 100).stream().map(DeadLetterRecord::id).toList();
    }
}
