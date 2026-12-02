package com.chua.common.support.concurrent.dispatcher.message;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 内存死信存储（默认实现）。
 * <p>
 * 有界：超过 {@code capacity} 时淘汰最旧的记录，避免无界增长拖垮进程。
 * 进程重启即丢，适合单机查看与重放；需要跨重启保留时替换为持久化实现。
 * </p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public class InMemoryDeadLetterStore implements DeadLetterStore {

    /**
     * 默认容量。
     */
    public static final int DEFAULT_CAPACITY = 10_000;

    private final int capacity;

    private final Map<String, DeadLetterRecord> records = new ConcurrentHashMap<>();

    private final ConcurrentLinkedQueue<String> order = new ConcurrentLinkedQueue<>();

    private final AtomicInteger size = new AtomicInteger();

    /**
     * 使用默认容量。
     */
    public InMemoryDeadLetterStore() {
        this(DEFAULT_CAPACITY);
    }

    /**
     * 指定容量。
     *
     * @param capacity 最大条数，小于 1 按 1 处理
     */
    public InMemoryDeadLetterStore(int capacity) {
        this.capacity = Math.max(1, capacity);
    }

    @Override
    public void save(DeadLetterRecord record) {
        if (record == null || record.id() == null) {
            return;
        }
        if (records.putIfAbsent(record.id(), record) == null) {
            order.add(record.id());
            size.incrementAndGet();
            evictIfNeeded();
        }
    }

    @Override
    public List<DeadLetterRecord> list(int offset, int limit) {
        int start = Math.max(0, offset);
        int max = Math.max(1, limit);
        List<DeadLetterRecord> result = new ArrayList<>(Math.min(max, 256));
        int index = 0;
        for (String id : order) {
            if (index++ < start) {
                continue;
            }
            DeadLetterRecord record = records.get(id);
            if (record != null) {
                result.add(record);
                if (result.size() >= max) {
                    break;
                }
            }
        }
        return result;
    }

    @Override
    public DeadLetterRecord find(String id) {
        return id == null ? null : records.get(id);
    }

    @Override
    public boolean remove(String id) {
        if (id == null) {
            return false;
        }
        DeadLetterRecord removed = records.remove(id);
        if (removed == null) {
            return false;
        }
        order.remove(id);
        size.decrementAndGet();
        return true;
    }

    @Override
    public void clear() {
        records.clear();
        order.clear();
        size.set(0);
    }

    @Override
    public int count() {
        return size.get();
    }

    /**
     * 超出容量时淘汰最旧记录。
     */
    private void evictIfNeeded() {
        while (size.get() > capacity) {
            String oldest = order.poll();
            if (oldest == null) {
                return;
            }
            if (records.remove(oldest) != null) {
                size.decrementAndGet();
            }
        }
    }
}
