package com.chua.asynctask.store;

import com.chua.asynctask.runtime.TaskState;

import java.util.List;

/**
 * 任务台账存储（可选）。
 *
 * <p>引擎不强制持久化：不提供实现时，完成记录只在内存里按 {@code retainCompleted} 淘汰。
 * 提供实现后：受理即落、终态即更新、查询回落到台账，从而支持跨重启与跨节点查询。</p>
 *
 * <p>实现必须是「写不阻塞执行」的——{@link #save} 与 {@link #update} 跑在任务线程上，
 * 慢存储请自行异步化，不要在实现里做重活。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public interface TaskStore {

    /**
     * 受理时落库。
     *
     * @param snapshot 任务快照
     */
    void save(TaskSnapshot snapshot);

    /**
     * 状态变化时更新（终态必调）。
     *
     * @param snapshot 任务快照
     */
    void update(TaskSnapshot snapshot);

    /**
     * 按标识查询。
     *
     * @param taskId 任务标识
     * @return 快照，不存在返回 null
     */
    TaskSnapshot find(String taskId);

    /**
     * 按链路查询。
     *
     * @param taskTraceId 链路标识
     * @param limit       条数上限
     * @return 快照列表（新→旧）
     */
    List<TaskSnapshot> listByTrace(String taskTraceId, int limit);

    /**
     * 最近记录。
     *
     * @param state 状态过滤，空表示全部
     * @param limit 条数上限
     * @return 快照列表（新→旧）
     */
    List<TaskSnapshot> recent(TaskState state, int limit);

    /**
     * 启动恢复用：列出指定状态的记录。
     *
     * @param state 状态
     * @param limit 条数上限
     * @return 快照列表
     */
    List<TaskSnapshot> findByState(TaskState state, int limit);
}
