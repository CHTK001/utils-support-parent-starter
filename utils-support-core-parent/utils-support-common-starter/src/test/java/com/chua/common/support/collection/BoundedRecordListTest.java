package com.chua.common.support.collection;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BoundedRecordList} 定长记录窗口门户测试。
 *
 * <p>覆盖容量上限、最旧淘汰顺序、null 忽略、尾部取数与不可变快照，
 * 以及并发追加下「容量不被突破、快照可安全遍历」的业务结论。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class BoundedRecordListTest {

    @Test
    void evictsEldestWhenCapacityReached() {
        BoundedRecordList<String> history = new BoundedRecordList<>(3);
        assertNull(history.add("a"));
        assertNull(history.add("b"));
        assertNull(history.add("c"));

        assertEquals("a", history.add("d"));
        assertEquals(3, history.size());
        assertEquals(3, history.capacity());
        assertEquals(List.of("b", "c", "d"), history.snapshot());
        assertEquals("b", history.add("e"));
        assertEquals(List.of("c", "d", "e"), history.snapshot());
    }

    @Test
    void nullRecordIsIgnoredAndDoesNotEvict() {
        BoundedRecordList<String> history = new BoundedRecordList<>(2);
        history.add("a");
        history.add("b");

        assertNull(history.add(null));
        assertEquals(2, history.size());
        assertEquals(List.of("a", "b"), history.snapshot());
    }

    @Test
    void tailReturnsLastRecordsAsImmutableSnapshot() {
        BoundedRecordList<Integer> history = new BoundedRecordList<>(5);
        for (int i = 1; i <= 5; i++) {
            history.add(i);
        }

        assertEquals(List.of(4, 5), history.tail(2));
        assertEquals(List.of(1, 2, 3, 4, 5), history.tail(99));
        assertEquals(List.of(), history.tail(0));
        assertEquals(List.of(), new BoundedRecordList<Integer>(5).tail(3));

        List<Integer> tail = history.tail(2);
        assertThrows(UnsupportedOperationException.class, () -> tail.add(6));
        List<Integer> snapshot = history.snapshot();
        assertThrows(UnsupportedOperationException.class, () -> snapshot.add(6));

        history.add(6);
        assertEquals(List.of(4, 5), tail, "旧快照不随后续追加变化");
        assertEquals(List.of(2, 3, 4, 5, 6), history.snapshot());
    }

    @Test
    void rejectsNonPositiveCapacity() {
        assertThrows(IllegalArgumentException.class, () -> new BoundedRecordList<String>(0));
        assertThrows(IllegalArgumentException.class, () -> new BoundedRecordList<String>(-1));
    }

    @Test
    void concurrentAddsNeverExceedCapacityAndSnapshotStaysIterable() throws Exception {
        int capacity = 100;
        int threads = 8;
        int perThread = 200;
        BoundedRecordList<Integer> history = new BoundedRecordList<>(capacity);
        Set<Integer> added = ConcurrentHashMap.newKeySet();
        AtomicInteger remaining = new AtomicInteger(threads * perThread);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch start = new CountDownLatch(1);

        ThreadPoolExecutor pool = new ThreadPoolExecutor(threads, threads, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>());
        try {
            for (int t = 0; t < threads; t++) {
                int base = t * perThread;
                pool.execute(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < perThread; i++) {
                            int record = base + i;
                            added.add(record);
                            history.add(record);
                            // 并发遍历快照：不允许 ConcurrentModificationException
                            for (Integer ignored : history.snapshot()) {
                                assertTrue(ignored != null);
                            }
                            remaining.decrementAndGet();
                        }
                    } catch (Throwable e) {
                        failure.set(e);
                    }
                });
            }
            start.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS), "并发追加未在 30 秒内完成");
        } finally {
            pool.shutdownNow();
        }

        assertNull(failure.get(), "并发追加抛异常: " + failure.get());
        assertEquals(0, remaining.get());
        assertEquals(capacity, history.size(), "容量上限不得被突破");
        List<Integer> snapshot = history.snapshot();
        assertEquals(capacity, snapshot.size());
        assertTrue(added.containsAll(snapshot), "快照里不得出现未追加过的记录");
    }
}
