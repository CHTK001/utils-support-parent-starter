package com.chua.common.support.concurrent.threadflow;

import com.chua.common.support.collection.wrap.Wraps;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 基于虚拟线程的执行器。
 *
 * <p>使用 JDK 21 虚拟线程，每个任务独立创建虚拟线程执行，轻量且高效。</p>
 *
 * @author CH
 * @since 2026/08/15
 */
public class VirtualThreadExecutor extends AbstractThreadExecutor {

    /**
     * 虚拟线程执行器
     */
    private final ExecutorService executor;

    /**
     * 创建 VirtualThreadExecutor 实例
     * @param strategy strategy
     * @param threshold 方法入参 threshold
     * @param timeout 超时时间，不允许为 null
     * @param timeUnit 时间Unit，不允许为 null
     */
    public VirtualThreadExecutor(ThreadStrategy strategy, int threshold, long timeout, TimeUnit timeUnit) {
        this(strategy, threshold, timeout, timeUnit, -1);
    }

    /**
     * 创建 VirtualThreadExecutor 实例
     * @param strategy strategy
     * @param threshold threshold
     * @param timeout timeout
     * @param timeUnit timeUnit
     * @param maxConcurrent maxConcurrent
     */
    public VirtualThreadExecutor(ThreadStrategy strategy, int threshold, long timeout, TimeUnit timeUnit,
                                 int maxConcurrent) {
        super(strategy, threshold, timeout, timeUnit, maxConcurrent);
        // 统一经 ThreadFlow 链式创建虚拟线程池（命名口径一致），不再直调 ThreadUtils
        this.executor = ThreadFlow.of("virtual-thread-executor")
                .executorType(ThreadExecutorType.VIRTUAL)
                .buildVirtualPool();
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
     * 关闭
     */
    @Override
    public void close() {
        executor.shutdownNow();
    }
}
