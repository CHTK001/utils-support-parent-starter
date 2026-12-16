package com.chua.asynctask.dispatch;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.taskdistribution.dispatcher.DispatcherListener;
import com.chua.common.support.taskdistribution.journal.ResultWriteBack;
import com.chua.common.support.taskdistribution.manager.TaskManager;
import com.chua.common.support.taskdistribution.spi.TaskExecutor;
import com.chua.common.support.taskdistribution.spi.TaskExecutorRegistry;
import com.chua.common.support.taskdistribution.task.Task;
import com.chua.common.support.taskdistribution.task.TaskResult;
import com.chua.common.support.taskdistribution.task.TaskStatus;
import lombok.extern.slf4j.Slf4j;

/**
 * 派发消费桥：把派发器取出的任务交给对应 {@link TaskExecutor} 执行并回传结果。
 *
 * <p>这是任务分发框架「发布端 → 工作端」的真正接线点；缺了它，
 * {@code DispatcherProvider.receive(task)} 只会出队后丢弃，任务永远停在 PENDING。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
@Slf4j
public final class TaskExecutorDispatcherListener implements DispatcherListener {

    /**
     * 任务管理器
     */
    private final TaskManager taskManager;

    /**
     * 执行器注册中心
     */
    private final TaskExecutorRegistry executorRegistry;

    /**
     * 执行节点标识
     */
    private final String nodeId;

    /**
     * 结果写回器（远端派发的任务完成后写回派发节点；本机派发为 null）
     */
    private final ResultWriteBack writeBack;

    /**
     * 构造（本机派发，无写回）。
     *
     * @param taskManager      任务管理器
     * @param executorRegistry 执行器注册中心
     * @param nodeId           执行节点标识
     */
    public TaskExecutorDispatcherListener(TaskManager taskManager, TaskExecutorRegistry executorRegistry, String nodeId) {
        this(taskManager, executorRegistry, nodeId, null);
    }

    /**
     * 构造。
     *
     * @param taskManager      任务管理器
     * @param executorRegistry 执行器注册中心
     * @param nodeId           执行节点标识
     * @param writeBack        结果写回器，可为 null
     */
    public TaskExecutorDispatcherListener(TaskManager taskManager, TaskExecutorRegistry executorRegistry,
                                          String nodeId, ResultWriteBack writeBack) {
        this.taskManager = taskManager;
        this.executorRegistry = executorRegistry;
        this.writeBack = writeBack;
        this.nodeId = nodeId == null || nodeId.isBlank() ? "local" : nodeId;
    }

    /**
     * 执行任务。
     *
     * @param task 任务
     */
    @Override
    @SuppressWarnings("unchecked")
    public void onTask(Task<?> task) {
        if (task == null || task.getTaskId() == null) {
            return;
        }
        TaskExecutor<Object> executor = (TaskExecutor<Object>) executorRegistry.findExecutor(task);
        if (executor == null) {
            TaskResult<Object> missing = TaskResult.failure(task.getTaskId(),
                    "未找到任务执行器: " + task.getTaskType(), nodeId);
            taskManager.handleResult(missing);
            writeBackIfNeeded(task, missing);
            return;
        }
        taskManager.updateStatus(task.getTaskId(), TaskStatus.RUNNING);
        long startedAt = System.currentTimeMillis();
        try {
            TaskResult<Object> result = executor.execute((Task<Object>) task);
            if (result == null) {
                result = TaskResult.failure(task.getTaskId(), "执行器未返回结果", nodeId);
            }
            if (result.getTaskId() == null) {
                result.setTaskId(task.getTaskId());
            }
            if (result.getWorkerNodeId() == null) {
                result.setWorkerNodeId(nodeId);
            }
            if (result.getDurationMs() <= 0) {
                result.setDurationMs(System.currentTimeMillis() - startedAt);
            }
            taskManager.handleResult(result);
            writeBackIfNeeded(task, result);
        } catch (Throwable error) {
            log.warn("任务执行异常 taskId={} type={}", task.getTaskId(), task.getTaskType(), error);
            TaskResult<Object> failure = TaskResult.failure(task.getTaskId(),
                    error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage(), nodeId);
            failure.setDurationMs(System.currentTimeMillis() - startedAt);
            taskManager.handleResult(failure);
            writeBackIfNeeded(task, failure);
        }
    }

    /**
     * 远端派发的任务：执行完把结果登记到本地待写回流水，由 {@link ResultWriteBack} 重试写回派发节点。
     *
     * <p>本机派发的任务没有 {@code sourceUrl}，不需要写回。</p>
     *
     * @param task   任务
     * @param result 结果
     */
    private void writeBackIfNeeded(Task<?> task, TaskResult<?> result) {
        if (writeBack == null || task == null) {
            return;
        }
        String sourceUrl = task.getSourceUrl();
        if (sourceUrl == null || sourceUrl.isBlank()) {
            return;
        }
        try {
            writeBack.enqueue(task.getTaskId(), task.getSourceNodeId(), sourceUrl, Json.toJson(result));
        } catch (RuntimeException error) {
            log.warn("登记结果写回失败 taskId={}: {}", task.getTaskId(), error.getMessage());
        }
    }

    /**
     * 回传结果（远端结果经派发器进入时使用）。
     *
     * @param result 结果
     */
    @Override
    public void onResult(TaskResult<?> result) {
        taskManager.handleResult(result);
    }
}
