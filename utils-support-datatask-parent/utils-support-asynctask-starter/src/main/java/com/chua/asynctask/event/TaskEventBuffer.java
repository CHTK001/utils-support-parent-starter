package com.chua.asynctask.event;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 任务事件环形缓冲：给 SSE 断线续传用。
 *
 * <p>每任务只保留最近 {@value #CAPACITY} 帧，够覆盖一次重连；不落库、不无限增长。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public final class TaskEventBuffer {

    /**
     * 每任务保留帧数
     */
    public static final int CAPACITY = 200;

    /**
     * 全局序号
     */
    private final AtomicLong sequence = new AtomicLong();

    /**
     * 任务 -> 事件队列
     */
    private final Map<String, Deque<TaskEvent>> frames = new ConcurrentHashMap<>();

    /**
     * 追加一帧并分配序号。
     *
     * @param event 事件
     * @return 带序号的事件
     */
    public TaskEvent append(TaskEvent event) {
        TaskEvent stamped = event.withSeq(sequence.incrementAndGet());
        if (event.taskId() == null) {
            return stamped;
        }
        Deque<TaskEvent> queue = frames.computeIfAbsent(event.taskId(),
                ignored -> new ArrayDeque<>(CAPACITY));
        synchronized (queue) {
            if (queue.size() >= CAPACITY) {
                queue.pollFirst();
            }
            queue.addLast(stamped);
        }
        return stamped;
    }

    /**
     * 取某任务在给定序号之后的帧（用于补发）。
     *
     * @param taskId 任务标识
     * @param after  上次收到的序号，-1 表示全量
     * @return 事件列表（旧→新）
     */
    public List<TaskEvent> since(String taskId, long after) {
        if (taskId == null) {
            return List.of();
        }
        Deque<TaskEvent> queue = frames.get(taskId);
        if (queue == null) {
            return List.of();
        }
        List<TaskEvent> matched = new ArrayList<>();
        synchronized (queue) {
            for (TaskEvent event : queue) {
                if (event.seq() > after) {
                    matched.add(event);
                }
            }
        }
        return matched;
    }

    /**
     * 当前全局序号。
     *
     * @return 序号
     */
    public long currentSeq() {
        return sequence.get();
    }

    /**
     * 清理某任务缓冲（任务淘汰时）。
     *
     * @param taskId 任务标识
     */
    public void drop(String taskId) {
        if (taskId != null) {
            frames.remove(taskId);
        }
    }
}
