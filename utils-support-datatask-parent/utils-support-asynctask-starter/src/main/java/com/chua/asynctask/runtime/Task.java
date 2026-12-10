package com.chua.asynctask.runtime;

import com.chua.asynctask.spi.TaskResult;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 任务运行态（一次提交对应一个实例）。
 *
 * <p>字段是可变的运行数据，状态的写入必须经 {@link TaskStateMachine}；终态只写一次。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public final class Task {

    /**
     * 任务标识
     */
    private final String taskId;

    /**
     * 链路标识
     */
    private final String taskTraceId;

    /**
     * 父任务标识
     */
    private final String parentTaskId;

    /**
     * 任务规格
     */
    private final TaskSpec spec;

    /**
     * 链深（根任务为 1）
     */
    private final int depth;

    /**
     * 受理时间
     */
    private final long createdAt = System.currentTimeMillis();

    /**
     * 当前状态
     */
    private final AtomicReference<TaskState> state = new AtomicReference<>(TaskState.CREATED);

    /**
     * 终态写入标记，保证只写一次
     */
    private final AtomicBoolean terminalWritten = new AtomicBoolean();

    /**
     * 终态闩锁（同步等待用）
     */
    private final CountDownLatch finished = new CountDownLatch(1);

    /**
     * 上下文
     */
    private volatile TaskContext context;

    /**
     * 结果
     */
    private volatile TaskResult result;

    /**
     * 失败原因
     */
    private volatile String error;

    /**
     * 当前轮次
     */
    private volatile int attempt;

    /**
     * 开始时间
     */
    private volatile long startAt;

    /**
     * 结束时间
     */
    private volatile long finishAt;

    /**
     * 构造。
     *
     * @param taskId       任务标识
     * @param taskTraceId  链路标识
     * @param parentTaskId 父任务标识
     * @param spec         规格
     * @param depth        链深
     */
    public Task(String taskId, String taskTraceId, String parentTaskId, TaskSpec spec, int depth) {
        this.taskId = taskId;
        this.taskTraceId = taskTraceId;
        this.parentTaskId = parentTaskId;
        this.spec = spec;
        this.depth = depth;
    }

    /**
     * 任务标识。
     *
     * @return 标识
     */
    public String taskId() {
        return taskId;
    }

    /**
     * 链路标识。
     *
     * @return 标识
     */
    public String taskTraceId() {
        return taskTraceId;
    }

    /**
     * 父任务标识。
     *
     * @return 标识，可为空
     */
    public String parentTaskId() {
        return parentTaskId;
    }

    /**
     * 规格。
     *
     * @return 规格
     */
    public TaskSpec spec() {
        return spec;
    }

    /**
     * 链深。
     *
     * @return 深度
     */
    public int depth() {
        return depth;
    }

    /**
     * 受理时间。
     *
     * @return 毫秒时间戳
     */
    public long createdAt() {
        return createdAt;
    }

    /**
     * 计划执行时刻。
     *
     * @return 毫秒时间戳；无延迟返回 0
     */
    public long planAt() {
        return spec.planAtMillis(createdAt);
    }

    /**
     * 当前状态。
     *
     * @return 状态
     */
    public TaskState state() {
        return state.get();
    }

    /**
     * 状态引用（供状态机 CAS）。
     *
     * @return 状态引用
     */
    public AtomicReference<TaskState> stateRef() {
        return state;
    }

    /**
     * 抢占终态写入资格。
     *
     * @return 首次终态写入返回 true
     */
    public boolean claimTerminal() {
        return terminalWritten.compareAndSet(false, true);
    }

    /**
     * 上下文。
     *
     * @return 上下文，未开始执行时为 null
     */
    public TaskContext context() {
        return context;
    }

    /**
     * 绑定上下文。
     *
     * @param value 上下文
     */
    public void context(TaskContext value) {
        this.context = value;
    }

    /**
     * 结果。
     *
     * @return 结果，未结束时为 null
     */
    public TaskResult result() {
        return result;
    }

    /**
     * 设置结果。
     *
     * @param value 结果
     */
    public void result(TaskResult value) {
        this.result = value;
    }

    /**
     * 失败原因。
     *
     * @return 原因，可为空
     */
    public String error() {
        return error;
    }

    /**
     * 设置失败原因。
     *
     * @param value 原因
     */
    public void error(String value) {
        this.error = value;
    }

    /**
     * 当前轮次。
     *
     * @return 轮次（从 1 开始，未开始为 0）
     */
    public int attempt() {
        return attempt;
    }

    /**
     * 设置轮次。
     *
     * @param value 轮次
     */
    public void attempt(int value) {
        this.attempt = value;
    }

    /**
     * 开始时间。
     *
     * @return 毫秒时间戳
     */
    public long startAt() {
        return startAt;
    }

    /**
     * 标记开始。
     */
    public void markStart() {
        this.startAt = System.currentTimeMillis();
    }

    /**
     * 结束时间。
     *
     * @return 毫秒时间戳
     */
    public long finishAt() {
        return finishAt;
    }

    /**
     * 标记结束（只记时间，不放行等待者）。
     */
    public void markFinish() {
        this.finishAt = System.currentTimeMillis();
    }

    /**
     * 放行同步等待者（终态落库完成后再调用，避免「已返回但查不到」）。
     */
    public void signalFinished() {
        this.finished.countDown();
    }

    /**
     * 等待任务到达终态。
     *
     * @param timeoutMillis 最长等待毫秒
     * @return 到达终态返回 true
     * @throws InterruptedException 等待被中断
     */
    public boolean awaitFinished(long timeoutMillis) throws InterruptedException {
        return finished.await(timeoutMillis, TimeUnit.MILLISECONDS);
    }

    /**
     * 等待任务到达终态（无限）。
     *
     * @throws InterruptedException 等待被中断
     */
    public void awaitFinished() throws InterruptedException {
        finished.await();
    }

    /**
     * 耗时。
     *
     * @return 毫秒；未结束返回 0
     */
    public long costMs() {
        return startAt <= 0 ? 0L : Math.max(0L, (finishAt <= 0 ? System.currentTimeMillis() : finishAt) - startAt);
    }
}
