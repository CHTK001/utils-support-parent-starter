package com.chua.common.support.concurrent.threadflow;

import com.chua.common.support.collection.wrap.Wraps;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * 异步执行句柄：{@link ThreadFlow#execute()} 与 {@link ThreadPool#execute} 的返回值。
 *
 * <p>默认异步：调用即开始执行，业务可在句柄上注册回调观察过程，再用 {@link #await()} 收口。
 * 回调采用「先记录、后补发」：即使 {@code onXxx} 注册在任务已开始之后，
 * 之前发生的事件也会在注册时按发生顺序补发一次，不会丢事件。</p>
 *
 * <pre>{@code
 * ThreadFlowTask task = ThreadFlow.of("batch")
 *         .addCallable(() -> fetchA())
 *         .addCallable(() -> fetchB())
 *         .execute();                       // 异步开始
 * task.onNext((i, r) -> log.info("第 {} 个完成: {}", i, r))
 *     .onError((i, e) -> log.warn("第 {} 个失败", i, e))
 *     .onComplete(result -> log.info("整体: {}", result.isSuccess()));
 * ThreadFlowResult<Object> result = task.await();   // 或 await(3, TimeUnit.SECONDS)
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class ThreadFlowTask {

    /**
     * 事件缓冲上限：超出后不再记录（避免长时间运行的任务无限增长）
     */
    private static final int MAX_BUFFERED_EVENTS = 10_000;

    /**
     * 任务名称
     */
    private final String name;

    /**
     * 完成句柄
     */
    private final CompletableFuture<ThreadFlowResult<Object>> future = new CompletableFuture<>();

    /**
     * 事件缓冲（供晚注册的回调补发）
     */
    private final List<Event> buffered = Wraps.list();

    /**
     * 各阶段回调（可为 null）
     */
    private volatile Consumer<ThreadExecutor<?>> startHandler;
    private volatile IntConsumer taskStartHandler;
    private volatile BiConsumer<Integer, Object> nextHandler;
    private volatile BiConsumer<Integer, Throwable> errorHandler;
    private volatile BiConsumer<Integer, Integer> processHandler;
    private volatile Consumer<ThreadFlowResult<Object>> completeHandler;

    /**
     * 取消标志（取消后中断执行线程）
     */
    private volatile boolean cancelled;

    /**
     * 执行线程（用于 cancel 中断）
     */
    private volatile Thread runner;

    ThreadFlowTask(String name) {
        this.name = name;
    }

    // ==================== 回调注册（链式） ====================

    /**
     * 注册整体开始回调。
     *
     * @param handler 回调，{@code null} 表示忽略
     * @return this
     */
    public ThreadFlowTask onStart(Consumer<ThreadExecutor<?>> handler) {
        this.startHandler = handler;
        replay(EventType.START, handler == null ? null : e -> handler.accept(e.executor()));
        return this;
    }

    /**
     * 注册单任务开始回调。
     *
     * @param handler 回调（参数为任务下标），{@code null} 表示忽略
     * @return this
     */
    public ThreadFlowTask onTaskStart(IntConsumer handler) {
        this.taskStartHandler = handler;
        replay(EventType.TASK_START, handler == null ? null : e -> handler.accept(e.index));
        return this;
    }

    /**
     * 注册单任务成功回调。
     *
     * @param handler 回调（下标, 结果），{@code null} 表示忽略
     * @return this
     */
    public ThreadFlowTask onNext(BiConsumer<Integer, Object> handler) {
        this.nextHandler = handler;
        replay(EventType.NEXT, handler == null ? null : e -> handler.accept(e.index, e.result));
        return this;
    }

    /**
     * 注册单任务失败回调。
     *
     * @param handler 回调（下标, 异常），{@code null} 表示忽略
     * @return this
     */
    public ThreadFlowTask onError(BiConsumer<Integer, Throwable> handler) {
        this.errorHandler = handler;
        replay(EventType.ERROR, handler == null ? null : e -> handler.accept(e.index, e.error));
        return this;
    }

    /**
     * 注册进度回调。
     *
     * @param handler 回调（已完成数, 总数），{@code null} 表示忽略
     * @return this
     */
    public ThreadFlowTask onProcess(BiConsumer<Integer, Integer> handler) {
        this.processHandler = handler;
        replay(EventType.PROCESS, handler == null ? null : e -> handler.accept(e.index, e.total));
        return this;
    }

    /**
     * 注册整体完成回调。
     *
     * @param handler 回调，{@code null} 表示忽略
     * @return this
     */
    public ThreadFlowTask onComplete(Consumer<ThreadFlowResult<Object>> handler) {
        this.completeHandler = handler;
        replay(EventType.COMPLETE, handler == null ? null : e -> {
            @SuppressWarnings("unchecked")
            ThreadFlowResult<Object> typed = (ThreadFlowResult<Object>) e.result;
            handler.accept(typed);
        });
        return this;
    }

    // ==================== 收口 ====================

    /**
     * 阻塞等待执行结束（无上限）。
     *
     * @return 聚合结果
     * @throws ExecutionException 执行抛出异常
     * @throws InterruptedException 等待被中断
     */
    public ThreadFlowResult<Object> await() throws ExecutionException, InterruptedException {
        return future.get();
    }

    /**
     * 阻塞等待执行结束，带整体超时。
     *
     * @param timeout 超时时间
     * @param unit    时间单位
     * @return 聚合结果
     * @throws TimeoutException     超时
     * @throws ExecutionException   执行抛出异常
     * @throws InterruptedException 等待被中断
     */
    public ThreadFlowResult<Object> await(long timeout, TimeUnit unit)
            throws TimeoutException, ExecutionException, InterruptedException {
        return future.get(timeout, unit);
    }

    /**
     * 非阻塞取结果。
     *
     * @return 已完成时返回结果，未完成返回 {@code null}
     */
    public ThreadFlowResult<Object> result() {
        return future.isDone() && !future.isCompletedExceptionally() && !future.isCancelled()
                ? future.getNow(null) : null;
    }

    /**
     * 阻塞等待并吞掉异常（失败/取消/中断返回 {@code null}）。
     *
     * <p>适用于「执行失败不该打断调用方流程」的收口场景；需要区分失败原因时用 {@link #await()}。</p>
     *
     * @return 聚合结果；异常结束或中断时返回 {@code null}
     */
    public ThreadFlowResult<Object> awaitQuietly() {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException | CancellationException e) {
            return null;
        }
    }

    /**
     * 是否已结束（成功 / 失败 / 取消）。
     *
     * @return 已结束返回 {@code true}
     */
    public boolean isDone() {
        return future.isDone();
    }

    /**
     * 是否被取消。
     *
     * @return 已取消返回 {@code true}
     */
    public boolean isCancelled() {
        return future.isCancelled() || cancelled;
    }

    /**
     * 取消执行：中断执行线程并让句柄以取消态结束。
     *
     * @return 本次调用是否改变了状态（已结束则为 {@code false}）
     */
    public boolean cancel() {
        if (future.isDone()) {
            return false;
        }
        cancelled = true;
        Thread thread = runner;
        if (thread != null) {
            thread.interrupt();
        }
        return future.cancel(true);
    }

    /**
     * 数据汇总结果（beta）：仅在配置了 {@link ThreadFlow#aggregate} 且已完成时非 {@code null}。
     *
     * @return 汇总值
     */
    public Object summary() {
        ThreadFlowResult<Object> done = result();
        return done == null ? null : done.getSummary();
    }

    /**
     * 任务名称。
     *
     * @return 名称
     */
    public String getName() {
        return name;
    }

    // ==================== 内部：执行与事件分发 ====================

    /**
     * 实际启动异步执行（由 {@link ThreadFlow#execute()} 调用）。
     *
     * @param engine 同步执行体（返回聚合结果）
     */
    void start(ThreadEngine engine) {
        Thread thread = Thread.ofVirtual().name("threadflow-task-" + name).start(() -> {
            try {
                ThreadFlowResult<Object> result = engine.run();
                if (cancelled) {
                    future.completeExceptionally(new CancellationException("任务已取消: " + name));
                    return;
                }
                record(EventType.COMPLETE, result, 0, 0, null, null);
                emitComplete(result);
                future.complete(result);
            } catch (Throwable e) {
                record(EventType.COMPLETE, null, 0, 0, null, e);
                future.completeExceptionally(e);
            }
        });
        this.runner = thread;
    }

    /**
     * 执行体：由 {@link ThreadFlow} 实现为「用既有同步引擎跑一遍」。
     */
    @FunctionalInterface
    interface ThreadEngine {

        /**
         * 执行并返回结果。
         *
         * @return 聚合结果
         * @throws Exception 执行异常
         */
        ThreadFlowResult<Object> run() throws Exception;
    }

    /**
     * 构造供执行器使用的监听器（把事件记录 + 分发给已注册回调）。
     *
     * @return 监听器
     */
    ThreadFlowListener asListener() {
        return new ThreadFlowListener() {
            @Override
            public void onStart(ThreadExecutor<?> executor) {
                record(EventType.START, null, 0, 0, null, executor);
                emitStart(executor);
            }

            @Override
            public void onTaskStart(int index) {
                record(EventType.TASK_START, null, index, 0, null, null);
                emitTaskStart(index);
            }

            @Override
            public void onNext(int index, Object result) {
                record(EventType.NEXT, result, index, 0, null, null);
                emitNext(index, result);
            }

            @Override
            public void onError(int index, Throwable error) {
                record(EventType.ERROR, null, index, 0, error, null);
                emitError(index, error);
            }

            @Override
            public void onProcess(int completed, int total) {
                record(EventType.PROCESS, null, completed, total, null, null);
                emitProcess(completed, total);
            }

            @Override
            public void onComplete(ThreadFlowResult<?> result) {
                // 完成事件由 start 收口统一发出，避免重复
            }
        };
    }

    private void emitStart(ThreadExecutor<?> executor) {
        Consumer<ThreadExecutor<?>> handler = startHandler;
        if (handler != null) {
            safely(() -> handler.accept(executor), EventType.START);
        }
    }

    private void emitTaskStart(int index) {
        IntConsumer handler = taskStartHandler;
        if (handler != null) {
            safely(() -> handler.accept(index), EventType.TASK_START);
        }
    }

    private void emitNext(int index, Object result) {
        BiConsumer<Integer, Object> handler = nextHandler;
        if (handler != null) {
            safely(() -> handler.accept(index, result), EventType.NEXT);
        }
    }

    private void emitError(int index, Throwable error) {
        BiConsumer<Integer, Throwable> handler = errorHandler;
        if (handler != null) {
            safely(() -> handler.accept(index, error), EventType.ERROR);
        }
    }

    private void emitProcess(int completed, int total) {
        BiConsumer<Integer, Integer> handler = processHandler;
        if (handler != null) {
            safely(() -> handler.accept(completed, total), EventType.PROCESS);
        }
    }

    private void emitComplete(ThreadFlowResult<Object> result) {
        Consumer<ThreadFlowResult<Object>> handler = completeHandler;
        if (handler != null) {
            safely(() -> handler.accept(result), EventType.COMPLETE);
        }
    }

    /**
     * 回调异常不得影响任务执行与后续回调。
     */
    private void safely(Runnable action, EventType type) {
        try {
            action.run();
        } catch (Throwable ignored) {
            // 回调异常自行吞掉：业务结论以 ThreadFlowResult 为准
        }
    }

    /**
     * 记录事件（供晚注册回调补发）。
     */
    private void record(EventType type, Object result, int index, int total, Throwable error, Object extra) {
        synchronized (buffered) {
            if (buffered.size() >= MAX_BUFFERED_EVENTS) {
                return;
            }
            buffered.add(new Event(type, result, index, total, error, extra));
        }
    }

    /**
     * 补发某类型的已发生事件。
     */
    private void replay(EventType type, Consumer<Event> consumer) {
        if (consumer == null) {
            return;
        }
        List<Event> snapshot;
        synchronized (buffered) {
            snapshot = Wraps.list(buffered);
        }
        for (Event event : snapshot) {
            if (event.type == type) {
                safely(() -> consumer.accept(event), type);
            }
        }
    }

    /**
     * 事件类型。
     */
    private enum EventType {
        START, TASK_START, NEXT, ERROR, PROCESS, COMPLETE
    }

    /**
     * 一条已发生事件。
     */
    private static final class Event {

        private final EventType type;
        private final Object result;
        private final int index;
        private final int total;
        private final Throwable error;
        private final Object extra;

        private Event(EventType type, Object result, int index, int total, Throwable error, Object extra) {
            this.type = type;
            this.result = result;
            this.index = index;
            this.total = total;
            this.error = error;
            this.extra = extra;
        }

        @SuppressWarnings("unchecked")
        private ThreadExecutor<?> executor() {
            return (ThreadExecutor<?>) extra;
        }
    }

    @Override
    public String toString() {
        return "ThreadFlowTask{" + name + ", done=" + isDone() + "}";
    }

    /**
     * 等价判断（仅同实例相等）。
     *
     * @param obj 目标对象
     * @return 是否同一实例
     */
    @Override
    public boolean equals(Object obj) {
        return this == obj;
    }

    /**
     * 哈希码。
     *
     * @return 实例哈希
     */
    @Override
    public int hashCode() {
        return System.identityHashCode(this);
    }
}
