package com.chua.common.support.concurrent.threadflow;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.utils.ThreadUtils;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 基于平台线程池的执行器。
 *
 * <p>使用 {@link Executors#newCachedThreadPool()} 作为默认线程池，
 * 也支持用户传入自定义 {@link ExecutorService}。</p>
 *
 * @author CH
 * @since 2026/08/15
 */
public class PlatformThreadExecutor extends AbstractThreadExecutor {

    /**
     * 线程池实例
     */
    private final ExecutorService executor;

    /**
     * 是否拥有执行器（外部注入的池不归本执行器关闭）
     */
    private final boolean ownsExecutor;

    /**
     * 创建 PlatformThreadExecutor 实例
     * @param strategy strategy
     * @param threshold 方法入参 threshold
     * @param timeout 超时时间，不允许为 null
     * @param timeUnit 时间Unit，不允许为 null
     */
    public PlatformThreadExecutor(ThreadStrategy strategy, int threshold, long timeout, TimeUnit timeUnit) {
        // 统一经 ThreadFlow 链式创建（线程命名/守护/亲和同口径），不再直调 ThreadUtils 拼池
        this(strategy, threshold, timeout, timeUnit, -1,
                ThreadFlow.of("platform-thread-executor")
                        .executorType(ThreadExecutorType.PLATFORM)
                        .buildCachedPool());
    }

    /**
     * 创建 PlatformThreadExecutor 实例
     * @param strategy strategy
     * @param threshold threshold
     * @param timeout timeout
     * @param timeUnit timeUnit
     * @param maxConcurrent maxConcurrent
     */
    public PlatformThreadExecutor(ThreadStrategy strategy, int threshold, long timeout, TimeUnit timeUnit,
                                  int maxConcurrent) {
        this(strategy, threshold, timeout, timeUnit, maxConcurrent,
                ThreadFlow.of("platform-thread-executor")
                        .executorType(ThreadExecutorType.PLATFORM)
                        .buildCachedPool());
    }

    /**
     * 创建 PlatformThreadExecutor 实例
     * @param strategy strategy
     * @param threshold threshold
     * @param timeout timeout
     * @param timeUnit timeUnit
     * @param maxConcurrent maxConcurrent
     * @param executor executor
     */
    public PlatformThreadExecutor(ThreadStrategy strategy, int threshold, long timeout, TimeUnit timeUnit,
                                  int maxConcurrent, ExecutorService executor) {
        this(strategy, threshold, timeout, timeUnit, maxConcurrent, executor, null);
    }

    /**
     * 创建带 CPU 亲和钩子的 PlatformThreadExecutor 实例。
     *
     * @param strategy strategy
     * @param threshold threshold
     * @param timeout timeout
     * @param timeUnit timeUnit
     * @param maxConcurrent maxConcurrent
     * @param executor executor
     * @param affinityHook 亲和钩子，可为 {@code null}（不绑核）
     */
    public PlatformThreadExecutor(ThreadStrategy strategy, int threshold, long timeout, TimeUnit timeUnit,
                                  int maxConcurrent, ExecutorService executor, AffinityHook affinityHook) {
        this(strategy, threshold, timeout, timeUnit, maxConcurrent, executor, affinityHook, true);
    }

    /**
     * 创建带 CPU 亲和钩子与执行器归属标志的 PlatformThreadExecutor 实例。
     *
     * @param strategy strategy
     * @param threshold threshold
     * @param timeout timeout
     * @param timeUnit timeUnit
     * @param maxConcurrent maxConcurrent
     * @param executor executor
     * @param affinityHook 亲和钩子，可为 {@code null}（不绑核）
     * @param ownsExecutor 执行器是否归本执行器关闭（外部注入的池传 {@code false}）
     */
    public PlatformThreadExecutor(ThreadStrategy strategy, int threshold, long timeout, TimeUnit timeUnit,
                                  int maxConcurrent, ExecutorService executor, AffinityHook affinityHook,
                                  boolean ownsExecutor) {
        super(strategy, threshold, timeout, timeUnit, maxConcurrent);
        this.executor = executor;
        this.affinityHook = affinityHook;
        this.ownsExecutor = ownsExecutor;
    }

    /**
     * 提交Tasks
     */
    @Override
    protected List<Future<Object>> submitTasks() {
        List<Future<Object>> futures = Wraps.list(tasks.size());
        for (var task : tasks) {
            futures.add(executor.submit(task));
        }
        return futures;
    }

    /**
     * 关闭（外部注入的池不关闭，生命周期归调用方）
     */
    @Override
    public void close() {
        if (ownsExecutor) {
            executor.shutdownNow();
        }
    }
}
