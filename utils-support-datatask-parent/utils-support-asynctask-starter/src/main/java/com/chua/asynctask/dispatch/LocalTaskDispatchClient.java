package com.chua.asynctask.dispatch;

import com.chua.common.support.taskdistribution.dispatcher.DispatcherProvider;
import com.chua.common.support.taskdistribution.manager.TaskManager;
import com.chua.common.support.taskdistribution.task.Task;
import com.chua.common.support.taskdistribution.task.TaskIdGenerator;
import com.chua.common.support.taskdistribution.task.TaskStatus;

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
                .sourceNodeId(nodeId)
                .build();
        taskManager.addTask(task, null);
        dispatcherProvider.receive(task);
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
        TaskStatus status = taskManager.getStatus(taskId);
        if (status == null) {
            return TaskDispatchResult.unknown(taskId);
        }
        return TaskDispatchResult.of(taskId, status, taskManager.getResult(taskId), 0L);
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
