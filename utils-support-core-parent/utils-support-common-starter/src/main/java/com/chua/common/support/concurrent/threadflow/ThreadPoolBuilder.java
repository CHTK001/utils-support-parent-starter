package com.chua.common.support.concurrent.threadflow;

import com.chua.common.support.utils.ThreadUtils;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BinaryOperator;

/**
 * 池化构建器：{@link ThreadFlow#pool()} 的返回值，链式配置后 {@link #build()} 出 {@link ThreadPool}。
 *
 * <p>可配置项覆盖池形态与执行语义：类型、核心/最大线程数、队列容量、空闲回收、
 * 守护线程、CPU 亲和、默认策略/阈值/超时/并发上限/数据汇总。
 * 构建出的 {@link ThreadPool} 会把执行语义（含亲和与策略）带到每一次 {@code execute}。</p>
 *
 * <pre>{@code
 * ThreadPool pool = ThreadFlow.of("svc").pool()
 *         .type(ThreadPoolType.FIXED)
 *         .coreSize(8).maxSize(16).queueCapacity(2000)
 *         .keepAlive(60, TimeUnit.SECONDS)
 *         .daemon(true)
 *         .cpus(0, 2).affinity(true)
 *         .strategy(ThreadStrategy.MAJORITY)
 *         .timeout(3, TimeUnit.SECONDS)
 *         .build();
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class ThreadPoolBuilder {

    /**
     * 池名称
     */
    private final String name;

    /**
     * 池形态，默认固定池
     */
    private ThreadPoolType type = ThreadPoolType.FIXED;

    /**
     * 核心线程数，<1 表示按处理器数推导
     */
    private int coreSize = -1;

    /**
     * 最大线程数，<1 表示等于核心数（固定）或按形态推导
     */
    private int maxSize = -1;

    /**
     * 队列容量，<1 表示无界
     */
    private int queueCapacity = -1;

    /**
     * 空闲回收时间（毫秒），<0 表示用默认值
     */
    private long keepAliveMillis = -1;

    /**
     * 是否守护线程
     */
    private boolean daemon;

    /**
     * 显式 CPU 编号
     */
    private int[] cpus;

    /**
     * 是否启用亲和
     */
    private boolean affinity = true;

    /**
     * 默认策略
     */
    private ThreadStrategy strategy = ThreadStrategy.ALL_SUCCESS;

    /**
     * 默认阈值
     */
    private int threshold = 1;

    /**
     * 默认单任务取结果超时（毫秒），0 表示不限
     */
    private long timeoutMillis = 0;

    /**
     * 默认并发上限，<1 表示不限
     */
    /**
     * 整体执行超时（毫秒），0 表示不限
     */
    private long overallTimeoutMillis = 0;

    /**
     * 是否透传链路追踪上下文（默认开启）
     */
    private boolean traceEnabled = true;

    private int maxConcurrent = -1;

    /**
     * 默认数据汇总（beta），可为 null
     */
    private BinaryOperator<Object> aggregate;

    ThreadPoolBuilder(String name) {
        this.name = name;
    }

    /**
     * 设置池形态。
     *
     * @param type 池形态
     * @return this
     */
    public ThreadPoolBuilder type(ThreadPoolType type) {
        this.type = type == null ? ThreadPoolType.FIXED : type;
        return this;
    }

    /**
     * 设置核心线程数（SCHEDULED 为调度线程数）。
     *
     * @param coreSize 核心线程数，&lt;1 时按处理器数推导
     * @return this
     */
    public ThreadPoolBuilder coreSize(int coreSize) {
        this.coreSize = coreSize;
        return this;
    }

    /**
     * 设置最大线程数（仅 FIXED 生效；CACHED 恒为无界）。
     *
     * @param maxSize 最大线程数，&lt;1 时等于核心数
     * @return this
     */
    public ThreadPoolBuilder maxSize(int maxSize) {
        this.maxSize = maxSize;
        return this;
    }

    /**
     * 设置队列容量（FIXED 生效；&lt;1 表示无界）。
     *
     * @param queueCapacity 队列容量
     * @return this
     */
    public ThreadPoolBuilder queueCapacity(int queueCapacity) {
        this.queueCapacity = queueCapacity;
        return this;
    }

    /**
     * 设置空闲线程回收时间（CACHED 生效，其它形态为 0 或按核心保持）。
     *
     * @param keepAlive 时间
     * @param unit      单位
     * @return this
     */
    public ThreadPoolBuilder keepAlive(long keepAlive, TimeUnit unit) {
        this.keepAliveMillis = unit.toMillis(keepAlive);
        return this;
    }

    /**
     * 设置线程是否守护线程（虚拟线程形态无此语义）。
     *
     * @param daemon 是否守护
     * @return this
     */
    public ThreadPoolBuilder daemon(boolean daemon) {
        this.daemon = daemon;
        return this;
    }

    /**
     * 指定绑定的逻辑 CPU 编号（多个自动去重升序，负数拒绝）。
     *
     * @param cpus 逻辑 CPU 编号
     * @return this
     */
    public ThreadPoolBuilder cpus(int... cpus) {
        if (cpus == null || cpus.length == 0) {
            this.cpus = new int[0];
            return this;
        }
        java.util.TreeSet<Integer> sorted = new java.util.TreeSet<>();
        for (int cpu : cpus) {
            if (cpu < 0) {
                throw new IllegalArgumentException("逻辑 CPU 编号不能为负数: " + cpu);
            }
            sorted.add(cpu);
        }
        int[] copy = new int[sorted.size()];
        int i = 0;
        for (Integer cpu : sorted) {
            copy[i++] = cpu;
        }
        this.cpus = copy;
        return this;
    }

    /**
     * 设置是否启用 CPU 亲和（默认启用；虚拟线程形态不生效）。
     *
     * @param affinity 是否启用
     * @return this
     */
    public ThreadPoolBuilder affinity(boolean affinity) {
        this.affinity = affinity;
        return this;
    }

    /**
     * 设置默认合并策略。
     *
     * @param strategy 策略
     * @return this
     */
    public ThreadPoolBuilder strategy(ThreadStrategy strategy) {
        this.strategy = strategy;
        return this;
    }

    /**
     * 设置默认阈值（N_SUCCESS/N_FAIL 为个数，SUCCESS_PERCENT 为百分数）。
     *
     * @param threshold 阈值
     * @return this
     */
    public ThreadPoolBuilder threshold(int threshold) {
        this.threshold = threshold;
        return this;
    }

    /**
     * 设置默认单任务取结果超时。
     *
     * @param timeout 超时，0 表示不限
     * @param unit    单位
     * @return this
     */
    public ThreadPoolBuilder timeout(long timeout, TimeUnit unit) {
        this.timeoutMillis = unit.toMillis(timeout);
        return this;
    }

    /**
     * 设置默认并发上限。
     *
     * @param maxConcurrent 并发上限，&lt;1 表示不限
     * @return this
     */
    /**
     * 设置整体执行超时（到点取消剩余任务并计失败）。
     *
     * @param overallTimeout 整体超时值，0 表示不限
     * @param unit           时间单位
     * @return this
     */
    public ThreadPoolBuilder overallTimeout(long overallTimeout, TimeUnit unit) {
        this.overallTimeoutMillis = overallTimeout <= 0 ? 0 : unit.toMillis(overallTimeout);
        return this;
    }

    /**
     * 开关链路追踪透传（默认开启，未装配追踪模块时无行为）。
     *
     * @param enabled {@code false} 表示本池任务不传播追踪上下文
     * @return this
     */
    public ThreadPoolBuilder trace(boolean enabled) {
        this.traceEnabled = enabled;
        return this;
    }

    /**
     * 设置最大并发数（&gt;0 生效）。
     *
     * @param maxConcurrent 并发上限
     * @return this
     */
    public ThreadPoolBuilder maxConcurrent(int maxConcurrent) {
        this.maxConcurrent = maxConcurrent;
        return this;
    }

    /**
     * 设置默认数据汇总（beta）：把成功结果逐个折叠为单值。
     *
     * @param aggregate 折叠函数（不可为 null）
     * @return this
     */
    public ThreadPoolBuilder aggregate(BinaryOperator<Object> aggregate) {
        this.aggregate = aggregate;
        return this;
    }

    /**
     * 构建线程池。
     *
     * @return 池化对象（调用方负责 {@link ThreadPool#close()}；FORK_JOIN 除外）
     */
    public ThreadPool build() {
        int size = coreSize >= 1 ? coreSize : Math.max(1, ThreadUtils.processor());
        int max = maxSize >= 1 ? maxSize : size;
        ThreadFactoryHolder factory = new ThreadFactoryHolder(name, daemon);
        ExecutorService executor;
        boolean owns;
        switch (type) {
            case CACHED -> {
                long keepAlive = keepAliveMillis >= 0 ? keepAliveMillis : 60_000L;
                executor = new ThreadPoolExecutor(0, Integer.MAX_VALUE, keepAlive, TimeUnit.MILLISECONDS,
                        new SynchronousQueue<>(), factory.get());
                owns = true;
            }
            case VIRTUAL -> {
                executor = ThreadUtils.newVirtualThreadPerTaskExecutor(factory.get());
                owns = true;
            }
            case SINGLE -> {
                executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                        new LinkedBlockingQueue<>(), factory.get());
                owns = true;
            }
            case SCHEDULED -> {
                ScheduledThreadPoolExecutor scheduled = new ScheduledThreadPoolExecutor(size, factory.get());
                if (keepAliveMillis > 0) {
                    scheduled.setKeepAliveTime(keepAliveMillis, TimeUnit.MILLISECONDS);
                    scheduled.allowCoreThreadTimeOut(true);
                }
                executor = scheduled;
                owns = true;
            }
            case FORK_JOIN -> {
                executor = ForkJoinPool.commonPool();
                owns = false;
            }
            default -> {
                long keepAlive = keepAliveMillis >= 0 ? keepAliveMillis : 0L;
                java.util.concurrent.BlockingQueue<Runnable> queue = queueCapacity >= 1
                        ? new LinkedBlockingQueue<>(queueCapacity)
                        : new LinkedBlockingQueue<>();
                executor = new ThreadPoolExecutor(size, Math.max(max, size), keepAlive, TimeUnit.MILLISECONDS,
                        queue, factory.get());
                owns = true;
            }
        }
        return new ThreadPool(name, type, executor, owns, affinity, cpus,
                strategy, threshold, timeoutMillis, maxConcurrent, aggregate,
                overallTimeoutMillis, traceEnabled);
    }

    /**
     * 线程工厂持有者：延迟到 build 时按名称与守护标志创建（避免构造期依赖 ThreadFlow）。
     */
    private static final class ThreadFactoryHolder {

        private final String name;
        private final boolean daemon;

        private ThreadFactoryHolder(String name, boolean daemon) {
            this.name = name;
            this.daemon = daemon;
        }

        private java.util.concurrent.ThreadFactory get() {
            return new com.chua.common.support.function.NamedThreadFactory(name, daemon);
        }
    }
}
