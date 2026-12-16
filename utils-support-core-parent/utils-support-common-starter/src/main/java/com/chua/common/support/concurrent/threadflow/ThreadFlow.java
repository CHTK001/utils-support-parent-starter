package com.chua.common.support.concurrent.threadflow;
import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.function.NamedThreadFactory;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.utils.ThreadUtils;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.BinaryOperator;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * 线程统一门面：任务聚合执行、线程/线程池创建、线程作用域，全部走本类链式配置。
 *
 * <p><b>执行</b>：{@link #execute()} 默认<b>异步</b>，返回 {@link ThreadFlowTask}（可链式
 * {@code onNext/onError/onComplete/onProcess/onStart/onTaskStart}，再 {@code await()} 收口）；
 * {@link #executeSync()} 同步阻塞直接返回 {@link ThreadFlowResult}。执行受
 * {@link #cpus(int...)}/{@link #affinity(boolean)}（CPU 亲和）、{@link #strategy}/{@link #threshold}
 * （合并策略）、{@link #timeout}（单任务取结果超时）、{@link #maxConcurrent}（并发上限）影响，
 * {@link #aggregate}（beta）把成功结果折叠为单值。</p>
 *
 * <p><b>创建</b>：{@link #pool()} 进入池化构建器；也可直接用 {@link #buildPool()} /
 * {@link #buildCachedPool()} / {@link #buildVirtualPool()} / {@link #buildScheduledPool()} /
 * {@link #buildSingle()} / {@link #buildForkJoin()} 取池，用 {@link #buildThread}/{@link #buildVirtualThread}/
 * {@link #startThread}/{@link #startVirtualThread} 起线程。平台线程的任务帧内通过
 * {@link ThreadAffinityProvider} SPI 绑核（无实现时静默降级）。</p>
 *
 * <p><b>作用域</b>：{@link #scopeType(String)} / {@link #scope(String)} / {@link #openScope()} /
 * {@link #inScope(SupplierWithScope)}，实现经 {@link ThreadScopeProvider} SPI 按运行时版本自动切换
 * （{@code jdk25} 内置 ↔ {@code self} 自研）。</p>
 *
 * <pre>{@code
 * // 异步 + 回调
 * ThreadFlow.of("batch").strategy(ThreadStrategy.MAJORITY)
 *     .addCallable(() -> fetchA()).addCallable(() -> fetchB())
 *     .execute()
 *     .onNext((i, r) -> log.info("done {}", i))
 *     .onComplete(r -> log.info("success={}", r.isSuccess()))
 *     .await();
 *
 * // 同步
 * ThreadFlowResult<Object> r = ThreadFlow.of("batch").addTask(this::work).executeSync();
 * }</pre>
 *
 * @author CH
 * @since 2026/08/15
 */
public class ThreadFlow {

    /**
     * 流程名称
     */
    private final String name;

    /**
     * 执行器类型，默认虚拟线程
     */
    private ThreadExecutorType executorType = ThreadExecutorType.VIRTUAL;

    /**
     * 合并策略，默认全部成功
     */
    private ThreadStrategy strategy = ThreadStrategy.ALL_SUCCESS;

    /**
     * 阈值（N_FAIL / N_SUCCESS 为个数，SUCCESS_PERCENT 为百分数）
     */
    private int threshold = 1;

    /**
     * 超时时间，0 表示无限等待
     */
    private long timeout = 0;
    /**
     * 超时单位
     */
    private TimeUnit timeUnit = TimeUnit.MILLISECONDS;

    /**
     * 整体执行超时（毫秒），0 表示不限
     */
    private long overallTimeoutMillis = 0;

    /**
     * 是否透传链路追踪上下文（默认开启）
     */
    private boolean traceEnabled = true;

    /**
     * 并发上限，小于 1 表示不限
     */
    private int maxConcurrent = -1;

    /**
     * 数据汇总（beta）：把成功结果折叠为单值
     */
    private BinaryOperator<Object> aggregate;

    /**
     * 失败重试次数（不含首次），0 表示不重试
     */
    private int retryAttempts = 0;

    /**
     * 重试间隔（毫秒）
     */
    private long retryDelayMillis = 0L;

    /**
     * 是否启用 CPU 亲和，默认启用；关闭后即使配置了 CPU 编号也不绑核。
     */
    private boolean affinity = true;

    /**
     * 显式指定的逻辑 CPU 编号（从 0 开始）；{@code null} 表示未显式指定，
     * 创建时走 {@link CpuAffinityProvider} SPI 解析。
     */
    private int[] cpus;

    /**
     * 平台线程池大小，小于 1 表示未显式指定（按亲和 CPU 数 / 处理器数推导）。
     */
    private int poolSize = -1;

    /**
     * 线程是否守护线程，默认非守护。
     */
    private boolean daemon;

    /**
     * 线程作用域实现别名（显式指定时优先）；{@code null} 表示按版本自动切换
     * （{@link ThreadScopeProvider} SPI 首个可用实现）。
     */
    private String scopeType;

    /**
     * 显式注入的任务执行器；{@code null} 表示按模型自建并由执行器关闭。
     */
    private ExecutorService executor;

    /**
     * 流程级回调（{@code onXxx} 注册；直接字段，避免多实例监听器对象）
     */
    private Consumer<ThreadExecutor<?>> onStart;
    private IntConsumer onTaskStart;
    private BiConsumer<Integer, Object> onNext;
    private BiConsumer<Integer, Throwable> onError;
    private BiConsumer<Integer, Integer> onProcess;
    private Consumer<ThreadFlowResult<Object>> onComplete;

    /**
     * Runnable 任务列表
     */
    private final List<Runnable> runnableTasks = Wraps.list();

    /**
     * Callable 任务列表
     */
    private final List<Callable<Object>> callableTasks = Wraps.list();

    /**
     * 创建 ThreadFlow 实例
     * @param name name
     */
    private ThreadFlow(String name) {
        this.name = name;
    }

    /**
     * 创建 ThreadFlow 实例。
     *
     * @param name 流程名称
     * @return ThreadFlow 实例
     */
    public static ThreadFlow of(String name) {
        return new ThreadFlow(name);
    }

    // ==================== 执行参数 ====================

    /**
     * 设置执行器类型。
     *
     * @param type 执行器类型
     * @return this
     */
    public ThreadFlow executorType(ThreadExecutorType type) {
        this.executorType = type;
        return this;
    }

    /**
     * 注入外部任务执行器（池化对象绑定用）：注入后执行走该池，且不归本流程关闭。
     *
     * @param executor 外部执行器，不可为 {@code null}
     * @return this
     */
    public ThreadFlow executorService(ExecutorService executor) {
        return executor(executor);
    }

    /**
     * 注入外部任务执行器（同 {@link #executorService(ExecutorService)}）。
     *
     * @param executor 外部执行器，不可为 {@code null}
     * @return this
     */
    public ThreadFlow executor(ExecutorService executor) {
        if (executor == null) {
            throw new IllegalArgumentException("执行器不能为空");
        }
        this.executor = executor;
        return this;
    }

    /**
     * 设置合并策略。
     *
     * @param strategy 策略
     * @return this
     */
    public ThreadFlow strategy(ThreadStrategy strategy) {
        this.strategy = strategy;
        return this;
    }

    /**
     * 设置阈值（{@link ThreadStrategy#N_SUCCESS}/{@link ThreadStrategy#N_FAIL} 为个数，
     * {@link ThreadStrategy#SUCCESS_PERCENT} 为百分数 1~100）。
     *
     * @param threshold 阈值
     * @return this
     */
    public ThreadFlow threshold(int threshold) {
        this.threshold = threshold;
        return this;
    }

    /**
     * 设置单任务取结果超时（超时计为失败）。
     *
     * @param timeout 超时值，0 表示无限等待
     * @param unit    时间单位
     * @return this
     */
    public ThreadFlow timeout(long timeout, TimeUnit unit) {
        this.timeout = timeout;
        this.timeUnit = unit;
        return this;
    }

    /**
     * 设置整体执行超时（到点取消剩余任务，超时计入失败）。
     *
     * <p>与 {@link #timeout(long, TimeUnit)} 的单任务超时同时生效时取先到者。</p>
     *
     * @param overallTimeout 整体超时值，0 表示不限
     * @param unit           时间单位
     * @return this
     */
    public ThreadFlow overallTimeout(long overallTimeout, TimeUnit unit) {
        this.overallTimeoutMillis = overallTimeout <= 0 ? 0 : unit.toMillis(overallTimeout);
        return this;
    }

    /**
     * 开关链路追踪透传（默认开启）。
     *
     * <p>开启时把提交线程的追踪上下文带到任务执行线程；未装配追踪模块时无任何行为。</p>
     *
     * @param enabled {@code false} 表示本次执行不传播追踪上下文
     * @return this
     */
    public ThreadFlow trace(boolean enabled) {
        this.traceEnabled = enabled;
        return this;
    }

    /**
     * 设置最大并发数（&gt;0 生效），超过该数量的任务排队等待。
     *
     * @param maxConcurrent 并发上限
     * @return this
     */
    public ThreadFlow maxConcurrent(int maxConcurrent) {
        this.maxConcurrent = maxConcurrent;
        return this;
    }

    /**
     * 配置数据汇总（beta）：执行结束后把成功结果按给定函数逐个折叠为单值，
     * 通过 {@link ThreadFlowResult#getSummary()} 取用。
     *
     * @param aggregate 折叠函数（不可为 null），如 {@code Integer::sum} 求总和
     * @return this
     */
    public ThreadFlow aggregate(BinaryOperator<Object> aggregate) {
        this.aggregate = aggregate;
        return this;
    }

    // ==================== 回调（直接 onXxx） ====================

    /**
     * 整体开始回调。
     *
     * @param handler 回调，可为 {@code null}（取消注册）
     * @return this
     */
    public ThreadFlow onStart(Consumer<ThreadExecutor<?>> handler) {
        this.onStart = handler;
        return this;
    }

    /**
     * 单任务开始回调。
     *
     * @param handler 回调（任务下标），可为 {@code null}
     * @return this
     */
    public ThreadFlow onTaskStart(IntConsumer handler) {
        this.onTaskStart = handler;
        return this;
    }

    /**
     * 单任务成功回调。
     *
     * @param handler 回调（下标, 结果），可为 {@code null}
     * @return this
     */
    public ThreadFlow onNext(BiConsumer<Integer, Object> handler) {
        this.onNext = handler;
        return this;
    }

    /**
     * 单任务失败回调。
     *
     * @param handler 回调（下标, 异常），可为 {@code null}
     * @return this
     */
    public ThreadFlow onError(BiConsumer<Integer, Throwable> handler) {
        this.onError = handler;
        return this;
    }

    /**
     * 进度回调。
     *
     * @param handler 回调（已完成数, 总数），可为 {@code null}
     * @return this
     */
    public ThreadFlow onProcess(BiConsumer<Integer, Integer> handler) {
        this.onProcess = handler;
        return this;
    }

    /**
     * 整体完成回调（同步与异步路径都会触发）。
     *
     * @param handler 回调，可为 {@code null}
     * @return this
     */
    public ThreadFlow onComplete(Consumer<ThreadFlowResult<Object>> handler) {
        this.onComplete = handler;
        return this;
    }

    // ==================== 任务 ====================

    /**
     * 添加无返回值的任务。
     *
     * @param task 任务
     * @return this
     */
    public ThreadFlow addTask(Runnable task) {
        runnableTasks.add(task);
        return this;
    }

    /**
     * 添加有返回值的任务。
     *
     * @param task 任务
     * @return this
     */
    public ThreadFlow addCallable(Callable<?> task) {
        callableTasks.add((Callable<Object>) task);
        return this;
    }

    /**
     * 批量添加无返回值任务。
     *
     * @param tasks 任务集合，{@code null} 忽略
     * @return this
     */
    public ThreadFlow addTasks(java.util.Collection<? extends Runnable> tasks) {
        if (tasks != null) {
            for (Runnable task : tasks) {
                addTask(task);
            }
        }
        return this;
    }

    /**
     * 批量添加有返回值任务。
     *
     * @param tasks 任务集合，{@code null} 忽略
     * @return this
     */
    public ThreadFlow addCallables(java.util.Collection<? extends Callable<?>> tasks) {
        if (tasks != null) {
            for (Callable<?> task : tasks) {
                addCallable(task);
            }
        }
        return this;
    }

    /**
     * 对集合逐元素并行执行（每个元素一个任务）。
     *
     * @param items  元素集合，{@code null} 忽略
     * @param action 逐元素动作
     * @param <T>    元素类型
     * @return this
     */
    public <T> ThreadFlow forEach(java.lang.Iterable<T> items, java.util.function.Consumer<T> action) {
        if (items != null && action != null) {
            for (T item : items) {
                addTask(() -> action.accept(item));
            }
        }
        return this;
    }

    /**
     * 对集合逐元素并行映射（每个元素一个 Callable，结果进聚合列表）。
     *
     * @param items  元素集合，{@code null} 忽略
     * @param mapper 映射函数
     * @param <T>    元素类型
     * @param <R>    结果类型
     * @return this
     */
    public <T, R> ThreadFlow map(java.lang.Iterable<T> items, java.util.function.Function<T, R> mapper) {
        if (items != null && mapper != null) {
            for (T item : items) {
                addCallable(() -> mapper.apply(item));
            }
        }
        return this;
    }

    /**
     * 设置失败重试：每个任务失败后重跑，最多 {@code maxAttempts} 次（不含首次）。
     *
     * <p>重试发生在任务帧内（同一线程），仍受 {@link #timeout} 限制；
     * 重试用尽仍失败则该任务计为失败。默认不重试。</p>
     *
     * @param maxAttempts 最大重试次数，&lt;0 按 0 处理
     * @return this
     */
    public ThreadFlow retry(int maxAttempts) {
        this.retryAttempts = Math.max(0, maxAttempts);
        return this;
    }

    /**
     * 设置重试间隔（配合 {@link #retry(int)}）。
     *
     * @param delay 间隔，0 表示立即重试
     * @param unit  时间单位
     * @return this
     */
    public ThreadFlow retryDelay(long delay, TimeUnit unit) {
        this.retryDelayMillis = Math.max(0L, unit.toMillis(delay));
        return this;
    }

    // ==================== 亲和 / 线程配置 ====================

    /**
     * 设置是否启用 CPU 亲和，默认启用。关闭后即使配置了 CPU 编号也不绑核（降级路径）。
     *
     * @param affinity 是否启用亲和绑核
     * @return this
     */
    public ThreadFlow affinity(boolean affinity) {
        this.affinity = affinity;
        return this;
    }

    /**
     * 指定本流程绑定的逻辑 CPU 编号集合（从 0 开始）。
     *
     * <p>显式指定优先于 {@link CpuAffinityProvider} SPI 解析；传入空数组表示
     * 显式清空（不绑核），与 {@link #affinity(boolean)} 关闭等效取其一即可。
     * 编号自动去重、升序，负数将被拒绝（抛 {@link IllegalArgumentException}）。</p>
     *
     * @param cpus 逻辑 CPU 编号，可变参数（可为空）
     * @return this
     */
    public ThreadFlow cpus(int... cpus) {
        if (cpus == null || cpus.length == 0) {
            this.cpus = new int[0];
            return this;
        }
        java.util.SortedSet<Integer> sorted = new java.util.TreeSet<>();
        for (int cpu : cpus) {
            if (cpu < 0) {
                throw new IllegalArgumentException("逻辑 CPU 编号不能为负数: " + cpu);
            }
            sorted.add(cpu);
        }
        int[] copy = new int[sorted.size()];
        int index = 0;
        for (Integer cpu : sorted) {
            copy[index++] = cpu;
        }
        this.cpus = copy;
        return this;
    }

    /**
     * 设置平台线程池大小（核心 = 最大）。小于 1 抛 {@link IllegalArgumentException}；
     * 未调用本方法时按 {@link ThreadUtils#processor()} 或亲和 CPU 数推导。
     *
     * @param poolSize 线程池大小
     * @return this
     */
    public ThreadFlow poolSize(int poolSize) {
        if (poolSize < 1) {
            throw new IllegalArgumentException("线程池大小必须为正数: " + poolSize);
        }
        this.poolSize = poolSize;
        return this;
    }

    /**
     * 设置线程是否守护线程。仅对平台线程 / 平台线程池生效，虚拟线程无此概念。
     *
     * @param daemon 是否守护
     * @return this
     */
    public ThreadFlow daemon(boolean daemon) {
        this.daemon = daemon;
        return this;
    }

    /**
     * 解析本流程实际生效的逻辑 CPU 编号集合。
     *
     * <p>优先级：{@link #affinity(boolean)} 关闭 → 空集；显式 {@link #cpus(int...)}
     * → 原值（可为空集）；否则走 {@link CpuAffinityProvider} SPI（按优先级取首个
     * 可用实现）。SPI 无实现或未配置时为空集，表示不绑核。</p>
     *
     * @return 逻辑 CPU 编号数组，不会为 {@code null}
     */
    int[] resolvedCpus() {
        if (!affinity) {
            return new int[0];
        }
        if (cpus != null) {
            return cpus;
        }
        ServiceProvider<CpuAffinityProvider> provider = ServiceProvider.of(CpuAffinityProvider.class);
        if (provider == null) {
            return new int[0];
        }
        CpuAffinityProvider configProvider = provider.getPriority();
        if (configProvider == null) {
            return new int[0];
        }
        try {
            int[] resolved = configProvider.cpus();
            return resolved == null ? new int[0] : resolved;
        } catch (Throwable ignored) {
            // 配置 SPI 解析失败按不绑核降级，不阻断流程执行
            return new int[0];
        }
    }

    /**
     * 解析平台线程池大小：显式 {@link #poolSize(int)} 优先，
     * 其次亲和 CPU 数（亲和时每核一线程），最后 {@link ThreadUtils#processor()}。
     *
     * @return 线程池大小（至少 1）
     */
    int resolvedPoolSize() {
        if (poolSize >= 1) {
            return poolSize;
        }
        int[] bound = resolvedCpus();
        if (bound.length > 0) {
            return bound.length;
        }
        return Math.max(1, ThreadUtils.processor());
    }

    /**
     * 按当前链式配置创建线程工厂（平台线程）。
     *
     * @return 平台线程工厂
     */
    ThreadFactory threadFactory() {
        return new NamedThreadFactory(name, daemon);
    }

    /**
     * 绑核钩子：任务开始时调用。在当前线程绑定 {@link #resolvedCpus()} 命中的集合。
     *
     * @return 是否已真正绑核
     */
    boolean affinityBind() {
        int[] bound = resolvedCpus();
        if (bound.length == 0) {
            return false;
        }
        ThreadAffinityProvider provider = threadAffinityProvider();
        if (provider == null) {
            return false;
        }
        try {
            return provider.bindCurrent(bound);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 解绑钩子：任务结束时调用，恢复调用前的掩码。
     */
    void affinityUnbind() {
        ThreadAffinityProvider provider = threadAffinityProvider();
        if (provider == null) {
            return;
        }
        try {
            provider.unbindCurrent();
        } catch (Throwable ignored) {
            // 解绑失败不影响任务结果，仅记录在实现层
        }
    }

    /**
     * 取线程亲和能力实现（按优先级），不可用时返回 {@code null}（降级不绑核）。
     *
     * @return 能力实现或 {@code null}
     */
    private ThreadAffinityProvider threadAffinityProvider() {
        ServiceProvider<ThreadAffinityProvider> serviceProvider = ServiceProvider.of(ThreadAffinityProvider.class);
        if (serviceProvider == null) {
            return null;
        }
        ThreadAffinityProvider provider = serviceProvider.getPriority();
        if (provider == null) {
            return null;
        }
        try {
            return provider.available() ? provider : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ==================== 池化构建器 ====================

    /**
     * 进入池化构建器：链式配置类型/线程数/队列/回收/守护/亲和/策略/超时/汇总后 {@code build()}。
     *
     * @return 池化构建器
     */
    public ThreadPoolBuilder pool() {
        return new ThreadPoolBuilder(name);
    }

    /**
     * 按当前链式配置创建平台线程池（核心 = 最大 = {@link #resolvedPoolSize()}，无界队列）。
     *
     * @return 平台线程池（调用方负责关闭）
     */
    public ExecutorService buildPool() {
        int size = resolvedPoolSize();
        return new ThreadPoolExecutor(size, size, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(), threadFactory());
    }

    /**
     * 按当前链式配置创建定时线程池（{@link ScheduledThreadPoolExecutor}）。
     *
     * @return 定时线程池（调用方负责关闭）
     */
    public ScheduledExecutorService buildScheduledPool() {
        int size = resolvedPoolSize();
        return new ScheduledThreadPoolExecutor(size, threadFactory());
    }

    /**
     * 按当前链式配置创建缓存线程池（核心 0，最大无界，60s 空闲回收，同步队列）。
     *
     * @return 缓存线程池（调用方负责关闭）
     */
    public ExecutorService buildCachedPool() {
        return new ThreadPoolExecutor(0, Integer.MAX_VALUE, 60L, TimeUnit.SECONDS,
                new SynchronousQueue<>(), threadFactory());
    }

    /**
     * 按当前链式配置创建虚拟线程池（每任务一虚拟线程，本模型不绑核）。
     *
     * @return 虚拟线程执行器（调用方负责关闭）
     */
    public ExecutorService buildVirtualPool() {
        return ThreadUtils.newVirtualThreadPerTaskExecutor(threadFactory());
    }

    /**
     * 按当前链式配置创建单线程执行器（1 工作线程，无界队列）。
     *
     * @return 单线程执行器（调用方负责关闭）
     */
    public ExecutorService buildSingle() {
        return new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(), threadFactory());
    }

    /**
     * 按当前链式配置取 ForkJoin 公共池（共享单例，不负责关闭）。
     *
     * @return ForkJoin 公共池
     */
    public ExecutorService buildForkJoin() {
        return ForkJoinPool.commonPool();
    }

    /**
     * 按当前链式配置创建平台线程（未启动）。
     *
     * @param task 任务
     * @return 未启动的线程
     */
    public Thread buildThread(Runnable task) {
        return threadFactory().newThread(() -> {
            boolean bound = affinityBind();
            try {
                task.run();
            } finally {
                if (bound) {
                    affinityUnbind();
                }
            }
        });
    }

    /**
     * 按当前链式配置创建虚拟线程（未启动，本模型不绑核）。
     *
     * @param task 任务
     * @return 未启动的虚拟线程
     */
    public Thread buildVirtualThread(Runnable task) {
        return Thread.ofVirtual().name(name).unstarted(task);
    }

    /**
     * 按当前链式配置创建并启动平台线程。
     *
     * @param task 任务
     * @return 已启动的线程
     */
    public Thread startThread(Runnable task) {
        Thread thread = buildThread(task);
        thread.start();
        return thread;
    }

    /**
     * 按当前链式配置创建并启动虚拟线程。
     *
     * @param task 任务
     * @return 已启动的虚拟线程
     */
    public Thread startVirtualThread(Runnable task) {
        return Thread.ofVirtual().name(name).start(task);
    }

    // ==================== 作用域 ====================

    /**
     * 指定线程作用域实现别名（显式指定时优先，如 {@code "jdk25"} / {@code "self"}）。
     *
     * @param scopeType 作用域实现别名，不可为 {@code null}
     * @return this
     */
    public ThreadFlow scopeType(String scopeType) {
        if (scopeType == null || scopeType.isBlank()) {
            throw new IllegalArgumentException("作用域实现别名不能为空");
        }
        this.scopeType = scopeType.trim();
        return this;
    }

    /**
     * 按别名打开线程作用域（{@code scopeType(alias).openScope()} 的简写）。
     *
     * @param alias 作用域实现别名
     * @return 已打开的作用域
     */
    public ThreadScope scope(String alias) {
        return scopeType(alias).openScope();
    }

    /**
     * 按当前链式配置打开线程作用域。
     *
     * @return 已打开的作用域（调用方负责 {@code close()}）
     */
    public ThreadScope openScope() {
        ThreadScopeProvider provider = resolveScopeProvider();
        ExecutorService effectiveExecutor = executor;
        if (effectiveExecutor == null && executorType == ThreadExecutorType.PLATFORM) {
            effectiveExecutor = buildPool();
        }
        ThreadFactory factory = executorType == ThreadExecutorType.PLATFORM || effectiveExecutor != null
                ? null : threadFactory();
        return provider.open(name, effectiveExecutor, factory, strategy, threshold, listenerAdapter());
    }

    /**
     * 解析生效的作用域提供者：显式别名优先，否则按优先级取首个可用实现。
     *
     * @return 作用域提供者
     */
    private ThreadScopeProvider resolveScopeProvider() {
        ServiceProvider<ThreadScopeProvider> serviceProvider = ServiceProvider.of(ThreadScopeProvider.class);
        if (serviceProvider == null) {
            throw new IllegalStateException("无 ThreadScopeProvider SPI，请引入 utils-support-common-starter");
        }
        if (scopeType != null) {
            ThreadScopeProvider named = serviceProvider.getExtension(scopeType);
            if (named == null) {
                throw new IllegalStateException("未注册的作用域实现别名: " + scopeType
                        + "（已注册：" + serviceProvider.getExtensions() + "）");
            }
            return named;
        }
        ThreadScopeProvider priority = serviceProvider.getPriority();
        if (priority != null) {
            try {
                if (priority.available()) {
                    return priority;
                }
            } catch (Throwable ignored) {
                // 判活失败按不可用处理，继续找下一个
            }
        }
        for (ThreadScopeProvider candidate : serviceProvider.collect()) {
            try {
                if (candidate.available()) {
                    return candidate;
                }
            } catch (Throwable ignored) {
                // 判活失败跳过
            }
        }
        throw new IllegalStateException("无可用的 ThreadScopeProvider 实现（已注册："
                + serviceProvider.getExtensions() + "）");
    }

    /**
     * 按当前链式配置创建自定义作用域并执行给定体。
     *
     * @param body 作用域体
     * @param <T>  返回值类型
     * @return 作用域体返回值
     * @throws Exception 作用域体异常
     */
    public <T> T inScope(SupplierWithScope<T> body) throws Exception {
        try (ThreadScope scope = openScope()) {
            return body.apply(scope);
        }
    }

    /**
     * 作用域体接口。
     */
    @FunctionalInterface
    public interface SupplierWithScope<T> {

        /**
         * 在已打开的作用域内执行。
         *
         * @param scope 已打开的作用域
         * @return 返回值
         * @throws Exception 作用域异常
         */
        T apply(ThreadScope scope) throws Exception;
    }

    // ==================== 执行 ====================

    /**
     * 异步执行（默认入口）：立即返回句柄，业务在句柄上注册 {@code onXxx} 或用 {@code await()} 收口。
     *
     * @return 异步执行句柄
     */
    public ThreadFlowTask execute() {
        ThreadFlowTask task = new ThreadFlowTask(name);
        ThreadFlowListener flowListener = listenerAdapter();
        ThreadFlowListener taskListener = task.asListener();
        ThreadFlowListener composite = listener(flowListener, taskListener);
        task.start(() -> executeInternal(composite));
        return task;
    }

    /**
     * 同步执行：阻塞到全部任务按策略收口，直接返回聚合结果。
     *
     * @return 聚合结果
     * @throws Exception 执行异常
     */
    public ThreadFlowResult<Object> executeSync() throws Exception {
        return executeInternal(listenerAdapter());
    }

    /**
     * 用给定监听器执行一遍同步逻辑（异步路径复用同一实现）。
     *
     * @param listener 监听器，可为 {@code null}
     * @return 聚合结果
     * @throws Exception 执行异常
     */
    private ThreadFlowResult<Object> executeInternal(ThreadFlowListener listener) throws Exception {
        AbstractThreadExecutor executorImpl = createExecutor();
        try {
            if (listener != null) {
                executorImpl.listener(listener);
            }
            for (Runnable r : runnableTasks) {
                executorImpl.addCallable(wrapRetry(() -> {
                    r.run();
                    return null;
                }));
            }
            for (Callable<Object> c : callableTasks) {
                executorImpl.addCallable(wrapRetry(c));
            }
            return withSummary(executorImpl.execute());
        } finally {
            executorImpl.close();
        }
    }

    /**
     * 按 {@link #retry(int)}/{@link #retryDelay(long, TimeUnit)} 包装任务：失败后原地重试。
     *
     * @param task 原始任务
     * @return 带重试的任务（未配置重试时原样返回）
     */
    private Callable<Object> wrapRetry(Callable<Object> task) {
        final int attempts = retryAttempts;
        if (attempts <= 0) {
            return task;
        }
        final long delay = retryDelayMillis;
        return () -> {
            Throwable last = null;
            for (int i = 0; i <= attempts; i++) {
                try {
                    return task.call();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw e;
                } catch (Throwable e) {
                    last = e;
                    if (i < attempts && delay > 0) {
                        try {
                            Thread.sleep(delay);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw interrupted;
                        }
                    }
                }
            }
            throw last instanceof Exception exception ? exception : new IllegalStateException(last);
        };
    }

    /**
     * 数据汇总（beta）：把成功结果按 {@link #aggregate} 折叠进结果。
     *
     * @param result 原始结果
     * @return 带 summary 的结果（未配置汇总或结果为空时原样返回）
     */
    private ThreadFlowResult<Object> withSummary(ThreadFlowResult<Object> result) {
        BinaryOperator<Object> folder = aggregate;
        if (folder == null || result.getResults().isEmpty()) {
            return result;
        }
        Object acc = null;
        for (Object value : result.getResults()) {
            acc = acc == null ? value : folder.apply(acc, value);
        }
        return new ThreadFlowResult<>(result.isSuccess(), result.getResults(), result.getErrors(),
                result.getTotalCount(), result.getSuccessCount(), result.getFailCount(),
                result.getCostMillis(), result.getStrategy(), acc);
    }

    /**
     * 转为执行器可用的监听器（供作用域 SPI 传参；调用方用 {@code onXxx} 即可）。
     *
     * @return 监听器；未注册任何回调时返回 {@code null}
     */
    ThreadFlowListener listenerAdapter() {
        if (onStart == null && onTaskStart == null && onNext == null
                && onError == null && onProcess == null && onComplete == null) {
            return null;
        }
        return new ThreadFlowListener() {
            @Override
            public void onStart(ThreadExecutor<?> executorImpl) {
                safe(onStart == null ? null : () -> onStart.accept(executorImpl));
            }

            @Override
            public void onTaskStart(int index) {
                safe(onTaskStart == null ? null : () -> onTaskStart.accept(index));
            }

            @Override
            public void onNext(int index, Object result) {
                safe(onNext == null ? null : () -> onNext.accept(index, result));
            }

            @Override
            public void onError(int index, Throwable error) {
                safe(onError == null ? null : () -> onError.accept(index, error));
            }

            @Override
            public void onProcess(int completed, int total) {
                safe(onProcess == null ? null : () -> onProcess.accept(completed, total));
            }

            @Override
            public void onComplete(ThreadFlowResult<?> result) {
                if (onComplete != null) {
                    @SuppressWarnings("unchecked")
                    ThreadFlowResult<Object> typed = (ThreadFlowResult<Object>) result;
                    safe(() -> onComplete.accept(typed));
                }
            }
        };
    }

    /**
     * 组合两个监听器（流程级先、句柄级后）。
     */
    private ThreadFlowListener listener(ThreadFlowListener first, ThreadFlowListener second) {
        if (first == null) {
            return second;
        }
        if (second == null) {
            return first;
        }
        return new ThreadFlowListener() {
            @Override
            public void onStart(ThreadExecutor<?> executorImpl) {
                first.onStart(executorImpl);
                second.onStart(executorImpl);
            }

            @Override
            public void onTaskStart(int index) {
                first.onTaskStart(index);
                second.onTaskStart(index);
            }

            @Override
            public void onNext(int index, Object result) {
                first.onNext(index, result);
                second.onNext(index, result);
            }

            @Override
            public void onError(int index, Throwable error) {
                first.onError(index, error);
                second.onError(index, error);
            }

            @Override
            public void onProcess(int completed, int total) {
                first.onProcess(completed, total);
                second.onProcess(completed, total);
            }

            @Override
            public void onComplete(ThreadFlowResult<?> result) {
                first.onComplete(result);
                second.onComplete(result);
            }
        };
    }

    /**
     * 回调异常不影响执行。
     */
    private void safe(Runnable action) {
        if (action == null) {
            return;
        }
        try {
            action.run();
        } catch (Throwable ignored) {
            // 回调异常吞掉，业务结论以 ThreadFlowResult 为准
        }
    }

    /**
     * 根据 executorType / 注入执行器创建对应的执行器。
     *
     * @return 执行器实例
     */
    private AbstractThreadExecutor createExecutor() {
        // 注入的外部执行器优先：绑定池化对象时，任务必须跑在该池上
        AbstractThreadExecutor created;
        if (executor != null) {
            created = new PlatformThreadExecutor(strategy, threshold, timeout, timeUnit, maxConcurrent,
                    executor, affinityHook(), false);
        } else {
            created = switch (executorType) {
                case PLATFORM -> {
                    int size = resolvedPoolSize();
                    yield new PlatformThreadExecutor(strategy, threshold, timeout, timeUnit, maxConcurrent,
                            new ThreadPoolExecutor(size, size, 0L, TimeUnit.MILLISECONDS,
                                    new LinkedBlockingQueue<>(), threadFactory()),
                            affinityHook(), true);
                }
                case VIRTUAL -> new VirtualThreadExecutor(strategy, threshold, timeout, timeUnit, maxConcurrent);
                case REACTIVE -> new ReactiveThreadExecutor(strategy, threshold, timeout, timeUnit, maxConcurrent);
                case SYNC -> new SyncThreadExecutor(strategy, threshold, timeout, timeUnit);
            };
        }
        // 整体超时与追踪透传作用于所有执行器，语义由基类统一实现
        created.overallTimeout(overallTimeoutMillis);
        return created.trace(traceEnabled);
    }

    /**
     * 构建绑核钩子（任务帧内调用）。
     *
     * @return 钩子实例
     */
    private AffinityHook affinityHook() {
        return new AffinityHook() {
            @Override
            public boolean bind() {
                return affinityBind();
            }

            @Override
            public void unbind() {
                affinityUnbind();
            }
        };
    }
}
