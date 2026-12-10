package com.chua.asynctask.store;

import com.chua.asynctask.runtime.TaskState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存台账（默认实现，进程内有效）。
 *
 * <p>用于「不需要历史」的宿主；需要跨重启查询时换装配层的 MyBatis 实现。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public final class InMemoryTaskStore implements TaskStore {

    /**
     * 快照表
     */
    private final Map<String, TaskSnapshot> snapshots = new ConcurrentHashMap<>();

    /**
     * 容量上限（0 表示不限制）
     */
    private final int capacity;

    /**
     * 构造。
     *
     * @param capacity 容量上限，0 表示不限制
     */
    public InMemoryTaskStore(int capacity) {
        this.capacity = capacity;
    }

    /**
     * 默认构造（不限制容量）。
     */
    public InMemoryTaskStore() {
        this(0);
    }

    @Override
    public void save(TaskSnapshot snapshot) {
        if (snapshot == null || snapshot.taskId() == null) {
            return;
        }
        snapshots.put(snapshot.taskId(), snapshot);
        evict();
    }

    @Override
    public void update(TaskSnapshot snapshot) {
        save(snapshot);
    }

    @Override
    public TaskSnapshot find(String taskId) {
        return taskId == null ? null : snapshots.get(taskId);
    }

    @Override
    public List<TaskSnapshot> listByTrace(String taskTraceId, int limit) {
        if (taskTraceId == null) {
            return List.of();
        }
        List<TaskSnapshot> matched = new ArrayList<>();
        for (TaskSnapshot snapshot : snapshots.values()) {
            if (taskTraceId.equals(snapshot.taskTraceId())) {
                matched.add(snapshot);
            }
        }
        matched.sort(Comparator.comparingLong(TaskSnapshot::createdAt).reversed());
        return matched.size() <= limit ? matched : matched.subList(0, Math.max(limit, 0));
    }

    @Override
    public List<TaskSnapshot> recent(TaskState state, int limit) {
        List<TaskSnapshot> matched = new ArrayList<>();
        for (TaskSnapshot snapshot : snapshots.values()) {
            if (state == null || snapshot.state() == state) {
                matched.add(snapshot);
            }
        }
        matched.sort(Comparator.comparingLong(TaskSnapshot::createdAt).reversed());
        return matched.size() <= limit ? matched : matched.subList(0, Math.max(limit, 0));
    }

    @Override
    public List<TaskSnapshot> findByState(TaskState state, int limit) {
        return recent(state, limit);
    }

    /**
     * 超出容量时淘汰最旧的记录。
     */
    private void evict() {
        if (capacity <= 0 || snapshots.size() <= capacity) {
            return;
        }
        List<TaskSnapshot> all = new ArrayList<>(snapshots.values());
        all.sort(Comparator.comparingLong(TaskSnapshot::createdAt));
        int remove = snapshots.size() - capacity;
        for (int i = 0; i < remove && i < all.size(); i++) {
            snapshots.remove(all.get(i).taskId());
        }
    }
}
