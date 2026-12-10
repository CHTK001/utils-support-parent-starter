package com.chua.asynctask.store;

import com.chua.asynctask.runtime.TaskState;

import java.util.List;
import java.util.Set;

/**
 * 任务台账快照（持久化载体）。
 *
 * <p>只放「查询与恢复需要」的字段；进度与日志不落库（高频写会把台账变成写放大热点）。</p>
 *
 * @param taskId       任务标识
 * @param taskTraceId  链路标识
 * @param parentTaskId 父任务标识
 * @param handler      处理器名
 * @param param        业务参数
 * @param state        状态
 * @param attempt      已完成轮次
 * @param replay       计划轮次
 * @param depth        链深
 * @param planAt       计划执行时刻（延迟任务用；立即执行为 0）
 * @param createdAt    受理时间
 * @param startAt      开始时间
 * @param finishAt     结束时间
 * @param costMs       耗时
 * @param error        失败原因
 * @param result       结果文本
 * @param nodeId       执行节点
 * @param ownerUserId  提交人
 * @param tags         标签
 * @since 4.0.0.51
 * @author CH
 */
public record TaskSnapshot(
        String taskId,
        String taskTraceId,
        String parentTaskId,
        String handler,
        String param,
        TaskState state,
        int attempt,
        int replay,
        int depth,
        long planAt,
        long createdAt,
        long startAt,
        long finishAt,
        long costMs,
        String error,
        String result,
        String nodeId,
        Long ownerUserId,
        Set<String> tags) {

    /**
     * 复制一份并改写状态（恢复流程用）。
     *
     * @param newState 新状态
     * @param newError 新原因
     * @param newFinishAt 新结束时刻
     * @return 新快照
     */
    public TaskSnapshot withState(TaskState newState, String newError, long newFinishAt) {
        return new TaskSnapshot(taskId, taskTraceId, parentTaskId, handler, param, newState, attempt, replay,
                depth, planAt, createdAt, startAt, newFinishAt <= 0 ? finishAt : newFinishAt, costMs,
                newError, result, nodeId, ownerUserId, tags);
    }
}
