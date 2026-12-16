package com.chua.common.support.concurrent.threadflow;
import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.spi.ServiceProvider;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 线程执行器抽象基类，提供任务管理、执行模板、策略判定、事件回调与上下文透传。
 *
 * <p>子类需实现 {@link #submitTasks()} 方法以提交任务并返回 Future 列表。</p>
 *
 * @author CH
 * @since 2026/08/15
 */
public abstract class AbstractThreadExecutor implements ThreadExecutor<Object> {

    /**
     * 待执行任务列表
     */
    protected final List<Callable<Object>> tasks = Wraps.list();

    /**
     * 合并策略
     */
    protected final ThreadStrategy strategy;

    /**
     * 阈值（用于 N_FAIL / N_SUCCESS）
     */
    protected final int threshold;

    /**
     * 超时时间，0 表示无限等待
     */
    protected final long timeout;

    /**
     * 超时时间单位
     */
    protected final TimeUnit timeUnit;

    /**
     * 并发上限，小于 1 表示不限
     */
    protected final int maxConcurrent;

    /**
     * 并发信号量，限制同时执行的任务数
     */
    protected final Semaphore semaphore;

    /**
     * 生命周期事件回调
     */
    protected ThreadFlowListener listener;

    /**
     * CPU 亲和钩子（任务帧内绑核 / 解绑）；{@code null} 表示不绑核。
     * 仅平台线程执行器注入，虚拟 / 响应式 / 同步执行器不绑核。
     */
    protected AffinityHook affinityHook;

    /**
     * 整体超时（毫秒），0 表示不限；与单任务 {@link #timeout} 同时生效时取先到者
     */
    protected long overallTimeoutMillis;

    /**
     * 是否透传链路追踪上下文（默认开启；未装配追踪模块时无任何行为）
     */
    protected boolean traceEnabled = true;

    /**
     * 追踪透传钩子（按执行器实例懒解析一次，避免每次提交都做 SPI 查找）
     */
    private ThreadTraceHook traceHook;

    /**
     * 追踪钩子是否已解析（含解析为「无实现」）
     */
    private boolean traceHookResolved;

    /**
     * 开关链路追踪透传。
     *
     * @param enabled {@code false} 表示本次执行不传播追踪上下文
     * @return this
     */
    public AbstractThreadExecutor trace(boolean enabled) {
        this.traceEnabled = enabled;
        return this;
    }

    /**
     * 设置整体超时（毫秒）。{@code 0} 表示不限。
     *
     * @param overallTimeoutMillis 整体超时
     * @return this
     */
    public AbstractThreadExecutor overallTimeout(long overallTimeoutMillis) {
        this.overallTimeoutMillis = Math.max(0L, overallTimeoutMillis);
        return this;
    }

    /**
     * 创建 AbstractThreadExecutor 实例
     * @param strategy strategy
     * @param threshold 方法入参 threshold
     * @param timeout 超时时间，不允许为 null
     * @param timeUnit 时间Unit，不允许为 null
     */
    protected AbstractThreadExecutor(ThreadStrategy strategy, int threshold, long timeout, TimeUnit timeUnit) {
        this(strategy, threshold, timeout, timeUnit, -1);
    }

    /**
     * 创建 AbstractThreadExecutor 实例
     * @param strategy strategy
     * @param threshold threshold
     * @param timeout timeout
     * @param timeUnit timeUnit
     * @param maxConcurrent maxConcurrent
     */
    protected AbstractThreadExecutor(ThreadStrategy strategy, int threshold, long timeout, TimeUnit timeUnit,
                                     int maxConcurrent) {
        this.strategy = strategy;
        this.threshold = threshold;
        this.timeout = timeout;
        this.timeUnit = timeUnit;
        this.maxConcurrent = maxConcurrent;
        this.semaphore = maxConcurrent > 0 ? new Semaphore(maxConcurrent) : null;
    }

    /**
     * 添加Task
     */
    @Override
    public ThreadExecutor<Object> addTask(Runnable runnable) {
        tasks.add(wrapWithTrace(wrapWithAffinity(wrapWithConcurrency(wrapWithContext(() -> {
            runnable.run();
            return null;
        })))));
        return this;
    }

    /**
     * 添加Callable
     */
    @Override
    public ThreadExecutor<Object> addCallable(Callable<Object> callable) {
        tasks.add(wrapWithTrace(wrapWithAffinity(wrapWithConcurrency(wrapWithContext(callable)))));
        return this;
    }

    /**
     * 包装任务以透传链路追踪上下文。
     *
     * <p>快照在<b>提交线程</b>捕获，执行线程内绑定并在结束后解除；池化线程必须解除，
     * 否则下一个任务会继承上一个链路的标识。未装配追踪模块（{@link ThreadTraceHook}
     * 无实现）、关闭透传或当前无链路时直接执行原任务。</p>
     *
     * @param callable 原始任务（已含上下文 / 并发 / 亲和包装）
     * @return 追踪感知任务
     */
    private Callable<Object> wrapWithTrace(Callable<Object> callable) {
        if (!traceEnabled) {
            return callable;
        }
        ThreadTraceHook hook = traceHook();
        if (hook == null) {
            return callable;
        }
        Object snapshot = hook.capture();
        if (snapshot == null) {
            return callable;
        }
        return () -> {
            hook.restore(snapshot);
            try {
                return callable.call();
            } finally {
                hook.detach();
            }
        };
    }

    /**
     * 解析追踪透传钩子（同一执行器实例只查一次）。
     *
     * @return 钩子，未装配追踪模块时返回 {@code null}
     */
    private ThreadTraceHook traceHook() {
        if (traceHookResolved) {
            return traceHook;
        }
        traceHookResolved = true;
        try {
            ServiceProvider<ThreadTraceHook> provider = ServiceProvider.of(ThreadTraceHook.class);
            traceHook = provider == null ? null : provider.getPriority();
        } catch (Throwable ignored) {
            // 追踪是可选项，任何解析失败都退化为「不传播」
            traceHook = null;
        }
        return traceHook;
    }

    /**
     * 包装任务以在帧内绑核 / 解绑。
     *
     * <p>绑核放在任务帧内（而非线程工厂）：线程池线程复用时，绑核状态随任务走，
     * 任务结束立即解绑，下一个任务拿到干净掩码。钩子为 {@code null}（虚拟 / 同步 /
     * 响应式）或 {@link AffinityHook#bind()} 返回 {@code false}（无 SPI / 未配置 /
     * 系统调用失败）时直接执行原任务，不做额外动作。</p>
     *
     * @param callable 原始任务（已含上下文 / 并发包装）
     * @return 亲和感知任务
     */
    private Callable<Object> wrapWithAffinity(Callable<Object> callable) {
        AffinityHook hook = affinityHook;
        if (hook == null) {
            return callable;
        }
        return () -> {
            boolean bound = hook.bind();
            try {
                return callable.call();
            } finally {
                if (bound) {
                    hook.unbind();
                }
            }
        };
    }

    /**
     * Listener
     */
    @Override
    public ThreadExecutor<Object> listener(ThreadFlowListener listener) {
        this.listener = listener;
        return this;
    }

    /**
     * 执行
     */
    @Override
    public ThreadFlowResult<Object> execute() throws Exception {
        long start = System.currentTimeMillis();
        if (listener != null) {
            listener.onStart(this);
        }

        int total = tasks.size();
        List<Future<Object>> futures = submitTasks();

        // FIRST_COMPLETED：按完成顺序等待（不是按提交顺序），首个落定即收口并取消其余
        if (strategy == ThreadStrategy.FIRST_COMPLETED) {
            return executeFirstCompleted(futures, total, start);
        }

        List<Object> results = Wraps.list();
        List<Throwable> errors = Wraps.list();
        int successCount = 0;
        int failCount = 0;
        int index = 0;
        boolean done = false;
        long overallDeadline = overallTimeoutMillis > 0
                ? System.currentTimeMillis() + overallTimeoutMillis : Long.MAX_VALUE;

        for (Future<Object> future : futures) {
            if (System.currentTimeMillis() >= overallDeadline) {
                // 整体超时：取消剩余（含当前），记一条整体超时失败后收口
                cancelRemaining(futures, index);
                TimeoutException timeoutError = new TimeoutException(
                        "整体执行超时（" + overallTimeoutMillis + " ms），已完成 " + (successCount + failCount)
                                + "/" + total);
                errors.add(timeoutError);
                failCount++;
                if (listener != null) {
                    listener.onError(index, timeoutError);
                    listener.onProcess(successCount + failCount, total);
                }
                done = true;
                break;
            }
            if (listener != null) {
                listener.onTaskStart(index);
            }
            try {
                Object result = getFutureResult(future, overallDeadline);
                if (result != null) {
                    results.add(result);
                }
                successCount++;
                if (listener != null) {
                    listener.onNext(index, result);
                }
            } catch (Exception e) {
                // 单任务超时：中断该任务本身，避免继续占用线程
                if (e instanceof TimeoutException) {
                    future.cancel(true);
                }
                errors.add(e);
                failCount++;
                if (listener != null) {
                    listener.onError(index, e);
                }
            }
            int doneCount = successCount + failCount;
            if (listener != null) {
                listener.onProcess(doneCount, total);
            }

            if (canShortCircuit(strategy, successCount, failCount, total)) {
                done = true;
                cancelRemaining(futures, index + 1);
                break;
            }
            index++;
        }

        if (!done) {
            index = futures.size();
        }
        boolean overallSuccess = evaluate(strategy, successCount, failCount, total);
        long cost = System.currentTimeMillis() - start;
        ThreadFlowResult<Object> result =
                new ThreadFlowResult<>(overallSuccess, results, errors, total, successCount, failCount, cost, strategy);
        if (listener != null) {
            listener.onComplete(result);
        }
        return result;
    }

    /**
     * FIRST_COMPLETED 策略：轮询等待首个落定的任务，成功与否决定整体成败，其余立即取消。
     *
     * <p>同一轮多个任务都已落定时按下标取最小者（无法区分先后的近似，文档已注明）。
     * 已配置 {@link #timeout} 时以该值为等待上限，超时记一条失败。</p>
     *
     * @param futures 已提交的任务句柄（提交顺序）
     * @param total   任务总数
     * @param start   开始时刻（毫秒）
     * @return 聚合结果
     * @throws Exception 中断异常
     */
    private ThreadFlowResult<Object> executeFirstCompleted(List<Future<Object>> futures, int total, long start)
            throws Exception {
        int winner = -1;
        long deadline = timeout > 0 ? System.nanoTime() + timeUnit.toNanos(timeout) : Long.MAX_VALUE;
        if (overallTimeoutMillis > 0) {
            long overall = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(overallTimeoutMillis);
            deadline = Math.min(deadline, overall);
        }
        while (winner < 0) {
            for (int i = 0; i < futures.size(); i++) {
                if (futures.get(i).isDone()) {
                    winner = i;
                    break;
                }
            }
            if (winner >= 0) {
                break;
            }
            if (deadline != Long.MAX_VALUE && System.nanoTime() - deadline >= 0) {
                break;
            }
            Thread.onSpinWait();
        }

        List<Object> results = Wraps.list();
        List<Throwable> errors = Wraps.list();
        int successCount = 0;
        int failCount = 0;

        if (winner < 0) {
            // 超时内无任何任务落定：全部取消，记超时失败
            for (Future<Object> future : futures) {
                future.cancel(true);
            }
            errors.add(new java.util.concurrent.TimeoutException(
                    "FIRST_COMPLETED 等待超时（" + timeout + " " + timeUnit + "），无任务完成"));
            failCount = 1;
            if (listener != null) {
                listener.onError(0, errors.getFirst());
                listener.onProcess(1, total);
            }
        } else {
            if (listener != null) {
                listener.onTaskStart(winner);
            }
            try {
                Object result = futures.get(winner).get();
                if (result != null) {
                    results.add(result);
                }
                successCount = 1;
                if (listener != null) {
                    listener.onNext(winner, result);
                }
            } catch (Exception e) {
                errors.add(e);
                failCount = 1;
                if (listener != null) {
                    listener.onError(winner, e);
                }
            }
            if (listener != null) {
                listener.onProcess(successCount + failCount, total);
            }
            // 取消其余任务（含已落定但非首个者）
            for (int i = 0; i < futures.size(); i++) {
                if (i != winner) {
                    futures.get(i).cancel(true);
                }
            }
        }

        boolean overallSuccess = evaluate(strategy, successCount, failCount, total);
        long cost = System.currentTimeMillis() - start;
        ThreadFlowResult<Object> result = new ThreadFlowResult<>(overallSuccess, results, errors,
                total, successCount, failCount, cost, strategy);
        if (listener != null) {
            listener.onComplete(result);
        }
        return result;
    }

    /**
     * 判断当前策略下是否满足提前短路条件。
     *
     * @param strategy     策略
     * @param successCount 已成功数
     * @param failCount    已失败数
     * @param total        总任务数
     * @return true 可提前结束并取消剩余任务
     */
    private boolean canShortCircuit(ThreadStrategy strategy, int successCount, int failCount, int total) {
        // 策略语义与 ThreadScope 共用 ThreadStrategySupport 一份，不在此另维护第二套判定
        return ThreadStrategySupport.canShortCircuit(strategy, successCount, failCount, total, threshold);
    }

    /**
     * 取消尚未执行的任务。
     *
     * @param futures    任务 Future 列表
     * @param fromIndex  开始取消的下标
     */
    private void cancelRemaining(List<Future<Object>> futures, int fromIndex) {
        for (int i = fromIndex; i < futures.size(); i++) {
            futures.get(i).cancel(true);
        }
    }

    /**
     * 包装任务以施加并发限制。
     *
     * @param callable 原始任务
     * @return 受限任务
     */
    private Callable<Object> wrapWithConcurrency(Callable<Object> callable) {
        if (semaphore == null) {
            return callable;
        }
        return () -> {
            semaphore.acquire();
            try {
                return callable.call();
            } finally {
                semaphore.release();
            }
        };
    }

    /**
     * 包装任务以透传父线程上下文。
     *
     * <p>提交任务时捕获父线程的 {@link ThreadContext} 快照，
     * 任务执行线程绑定副本，结束或异常后自动清理，避免泄漏。</p>
     *
     * @param callable 原始任务
     * @return 上下文感知任务
     */
    private Callable<Object> wrapWithContext(Callable<Object> callable) {
        ThreadContext parent = ThreadContext.currentOrNull();
        if (parent == null) {
            return callable;
        }
        ThreadContext snapshot = parent.copy();
        return () -> {
            ThreadContext.set(snapshot);
            try {
                return callable.call();
            } finally {
                ThreadContext.set(snapshot);
            }
        };
    }

    /**
     * 获取 Future 结果，支持单任务超时与整体超时（取先到者）。
     *
     * @param future Future 实例
     * @return 任务结果
     * @throws InterruptedException 中断异常
     * @throws ExecutionException 执行异常
     * @throws TimeoutException 超时异常
     */
    protected Object getFutureResult(Future<Object> future) throws InterruptedException, ExecutionException,
            TimeoutException {
        return getFutureResult(future, Long.MAX_VALUE);
    }

    /**
     * 获取 Future 结果：单任务超时 {@link #timeout} 与整体截止时刻取较小等待量。
     *
     * @param future          Future 实例
     * @param overallDeadline 整体截止时刻（毫秒时间戳），{@code Long.MAX_VALUE} 表示不限
     * @return 任务结果
     * @throws InterruptedException 中断异常
     * @throws ExecutionException 执行异常
     * @throws TimeoutException 超时异常
     */
    protected Object getFutureResult(Future<Object> future, long overallDeadline)
            throws InterruptedException, ExecutionException, TimeoutException {
        long waitMillis = timeout > 0 ? timeUnit.toMillis(timeout) : Long.MAX_VALUE;
        if (overallDeadline != Long.MAX_VALUE) {
            long remaining = overallDeadline - System.currentTimeMillis();
            waitMillis = Math.min(waitMillis, Math.max(0L, remaining));
        }
        if (waitMillis == Long.MAX_VALUE) {
            return future.get();
        }
        return future.get(waitMillis, TimeUnit.MILLISECONDS);
    }

    /**
     * 提交所有任务，返回 Future 列表。
     *
     * @return Future 列表
     * @throws Exception 提交异常
     */
    protected abstract List<Future<Object>> submitTasks() throws Exception;

    /**
     * 根据策略判定整体结果。
     *
     * @param strategy     策略
     * @param successCount 成功数
     * @param failCount    失败数
     * @param total        总任务数
     * @return true 整体成功
     */
    private boolean evaluate(ThreadStrategy strategy, int successCount, int failCount, int total) {
        return ThreadStrategySupport.evaluate(strategy, successCount, failCount, total, threshold);
    }
}
