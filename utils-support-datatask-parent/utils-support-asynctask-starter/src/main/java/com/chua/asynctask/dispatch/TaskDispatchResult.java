package com.chua.asynctask.dispatch;

import com.chua.common.support.taskdistribution.task.TaskResult;
import com.chua.common.support.taskdistribution.task.TaskStatus;

/**
 * 派发结果（工作端执行结果的只读快照）。
 *
 * @param taskId      任务标识
 * @param status      状态名（{@link TaskStatus}）
 * @param terminal    是否终态
 * @param success     是否成功（仅终态且状态为 SUCCESS 时为 true）
 * @param data        结果数据（通常为 JSON 文本）
 * @param errorMessage 失败原因
 * @param workerNodeId 执行节点标识
 * @param durationMs  执行耗时（毫秒），未知为 0
 * @since 4.0.0.51
 * @author CH
 */
public record TaskDispatchResult(
        String taskId,
        String status,
        boolean terminal,
        boolean success,
        String data,
        String errorMessage,
        String workerNodeId,
        long durationMs) {

    /**
     * 未执行/等待中的快照。
     *
     * @param taskId 任务标识
     * @param status 状态
     * @return 结果
     */
    public static TaskDispatchResult waiting(String taskId, TaskStatus status) {
        TaskStatus actual = status == null ? TaskStatus.PENDING : status;
        return new TaskDispatchResult(taskId, actual.name(), false, false, null, null, null, 0L);
    }

    /**
     * 任务不存在或客户端不认识该任务。
     *
     * @param taskId 任务标识
     * @return 结果
     */
    public static TaskDispatchResult unknown(String taskId) {
        return new TaskDispatchResult(taskId, null, false, false, null, "任务不存在或尚未受理", null, 0L);
    }

    /**
     * 等待超时（不代表工作端已失败）。
     *
     * @param taskId  任务标识
     * @param message 说明
     * @return 结果
     */
    public static TaskDispatchResult timeout(String taskId, String message) {
        return new TaskDispatchResult(taskId, TaskStatus.TIMEOUT.name(), true, false, null,
                message == null ? "等待派发结果超时" : message, null, 0L);
    }

    /**
     * 客户端侧失败（未成功提交或传输异常）。
     *
     * @param taskId  任务标识，可为 null
     * @param message 原因
     * @return 结果
     */
    public static TaskDispatchResult failed(String taskId, String message) {
        return new TaskDispatchResult(taskId, TaskStatus.FAILED.name(), true, false, null, message, null, 0L);
    }

    /**
     * 由分发框架的执行结果构造。
     *
     * @param taskId      任务标识
     * @param status      任务状态
     * @param result      执行结果，可为 null
     * @param durationMs  执行耗时
     * @return 快照
     */
    public static TaskDispatchResult of(String taskId, TaskStatus status, TaskResult<?> result, long durationMs) {
        TaskStatus actual = status == null ? TaskStatus.PENDING : status;
        boolean terminal = actual == TaskStatus.SUCCESS || actual == TaskStatus.FAILED
                || actual == TaskStatus.TIMEOUT || actual == TaskStatus.CANCELLED;
        boolean success = terminal && actual == TaskStatus.SUCCESS;
        String data = result == null || result.getData() == null ? null : String.valueOf(result.getData());
        String error = result == null ? null : result.getErrorMessage();
        String worker = result == null ? null : result.getWorkerNodeId();
        long cost = durationMs > 0 ? durationMs : (result == null ? 0L : result.getDurationMs());
        return new TaskDispatchResult(taskId, actual.name(), terminal, success, data, error, worker, cost);
    }
}
