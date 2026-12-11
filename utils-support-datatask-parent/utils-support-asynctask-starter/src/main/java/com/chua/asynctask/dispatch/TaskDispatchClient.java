package com.chua.asynctask.dispatch;

import java.util.concurrent.TimeUnit;

/**
 * 派发客户端：把一次任务交给任务分发框架，并按需等待结果。
 *
 * <p>实现分为本机（{@link LocalTaskDispatchClient}）与远端（{@link HttpTaskDispatchClient}），
 * 上层（{@code dispatch} 任务类型、job 适配）只依赖本契约。</p>
 *
 * <p>语义：{@link #submit} 返回即受理，不代表执行完成；结果用 {@link #status}
 * 或 {@link #await} 读取。{@link #await} 超时只表示「没等到」，不发取消，调用方可自行
 * {@link #cancel}。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public interface TaskDispatchClient extends AutoCloseable {

    /**
     * 提交任务（受理即返回）。
     *
     * @param request 派发请求
     * @return 任务标识
     * @throws IllegalStateException 没有可用工作端或传输失败
     */
    String submit(TaskDispatchRequest request);

    /**
     * 查询任务状态快照。
     *
     * @param taskId 任务标识
     * @return 快照；未知任务返回 {@link TaskDispatchResult#unknown(String)}
     */
    TaskDispatchResult status(String taskId);

    /**
     * 轮询等待终态。
     *
     * @param taskId    任务标识
     * @param timeoutMs 等待上限（毫秒），<=0 表示只查一次
     * @return 终态快照；超时返回 {@link TaskDispatchResult#timeout(String, String)}
     */
    default TaskDispatchResult await(String taskId, long timeoutMs) {
        if (taskId == null || taskId.isBlank()) {
            return TaskDispatchResult.failed(null, "任务标识不能为空");
        }
        long deadline = timeoutMs > 0 ? System.currentTimeMillis() + timeoutMs : System.currentTimeMillis();
        do {
            TaskDispatchResult result = status(taskId);
            if (result != null && result.terminal()) {
                return result;
            }
            if (System.currentTimeMillis() >= deadline) {
                return result == null
                        ? TaskDispatchResult.timeout(taskId, "等待派发结果超时")
                        : new TaskDispatchResult(taskId, result.status(), true, false, result.data(),
                        "等待派发结果超时", result.workerNodeId(), result.durationMs());
            }
            try {
                TimeUnit.MILLISECONDS.sleep(50L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return TaskDispatchResult.failed(taskId, "等待派发结果被中断");
            }
        } while (true);
    }

    /**
     * 提交并等待结果。
     *
     * @param request 派发请求
     * @return 结果
     */
    default TaskDispatchResult dispatch(TaskDispatchRequest request) {
        String taskId;
        try {
            taskId = submit(request);
        } catch (RuntimeException error) {
            return TaskDispatchResult.failed(null, error.getMessage());
        }
        return await(taskId, request.waitTimeoutMs());
    }

    /**
     * 请求取消（尽力而为）。
     *
     * @param taskId 任务标识
     * @return 已受理返回 true
     */
    default boolean cancel(String taskId) {
        return false;
    }

    /**
     * 释放客户端资源。
     */
    @Override
    default void close() {
    }
}
