package com.chua.asynctask.dispatch;

import com.chua.common.support.taskdistribution.dispatcher.DispatcherProvider;
import com.chua.common.support.taskdistribution.manager.TaskManager;
import com.chua.common.support.taskdistribution.manager.TaskStateListener;
import com.chua.common.support.taskdistribution.task.Task;
import com.chua.common.support.taskdistribution.task.TaskIdGenerator;
import com.chua.common.support.taskdistribution.task.TaskResult;
import com.chua.common.support.taskdistribution.task.TaskStatus;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 本机派发客户端：任务提交到当前进程的任务分发框架执行。
 *
 * <p>工作端执行器由 {@link TaskExecutorDispatcherListener} 按
 * {@code TaskExecutor.taskType()} 选择；没有执行器时任务直接失败并回传原因，
 * 不静默丢弃。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public final class LocalTaskDispatchClient implements TaskDispatchClient {

    /**
     * 任务管理器
     */
    private final TaskManager taskManager;

    /**
     * 派发提供者
     */
    private final DispatcherProvider dispatcherProvider;

    /**
     * 本机节点标识
     */
    private final String nodeId;

    /**
     * 收到推送结果快照（回调端点与本机直查共用）。
     */
    private final ConcurrentMap<String, TaskDispatchResult> pushedResults = new ConcurrentHashMap<>();

    /**
     * 幂等键 → 已受理任务标识（发布端重试复用同键时直接返回，不重复建任务）。
     */
    private final ConcurrentMap<String, String> idempotentTaskIds = new ConcurrentHashMap<>();

    private final TaskStateListener completionListener = new TaskStateListener() {
        @Override
        public void onCompleted(TaskResult<?> result) {
            if (result == null || result.getTaskId() == null) {
                return;
            }
            pushedResults.put(result.getTaskId(),
                    TaskDispatchResult.of(result.getTaskId(),
                            result.isSuccess() ? TaskStatus.SUCCESS : TaskStatus.FAILED,
                            result, result.getDurationMs()));
        }
    };

    /**
     * 构造。
     *
     * @param taskManager        任务管理器
     * @param dispatcherProvider 派发提供者
     * @param nodeId             本机节点标识
     */
    public LocalTaskDispatchClient(TaskManager taskManager, DispatcherProvider dispatcherProvider, String nodeId) {
        this.taskManager = taskManager;
        this.dispatcherProvider = dispatcherProvider;
        this.nodeId = nodeId == null || nodeId.isBlank() ? "local" : nodeId;
        // 推送快照必须订阅真实完成事件（之前 null 回调导致 status() 只能发轮询）
        if (taskManager != null) {
            taskManager.addStateListener(completionListener);
        }
    }

    /**
     * 本机节点标识。
     *
     * @return 标识
     */
    public String nodeId() {
        return nodeId;
    }

    /**
     * 提交到本机派发器。
     *
     * @param request 派发请求
     * @return 任务标识
     */
    @Override
    public String submit(TaskDispatchRequest request) {
        String idempotencyKey = request.idempotencyKey();
        // 先查后建：同幂等键已有任务直接返回原 taskId（仍在受理/运行/已完成都算已受理），
        // 避免发布端超时重试重复建任务。键按「类型 + 幂等键」隔离，不同类型互不干扰。
        String scopeKey = idempotencyKey == null ? null : request.taskType() + ":" + idempotencyKey;
        if (scopeKey != null) {
            String existing = idempotentTaskIds.get(scopeKey);
            if (existing != null) {
                return existing;
            }
        }
        String taskId = TaskIdGenerator.generateId(nodeId);
        Task<String> task = Task.<String>builder()
                .taskId(taskId)
                .traceId(request.traceId() == null ? taskId : request.traceId())
                .taskType(request.taskType())
                .payload(request.payload())
                .tags(request.tags())
                .timeoutMs(request.timeoutMs())
                .maxRetries(request.maxRetries())
                .priority(request.priority())
                .sourceNodeId(request.sourceNodeId() == null ? nodeId : request.sourceNodeId())
                .sourceUrl(request.sourceUrl())
                .build();
        // 占位抢占：并发同键只有一个建任务，失败者读回胜者标识。
        if (scopeKey != null) {
            String winner = idempotentTaskIds.putIfAbsent(scopeKey, taskId);
            if (winner != null) {
                return winner;
            }
        }
        try {
            taskManager.addTask(task, new com.chua.common.support.taskdistribution.task.TaskCallback() {
                @Override
                public void onResult(com.chua.common.support.taskdistribution.task.TaskResult<?> result) {
                    if (result == null || result.getTaskId() == null) {
                        return;
                    }
                    pushedResults.put(result.getTaskId(),
                            TaskDispatchResult.of(result.getTaskId(),
                                    result.isSuccess() ? TaskStatus.SUCCESS : TaskStatus.FAILED,
                                    result, result.getDurationMs()));
                }
            });
            dispatcherProvider.receive(task);
        } catch (RuntimeException error) {
            // 建任务失败释放幂等占位，允许发布端按同键重试。
            if (scopeKey != null) {
                idempotentTaskIds.remove(scopeKey, taskId);
            }
            throw error;
        }
        return taskId;
    }

    /**
     * 查询本机任务状态。
     *
     * @param taskId 任务标识
     * @return 快照
     */
    @Override
    public TaskDispatchResult status(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            return TaskDispatchResult.unknown(taskId);
        }
        TaskDispatchResult pushed = pushedResults.get(taskId);
        if (pushed != null) {
            return pushed;
        }
        TaskStatus status = taskManager.getStatus(taskId);
        if (status == null) {
            return TaskDispatchResult.unknown(taskId);
        }
        TaskDispatchResult current = TaskDispatchResult.of(taskId, status, taskManager.getResult(taskId), 0L);
        if (current.terminal()) {
            pushedResults.put(taskId, current);
        }
        return current;
    }

    /**
     * 远端工作端回传结果时调用（HTTP 回调端点）。
     *
     * @param result 工作端结果
     */
    public void receiveResult(TaskDispatchResult result) {
        if (result == null || result.taskId() == null) {
            return;
        }
        pushedResults.put(result.taskId(), result);
    }

    /**
     * 取消本机任务。
     *
     * @param taskId 任务标识
     * @return 已受理返回 true
     */
    @Override
    public boolean cancel(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            return false;
        }
        dispatcherProvider.cancel(taskId);
        return taskManager.cancel(taskId);
    }
}
