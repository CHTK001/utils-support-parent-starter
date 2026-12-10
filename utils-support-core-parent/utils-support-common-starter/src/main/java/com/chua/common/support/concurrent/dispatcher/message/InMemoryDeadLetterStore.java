package com.chua.common.support.concurrent.dispatcher.message;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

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

    /** 最大记录数。 */
    private final int capacity;

    /** 按进入顺序保存记录，所有访问均由当前实例的监视器保护。 */
    private final LinkedHashMap<String, DeadLetterRecord> records = new LinkedHashMap<>();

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
    public synchronized void save(DeadLetterRecord record) {
        if (record == null || record.id() == null) {
            return;
        }
        if (records.putIfAbsent(record.id(), record) == null) {
            if (records.size() > capacity) {
                records.pollFirstEntry();
            }
        }
    }

    @Override
    public synchronized List<DeadLetterRecord> list(int offset, int limit) {
        int start = Math.max(0, offset);
        int max = Math.max(1, limit);
        List<DeadLetterRecord> result = new ArrayList<>(Math.min(max, 256));
        int index = 0;
        for (DeadLetterRecord record : records.reversed().values()) {
            if (index++ < start) {
                continue;
            }
            result.add(record);
            if (result.size() >= max) {
                break;
            }
        }
        return result;
    }

    @Override
    public synchronized DeadLetterRecord find(String id) {
        return id == null ? null : records.get(id);
    }

    @Override
    public synchronized boolean remove(String id) {
        if (id == null) {
            return false;
        }
        return records.remove(id) != null;
    }

    @Override
    public synchronized void clear() {
        records.clear();
    }

    @Override
    public synchronized int count() {
        return records.size();
    }
}
