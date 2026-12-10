package com.chua.asynctask.runtime;

import com.chua.asynctask.TaskRef;
import com.chua.asynctask.event.TaskEvent;
import com.chua.asynctask.event.TaskEventType;
import com.chua.asynctask.exception.TaskCancelledException;
import com.chua.asynctask.spi.TaskResult;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 任务上下文：一个任务（含其全部重播轮次）只有这一份实例。
 *
 * <p><b>必须是链上的数据，不能放 ThreadLocal</b>：执行发生在虚拟线程上，线程会切换，
 * ThreadLocal 会读到别的任务的上下文。过滤器、处理器、监听器拿到的都是同一个引用。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public final class TaskContext {

    /**
     * 进度帧最小间隔（毫秒），避免高频进度把推送打满
     */
    private static final long PROGRESS_MIN_INTERVAL_MS = 250L;

    /**
     * 任务
     */
    private final Task task;

    /**
     * 事件出口
     */
    private final Consumer<TaskEvent> events;

    /**
     * 取消令牌
     */
    private final TaskCancellation cancellation;

    /**
     * 后续任务提交口
     */
    private final Function<TaskSpec, TaskRef> submitter;

    /**
     * 过滤器之间传递数据的属性表
     */
    private final Map<String, Object> attributes = new ConcurrentHashMap<>();

    /**
     * 最近一次进度输出时间
     */
    private volatile long lastProgressAt;

    /**
     * 最近一次进度百分比
     */
    private volatile int percent;

    /**
     * 最近一次阶段
     */
    private volatile String phase;

    /**
     * 构造。
     *
     * @param task         任务
     * @param events       事件出口
     * @param cancellation 取消令牌
     * @param submitter    后续任务提交口
     */
    public TaskContext(Task task, Consumer<TaskEvent> events, TaskCancellation cancellation,
                       Function<TaskSpec, TaskRef> submitter) {
        this.task = task;
        this.events = events;
        this.cancellation = cancellation;
        this.submitter = submitter;
    }

    /**
     * 任务标识。
     *
     * @return 标识
     */
    public String taskId() {
        return task.taskId();
    }

    /**
     * 链路标识。
     *
     * @return 标识
     */
    public String taskTraceId() {
        return task.taskTraceId();
    }

    /**
     * 父任务标识。
     *
     * @return 标识，可为空
     */
    public String parentTaskId() {
        return task.parentTaskId();
    }

    /**
     * 规格。
     *
     * @return 规格
     */
    public TaskSpec spec() {
        return task.spec();
    }

    /**
     * 当前轮次。
     *
     * @return 轮次（从 1 开始）
     */
    public int attempt() {
        return task.attempt();
    }

    /**
     * 当前状态。
     *
     * @return 状态
     */
    public TaskState state() {
        return task.state();
    }

    /**
     * 链深。
     *
     * @return 深度
     */
    public int depth() {
        return task.depth();
    }

    /**
     * 业务参数。
     *
     * @return 参数原文
     */
    public String param() {
        return task.spec().param();
    }

    /**
     * 只读属性表。
     *
     * @return 属性表
     */
    public Map<String, Object> attributes() {
        return attributes;
    }

    /**
     * 读属性。
     *
     * @param key 键
     * @param <T> 类型
     * @return 值，不存在返回 null
     */
    @SuppressWarnings("unchecked")
    public <T> T attribute(String key) {
        return (T) attributes.get(key);
    }

    /**
     * 写属性。
     *
     * @param key   键
     * @param value 值
     */
    public void attribute(String key, Object value) {
        if (key == null) {
            return;
        }
        if (value == null) {
            attributes.remove(key);
        } else {
            attributes.put(key, value);
        }
    }

    /**
     * 上报进度（带节流）。
     *
     * @param value 百分比 0~100
     * @param name  阶段名
     */
    public void progress(int value, String name) {
        reportProgress(value, name, null, false);
    }

    /**
     * 上报进度（强制发送，不受节流限制）。
     *
     * @param value   百分比 0~100
     * @param name    阶段名
     * @param message 说明
     */
    public void progress(int value, String name, String message) {
        reportProgress(value, name, message, true);
    }

    /**
     * 输出一行执行日志。
     *
     * @param line 日志行
     */
    public void log(String line) {
        events.accept(new TaskEvent(task.taskId(), task.taskTraceId(), TaskEventType.LOG, task.state(),
                task.attempt(), percent, phase, line, System.currentTimeMillis(), 0L));
    }

    /**
     * 是否被取消。
     *
     * @return 已取消返回 true
     */
    public boolean isCancelled() {
        return cancellation.isCancelled();
    }

    /**
     * 已取消则抛出，供处理器协作式退出。
     */
    public void throwIfCancelled() {
        if (cancellation.isCancelled()) {
            throw new TaskCancelledException("任务已取消: " + task.taskId());
        }
    }

    /**
     * 请求取消当前任务。
     */
    public void cancel() {
        cancellation.cancel();
    }

    /**
     * 当前结果。
     *
     * @return 结果，未设置为 null
     */
    public TaskResult result() {
        return task.result();
    }

    /**
     * 设置结果（过滤器可改写）。
     *
     * @param value 结果
     */
    public void result(TaskResult value) {
        task.result(value);
    }

    /**
     * 派生下一个任务（继承链路与父任务，链深 +1）。
     *
     * @param spec 下一个任务规格
     * @return 受理回执
     */
    public TaskRef next(TaskSpec spec) {
        TaskSpec child = TaskSpec.builder(spec.handlerName())
                .inlineHandler(spec.inlineHandler())
                .script(spec.script())
                .taskId(spec.taskId())
                .param(spec.param())
                .delay(spec.delay())
                .timeout(spec.timeout())
                .coolDown(spec.coolDown())
                .coolDownScope(spec.coolDownScope())
                .exclusiveKey(spec.exclusiveKey())
                .onConflict(spec.onConflict())
                .handlerConcurrency(spec.handlerConcurrency())
                .idempotencyKey(spec.idempotencyKey())
                .nextTaskId(spec.nextTaskId())
                .replay(spec.replay())
                .replayOnFailure(spec.replayOnFailure())
                .taskTraceId(task.taskTraceId())
                .parentTaskId(task.taskId())
                .pipelineId(spec.pipelineId())
                .maxDepth(spec.maxDepth())
                .tags(spec.tags())
                .build();
        return submitter.apply(child);
    }

    /**
     * 上报进度。
     *
     * @param value   百分比
     * @param name    阶段
     * @param message 说明
     * @param force   是否绕过节流
     */
    private void reportProgress(int value, String name, String message, boolean force) {
        int bounded = Math.max(0, Math.min(100, value));
        long now = System.currentTimeMillis();
        if (!force && now - lastProgressAt < PROGRESS_MIN_INTERVAL_MS && bounded != 100) {
            return;
        }
        lastProgressAt = now;
        percent = bounded;
        phase = name;
        events.accept(new TaskEvent(task.taskId(), task.taskTraceId(), TaskEventType.PROGRESS, task.state(),
                task.attempt(), bounded, name, message, now, 0L));
    }
}
