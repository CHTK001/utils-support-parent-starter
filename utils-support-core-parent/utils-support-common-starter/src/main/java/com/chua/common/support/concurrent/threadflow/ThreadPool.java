package com.chua.common.support.concurrent.threadflow;

import com.chua.common.support.collection.wrap.Wraps;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BinaryOperator;

/**
 * 池化对象：{@link ThreadFlow#pool()} 构建器的产物，持有真实线程池并携带执行语义。
 *
 * <p>支持与 {@link ThreadFlow} 相同的执行模型：</p>
 * <ul>
 *   <li>{@link #execute(Runnable...)}：<b>默认异步</b>，返回 {@link ThreadFlowTask}（可链式 {@code onXxx}、{@code await}）；</li>
 *   <li>{@link #executeSync(Runnable...)}：同步阻塞，直接返回 {@link ThreadFlowResult}；</li>
 *   <li>{@link #batch()}：返回绑定本池的 {@link ThreadFlow}，完整支持 {@code addTask/addCallable} 与全部参数；</li>
 *   <li>{@link #submit(Callable)} / {@link #submit(Runnable)}：直通底层池的原始提交（仍按池配置绑核）。</li>
 * </ul>
 *
 * <p>执行受池配置影响：CPU 亲和（{@code cpus/affinity}）、默认策略与阈值、单任务超时、
 * 并发上限与数据汇总都会在每次 {@code execute} 上生效（beta 项标注见 {@link ThreadFlow#aggregate}）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class ThreadPool implements AutoCloseable {

    /**
     * 池名称
     */
    private final String name;

    /**
     * 池形态
     */
    private final ThreadPoolType type;

    /**
     * 底层执行器
     */
    private final ExecutorService executor;

    /**
     * 是否由本对象拥有执行器（FORK_JOIN 为共享池，不关闭）
     */
    private final boolean ownsExecutor;

    /**
     * 是否启用 CPU 亲和
     */
    private final boolean affinity;

    /**
     * 显式 CPU 编号
     */
    private final int[] cpus;

    /**
     * 默认策略
     */
    private final ThreadStrategy strategy;

    /**
     * 默认阈值
     */
    private final int threshold;

    /**
     * 默认单任务取结果超时（毫秒），0 表示不限
     */
    private final long timeoutMillis;

    /**
     * 默认并发上限，&lt;1 表示不限
     */
    private final int maxConcurrent;

    /**
     * 默认数据汇总（beta）
     */
    private final BinaryOperator<Object> aggregate;

    /**
     * 亲和探针（复用 ThreadFlow 的绑定/解绑逻辑）
     */
    private final ThreadFlow affinityFlow;

    /**
     * 整体执行超时（毫秒），0 表示不限
     */
    private final long overallTimeoutMillis;

    /**
     * 是否透传链路追踪上下文（默认开启）
     */
    private final boolean traceEnabled;

    ThreadPool(String name, ThreadPoolType type, ExecutorService executor, boolean ownsExecutor,
               boolean affinity, int[] cpus, ThreadStrategy strategy, int threshold,
               long timeoutMillis, int maxConcurrent, BinaryOperator<Object> aggregate,
               long overallTimeoutMillis, boolean traceEnabled) {
        this.name = name;
        this.type = type;
        this.executor = executor;
        this.ownsExecutor = ownsExecutor;
        this.affinity = affinity;
        this.cpus = cpus;
        this.strategy = strategy;
        this.threshold = threshold;
        this.timeoutMillis = timeoutMillis;
        this.maxConcurrent = maxConcurrent;
        this.aggregate = aggregate;
        this.overallTimeoutMillis = overallTimeoutMillis;
        this.traceEnabled = traceEnabled;
        ThreadFlow probe = ThreadFlow.of(name + "-affinity").affinity(affinity);
        if (cpus != null) {
            probe.cpus(cpus);
        }
        this.affinityFlow = probe;
    }

    // ==================== 执行（异步 / 同步 / 批） ====================

    /**
     * 异步执行一批无返回值任务（默认入口，立即返回句柄）。
     *
     * @param tasks 任务
     * @return 异步执行句柄（可链式 onXxx / await）
     */
    public ThreadFlowTask execute(Runnable... tasks) {
        ThreadFlow flow = batch();
        if (tasks != null) {
            for (Runnable task : tasks) {
                flow.addTask(task);
            }
        }
        return flow.execute();
    }

    /**
     * 异步执行一批有返回值任务。
     *
     * @param tasks 任务
     * @return 异步执行句柄
     */
    public ThreadFlowTask executeCallable(Callable<?>... tasks) {
        ThreadFlow flow = batch();
        if (tasks != null) {
            for (Callable<?> task : tasks) {
                flow.addCallable(task);
            }
        }
        return flow.execute();
    }

    /**
     * 同步执行一批无返回值任务并阻塞取结果。
     *
     * @param tasks 任务
     * @return 聚合结果
     * @throws Exception 执行异常
     */
    public ThreadFlowResult<Object> executeSync(Runnable... tasks) throws Exception {
        ThreadFlow flow = batch();
        if (tasks != null) {
            for (Runnable task : tasks) {
                flow.addTask(task);
            }
        }
        return flow.executeSync();
    }

    /**
     * 同步执行一批有返回值任务并阻塞取结果。
     *
     * @param tasks 任务
     * @return 聚合结果
     * @throws Exception 执行异常
     */
    public ThreadFlowResult<Object> executeCallableSync(Callable<?>... tasks) throws Exception {
        ThreadFlow flow = batch();
        if (tasks != null) {
            for (Callable<?> task : tasks) {
                flow.addCallable(task);
            }
        }
        return flow.executeSync();
    }

    /**
     * 创建一个绑定本池的 {@link ThreadFlow}（完整支持 addTask/addCallable 与全部执行参数）。
     *
     * @return 绑定本池的流程
     */
    public ThreadFlow batch() {
        return batch(name + "-batch");
    }

    /**
     * 创建一个绑定本池的 {@link ThreadFlow}。
     *
     * @param flowName 流程名（用于线程命名与日志）
     * @return 绑定本池的流程
     */
    public ThreadFlow batch(String flowName) {
        ThreadFlow flow = ThreadFlow.of(flowName)
                .executorService(executor)
                .affinity(affinity)
                .strategy(strategy)
                .threshold(threshold);
        if (cpus != null) {
            flow.cpus(cpus);
        }
        if (timeoutMillis > 0) {
            flow.timeout(timeoutMillis, TimeUnit.MILLISECONDS);
        }
        if (overallTimeoutMillis > 0) {
            flow.overallTimeout(overallTimeoutMillis, TimeUnit.MILLISECONDS);
        }
        flow.maxConcurrent(maxConcurrent).trace(traceEnabled);
        if (aggregate != null) {
            flow.aggregate(aggregate);
        }
        return flow;
    }

    // ==================== 原始提交（直通底层池） ====================

    /**
     * 原始提交无返回值任务（按池配置绑核）。
     *
     * @param task 任务
     * @return 底层 Future
     */
    public Future<?> submit(Runnable task) {
        return executor.submit(bound(task));
    }

    /**
     * 原始提交有返回值任务（按池配置绑核）。
     *
     * @param task 任务
     * @param <T>  结果类型
     * @return 底层 Future
     */
    public <T> Future<T> submit(Callable<T> task) {
        return executor.submit(boundCallable(task));
    }

    /**
     * 任务包一层亲和：任务帧内绑核，结束恢复。
     */
    private Runnable bound(Runnable task) {
        if (!affinity || affinityFlow.resolvedCpus().length == 0) {
            return task;
        }
        return () -> {
            boolean bound = affinityFlow.affinityBind();
            try {
                task.run();
            } finally {
                if (bound) {
                    affinityFlow.affinityUnbind();
                }
            }
        };
    }

    /**
     * 任务包一层亲和（有返回值版本）。
     */
    private <T> Callable<T> boundCallable(Callable<T> task) {
        if (!affinity || affinityFlow.resolvedCpus().length == 0) {
            return task;
        }
        return () -> {
            boolean bound = affinityFlow.affinityBind();
            try {
                return task.call();
            } finally {
                if (bound) {
                    affinityFlow.affinityUnbind();
                }
            }
        };
    }

    // ==================== 生命周期与度量 ====================

    /**
     * 底层执行器（定时池可直接强转 {@link ScheduledExecutorService}）。
     *
     * @return 执行器
     */
    public ExecutorService executor() {
        return executor;
    }

    /**
     * 定时执行器视图（仅 {@link ThreadPoolType#SCHEDULED} 非空）。
     *
     * @return 定时执行器，其它形态返回 {@code null}
     */
    public ScheduledExecutorService scheduled() {
        return executor instanceof ScheduledExecutorService scheduled ? scheduled : null;
    }

    /**
     * 当前池内线程数（仅 {@link ThreadPoolExecutor} 有值，其它形态返回 -1）。
     *
     * @return 线程数
     */
    public int poolSize() {
        return executor instanceof ThreadPoolExecutor pool ? pool.getPoolSize() : -1;
    }

    /**
     * 正在执行的任务数（仅 {@link ThreadPoolExecutor} 有值，其它返回 -1）。
     *
     * @return 活跃数
     */
    public int activeCount() {
        return executor instanceof ThreadPoolExecutor pool ? pool.getActiveCount() : -1;
    }

    /**
     * 排队任务数（仅 {@link ThreadPoolExecutor} 有值，其它返回 -1）。
     *
     * @return 队列长度
     */
    public int queueSize() {
        return executor instanceof ThreadPoolExecutor pool ? pool.getQueue().size() : -1;
    }

    /**
     * 已完成任务数（仅 {@link ThreadPoolExecutor} 有值，其它返回 -1）。
     *
     * @return 完成数
     */
    public long completedTaskCount() {
        return executor instanceof ThreadPoolExecutor pool ? pool.getCompletedTaskCount() : -1L;
    }

    /**
     * 池快照：一次性取名称/形态/线程数/活跃数/队列/完成数/历史最大线程数/关闭态。
     *
     * @return 不可变快照
     */
    public ThreadPoolStats stats() {
        if (executor instanceof ThreadPoolExecutor pool) {
            return new ThreadPoolStats(name, type, pool.getPoolSize(), pool.getActiveCount(),
                    pool.getQueue().size(), pool.getCompletedTaskCount(), pool.getLargestPoolSize(),
                    pool.isShutdown());
        }
        return new ThreadPoolStats(name, type, -1, -1, -1, -1L, -1, isShutdown());
    }

    /**
     * 运行时调整池容量（仅 {@link ThreadPoolExecutor} 生效）。
     *
     * <p>先把最大值抬到目标值再设核心值，避免「核心 &gt; 最大」被拒绝；缩容时顺序相反。</p>
     *
     * @param coreSize 目标核心线程数，&lt;1 表示不调整
     * @param maxSize  目标最大线程数，&lt;1 表示不调整
     * @return 调整成功返回 {@code true}；非 {@link ThreadPoolExecutor} 或非法值返回 {@code false}
     */
    public boolean resize(int coreSize, int maxSize) {
        if (!(executor instanceof ThreadPoolExecutor pool)) {
            return false;
        }
        try {
            if (maxSize >= 1 && coreSize >= 1) {
                pool.setMaximumPoolSize(Math.max(maxSize, coreSize));
                pool.setCorePoolSize(coreSize);
            } else if (coreSize >= 1) {
                // 只缩核心：先降最大到与核心一致（若原来更小则抬到核心）
                pool.setMaximumPoolSize(Math.max(pool.getMaximumPoolSize(), coreSize));
                pool.setCorePoolSize(coreSize);
            } else if (maxSize >= 1) {
                pool.setMaximumPoolSize(Math.max(maxSize, pool.getCorePoolSize()));
            } else {
                return false;
            }
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * 优雅关闭：不再接收新任务，等待已提交任务完成。
     */
    public void shutdown() {
        if (ownsExecutor) {
            executor.shutdown();
        }
    }

    /**
     * 立即关闭：中断在途任务，返回未执行的任务列表。
     *
     * @return 未执行任务
     */
    public List<Runnable> shutdownNow() {
        return ownsExecutor ? executor.shutdownNow() : Wraps.list();
    }

    /**
     * 等待终止。
     *
     * @param timeout 超时
     * @param unit    单位
     * @return 已终止返回 true
     * @throws InterruptedException 等待被中断
     */
    public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        return !ownsExecutor || executor.awaitTermination(timeout, unit);
    }

    /**
     * 是否已关闭。
     *
     * @return 已关闭返回 true（共享池恒 false）
     */
    public boolean isShutdown() {
        return ownsExecutor && executor.isShutdown();
    }

    /**
     * 是否已终止。
     *
     * @return 已终止返回 true（共享池恒 false）
     */
    public boolean isTerminated() {
        return ownsExecutor && executor.isTerminated();
    }

    /**
     * 关闭池（等价 {@link #shutdownNow()}；共享池不关闭）。
     */
    @Override
    public void close() {
        shutdownNow();
    }

    /**
     * 池名称。
     *
     * @return 名称
     */
    public String getName() {
        return name;
    }

    /**
     * 池形态。
     *
     * @return 形态
     */
    public ThreadPoolType getType() {
        return type;
    }

    @Override
    public String toString() {
        return "ThreadPool{" + name + ", type=" + type
                + ", poolSize=" + poolSize() + ", active=" + activeCount() + ", queue=" + queueSize() + "}";
    }
}
