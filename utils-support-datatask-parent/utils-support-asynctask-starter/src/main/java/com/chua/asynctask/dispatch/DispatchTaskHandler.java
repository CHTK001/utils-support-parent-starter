package com.chua.asynctask.dispatch;

import com.chua.asynctask.runtime.TaskContext;
import com.chua.asynctask.spi.TaskHandler;
import com.chua.asynctask.spi.TaskResult;
import com.chua.common.support.lang.json.Json;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * {@code dispatch} 任务类型：把任务交给任务分发框架（本机或远端工作端）执行。
 *
 * <p>参数是 {@link TaskDispatchRequest} 的 JSON 形式，例如：</p>
 *
 * <pre>{@code
 * {
 *   "taskType": "image.generate",
 *   "payload": "{\"prompt\":\"...\"}",
 *   "targetNodeId": "node-2",
 *   "timeoutMs": 30000,
 *   "waitTimeoutMs": 60000
 * }
 * }</pre>
 *
 * <p>语义：只负责「派发 + 等待 + 回传」，不实现工作端业务；没有可用节点时失败并
 * 给出可读原因。取消会尽力传递到分发框架。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public final class DispatchTaskHandler implements TaskHandler {

    /**
     * 处理器名（任务类型）
     */
    public static final String NAME = "dispatch";

    /**
     * 轮询间隔（毫秒）
     */
    private static final long POLL_INTERVAL_MS = 200L;

    /**
     * 派发客户端
     */
    private final TaskDispatchClient dispatchClient;

    /**
     * 构造。
     *
     * @param dispatchClient 派发客户端
     */
    public DispatchTaskHandler(TaskDispatchClient dispatchClient) {
        if (dispatchClient == null) {
            throw new IllegalArgumentException("dispatchClient 不能为空");
        }
        this.dispatchClient = dispatchClient;
    }

    /**
     * 处理器名。
     *
     * @return {@value #NAME}
     */
    @Override
    public String name() {
        return NAME;
    }

    /**
     * 执行派发。
     *
     * @param context 任务上下文
     * @return 执行结果
     * @throws Exception 参数非法或等待被中断
     */
    @Override
    public TaskResult execute(TaskContext context) throws Exception {
        TaskDispatchRequest request;
        try {
            request = TaskDispatchRequest.fromJson(context.param());
        } catch (RuntimeException error) {
            return TaskResult.failed("派发参数非法: " + error.getMessage());
        }
        // asynctask 侧幂等键优先透传给工作端；派发请求自带幂等键时保留（显式优先）。
        if (request.idempotencyKey() == null && context.spec().idempotencyKey() != null) {
            request = new TaskDispatchRequest(request.taskType(), request.payload(), request.tags(),
                    request.timeoutMs(), request.maxRetries(), request.priority(), request.strategy(),
                    request.remote(), request.targetNodeId(), request.traceId(),
                    context.spec().idempotencyKey(), request.waitTimeoutMs(),
                    request.sourceNodeId(), request.sourceUrl());
        }
        String taskId;
        try {
            taskId = dispatchClient.submit(request);
        } catch (RuntimeException error) {
            return TaskResult.failed("派发失败: " + error.getMessage());
        }
        context.progress(1, "dispatched");
        long deadline = System.currentTimeMillis() + request.waitTimeoutMs();
        while (true) {
            context.throwIfCancelled();
            TaskDispatchResult result = dispatchClient.status(taskId);
            if (result != null && result.terminal()) {
                return toTaskResult(result);
            }
            if (System.currentTimeMillis() >= deadline) {
                dispatchClient.cancel(taskId);
                return TaskResult.failed("派发任务等待超时: " + taskId);
            }
            TimeUnit.MILLISECONDS.sleep(POLL_INTERVAL_MS);
        }
    }

    /**
     * 把派发结果映射成异步任务的执行结果。
     *
     * @param result 派发结果
     * @return 执行结果
     */
    private TaskResult toTaskResult(TaskDispatchResult result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", result.taskId());
        payload.put("status", result.status());
        payload.put("success", result.success());
        payload.put("data", result.data());
        payload.put("workerNodeId", result.workerNodeId());
        payload.put("durationMs", result.durationMs());
        String text = Json.toJson(payload);
        if (result.success()) {
            return TaskResult.ok("派发任务成功: " + result.status(), text);
        }
        String message = result.errorMessage() == null || result.errorMessage().isBlank()
                ? "派发任务失败: " + result.status()
                : "派发任务失败: " + result.errorMessage();
        return new TaskResult(false, message, text);
    }
}
