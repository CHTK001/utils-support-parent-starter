package com.chua.common.support.taskdistribution.journal;

import java.util.List;

/**
 * 待写回结果流水（执行节点本地持久化）。
 *
 * <p>持久化是内部属性：默认内存实现，{@code store-type=file} 时落本地目录，
 * 派发节点掉线后重试写回，写回成功后删除对应条目。实现需线程安全。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface ResultJournal extends AutoCloseable {

    /**
     * 新增或覆盖一条待写回记录。
     *
     * @param envelope 记录
     */
    void save(ResultEnvelope envelope);

    /**
     * 删除一条记录（写回成功后调用）。
     *
     * @param taskId 任务标识
     */
    void remove(String taskId);

    /**
     * 列出所有待写回记录。
     *
     * @return 记录列表（按 nextAttemptAt 升序）
     */
    List<ResultEnvelope> list();

    /**
     * 当前待写回数量。
     *
     * @return 数量
     */
    int size();

    /**
     * 清空。
     */
    void clear();

    @Override
    default void close() {
    }
}
