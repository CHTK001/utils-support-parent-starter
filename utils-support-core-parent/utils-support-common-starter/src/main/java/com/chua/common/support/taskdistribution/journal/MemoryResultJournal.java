package com.chua.common.support.taskdistribution.journal;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存实现：进程内重试，不跨重启（{@code store-type=memory} 时使用）。
 *
 * @author CH
 * @since 4.0.0.51
 */
public class MemoryResultJournal implements ResultJournal {

    /**
     * 待写回记录：任务标识 → 记录
     */
    private final Map<String, ResultEnvelope> pending = new ConcurrentHashMap<>();

    @Override
    public void save(ResultEnvelope envelope) {
        pending.put(envelope.taskId(), envelope);
    }

    @Override
    public void remove(String taskId) {
        if (taskId != null) {
            pending.remove(taskId);
        }
    }

    @Override
    public List<ResultEnvelope> list() {
        return pending.values().stream()
                .sorted(Comparator.comparingLong(ResultEnvelope::nextAttemptAt))
                .toList();
    }

    @Override
    public int size() {
        return pending.size();
    }

    @Override
    public void clear() {
        pending.clear();
    }
}
