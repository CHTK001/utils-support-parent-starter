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
import java.util.function.Supplier;

/**
 * 线程流程门面，提供链式 API 配置并发执行策略。
 *
 * <p>支持四种执行器类型：
 * <ul>
 *     <li>{@link ThreadExecutorType#PLATFORM}：平台线程池</li>
 *     <li>{@link ThreadExecutorType#VIRTUAL}：虚拟线程</li>
 *     <li>{@link ThreadExecutorType#REACTIVE}：响应式异步</li>
 *     <li>{@link ThreadExecutorType#SYNC}：同步顺序执行</li>
 * </ul>
 * </p>
 *
 * <p>本类同时是线程与线程池的统一创建门面：{@link #cpus(int...)} 指定逻辑 CPU 编号
 * （未显式指定时走 {@link CpuAffinityProvider} SPI 解析，默认实现读系统属性
 * {@code chua.threadflow.cpus}），{@link #buildPool()} / {@link #buildCachedPool()} /
 * {@link #buildVirtualPool()} / {@link #buildScheduledPool()} / {@link #buildSingle()} /
 * {@link #buildForkJoin()} / {@link #buildThread(Runnable)} / {@link #startThread(Runnable)}
 * 按当前链式配置创建池与线程；平台线程池的线程经 {@link ThreadAffinityProvider} SPI
 * 绑核（无实现时降级为不绑核，任务照常执行）。虚拟线程、响应式与同步执行不绑核
 * （虚拟线程无固定载体线程，绑核无意义）。创建一律经本类，不再直调
 * {@code ThreadUtils} / {@code Executors}；{@code ThreadUtils} 保留为亲和钩子与
 * 处理器数口径的统一来源，不另维护第二套创建代码。</p>
 *
 * <p>线程作用域走 {@link #scopeType}/{@link #scope}/{@link #openScope()}：
 * 作用域实现经 {@link ThreadScopeProvider} SPI 按运行时版本自动切换
 * （JDK25 内置实现优先，低版本回落自研实现），策略枚举 {@link ThreadStrategy}
 * 与回调 {@link ThreadFlowListener} 在作用域契约层统一。</p>
 *
 * <pre>{@code
 * ThreadFlow.of("example")
 *     .executorType(ThreadExecutorType.VIRTUAL)
 *     .strategy(ThreadStrategy.ANY_SUCCESS)
 *     .addTask(() -> System.out.println("task1"))
 *     .addCallable(() -> "result")
 *     .execute();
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
     * 阈值（用于 N_FAIL / N_SUCCESS）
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
     * 并发上限，小于 1 表示不限
     */
    private int maxConcurrent = -1;

    /**
     * 生命周期事件回调
     */
    private ThreadFlowListener listener;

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
     * 显式注入的任务执行器（作用域/兼容层用）；{@code null} 表示按模型自建并由作用域关闭。
     */
    private ExecutorService executor;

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
     * 注入外部任务执行器（兼容层专用，见 {@link #executor(ExecutorService)}）。
     * 位置紧邻 executorType 便于链式阅读；重复注入以最后一次为准。
     *
     * @param executor 外部执行器，不可为 {@code null}
     * @return this
     */
    public ThreadFlow executorService(ExecutorService executor) {
        return executor(executor);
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
     * 设置阈值（用于 N_FAIL / N_SUCCESS）。
     *
     * @param threshold 阈值
     * @return this
     */
    public ThreadFlow threshold(int threshold) {
        this.threshold = threshold;
        return this;
    }

    /**
     * 设置超时时间。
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
     * 设置最大并发数（>0 生效），超过该数量的任务排队等待。
     *
     * @param maxConcurrent 并发上限
     * @return this
     */
    public ThreadFlow maxConcurrent(int maxConcurrent) {
        this.maxConcurrent = maxConcurrent;
        return this;
    }

    /**
     * 注册生命周期事件回调。
     *
     * @param listener 事件回调，见 {@link ThreadFlowListener}
     * @return this
     */
    public ThreadFlow listener(ThreadFlowListener listener) {
        this.listener = listener;
        return this;
    }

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
     * <p>工厂创建的线程在启动前不做处理，绑核通过包装任务实现：
     * 绑核在任务帧内执行（见 {@link #affinityBind()}），线程本身不预绑，
     * 这样线程池复用 / 切换任务时绑核状态始终随任务走，不会污染下一个任务。</p>
     *
     * @return 平台线程工厂
     */
    ThreadFactory threadFactory() {
        return new NamedThreadFactory(name, daemon);
    }

    /**
     * 绑核钩子：任务开始时调用。在当前线程绑定 {@link #resolvedCpus()} 命中的集合。
     *
     * <p>SPI 无实现 / 不可用 / 绑核失败时静默降级（任务照常执行），返回 {@code false}；
     * 成功返回 {@code true}，任务结束时应配对调用 {@link #affinityUnbind()}。</p>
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

    /**
     * 按当前链式配置创建平台线程池（核心 = 最大 = {@link #resolvedPoolSize()}，
     * 无界队列，绑核在任务帧内按 {@link #affinityBind()} 执行）。
     *
     * <p>仅当执行器类型为 {@link ThreadExecutorType#PLATFORM} 时任务真正走该池；
     * 本方法独立于 {@link #execute()}，可直接取池提交自有任务。</p>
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
     * 绑核在任务帧内按 {@link #affinityBind()} 执行，与 {@link #buildPool()} 同口径。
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
     * <p>亲和配置在本池上不生效（虚拟线程无固定载体），{@link #cpus(int...)} 仅记录不缚绑。</p>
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
     * <p>虚拟线程执行器下本方法仍创建平台线程（绑核需要真实载体线程）；
     * 亲和绑核在线程运行任务帧内完成，见 {@link AbstractThreadExecutor}。</p>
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
     * 按当前链式配置创建并启动平台线程（建后即 {@code start()}）。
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
     * 按当前链式配置创建并启动虚拟线程（建后即启动）。
     *
     * @param task 任务
     * @return 已启动的虚拟线程
     */
    public Thread startVirtualThread(Runnable task) {
        return Thread.ofVirtual().name(name).start(task);
    }

    /**
     * 指定线程作用域实现别名（显式指定时优先，如 {@code "jdk25"} / {@code "self"}）。
     *
     * <p>未调用本方法时按 {@link ThreadScopeProvider} SPI 自动切换：
     * 首个 {@link ThreadScopeProvider#available()} 为真的实现（JDK25 为高优先级）。</p>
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
     * 按别名打开线程作用域（{@link #scopeType(String)} 的显式入口，等价于
     * {@code scopeType(alias).openScope()}）。
     *
     * @param alias 作用域实现别名，如 {@code "jdk25"} / {@code "self"}
     * @return 已打开的作用域（调用方负责 {@code close()}）
     */
    public ThreadScope scope(String alias) {
        return scopeType(alias).openScope();
    }

    /**
     * 按当前链式配置打开线程作用域。
     *
     * <p>实现选择：显式 {@link #scopeType(String)} 优先，否则经
     * {@link ThreadScopeProvider} SPI 取首个可用实现（按版本自动切换：
     * JDK25 内置 ↔ 自研）。策略用 {@link #strategy}/{@link #threshold}，
     * 回调用 {@link #listener}，线程模型用 {@link #executorType}（PLATFROM 走
     * 平台池并绑核，其余走虚拟线程池）；作用域内亲和仅在平台模型生效。</p>
     *
     * @return 已打开的作用域（调用方负责 {@code close()}）
     */
    /**
     * 注入外部任务执行器（兼容层用）：作用域不再自建池，外部池不归作用域关闭。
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

    public ThreadScope openScope() {
        ThreadScopeProvider provider = resolveScopeProvider();
        ExecutorService effectiveExecutor = executor;
        if (effectiveExecutor == null && executorType == ThreadExecutorType.PLATFORM) {
            // 平台作用域：自建绑核池并注入（作用域 close 时一并关闭）
            effectiveExecutor = buildPool();
        }
        ThreadFactory factory = executorType == ThreadExecutorType.PLATFORM || effectiveExecutor != null
                ? null : threadFactory();
        return provider.open(name, effectiveExecutor, factory, strategy, threshold, listener);
    }

    /**
     * 解析生效的作用域提供者：显式别名优先，否则按优先级取首个可用实现。
     *
     * @return 作用域提供者
     * @throws IllegalStateException 显式别名未注册或无可用实现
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
        // 首个不可用时枚举全部取首个可用（低版本回落 self）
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
     * 按当前链式配置创建自定义作用域并执行给定体（try-with-resources 收口的语法糖）。
     *
     * @param body 作用域体（在作用域内 fork 并自行 join）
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
     * 作用域体接口（{@link #inScope(SupplierWithScope)} 入参）。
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

    /**
     * 执行所有任务并返回聚合结果。
     *
     * @return 执行结果 {@link ThreadFlowResult}
     * @throws Exception 执行异常
     */
    public ThreadFlowResult<Object> execute() throws Exception {
        AbstractThreadExecutor executor = createExecutor();
        try {
            if (listener != null) {
                executor.listener(listener);
            }
            for (Runnable r : runnableTasks) {
                executor.addTask(r);
            }
            for (Callable<Object> c : callableTasks) {
                executor.addCallable(c);
            }
            return executor.execute();
        } finally {
            executor.close();
        }
    }

    /**
     * 根据 executorType 创建对应的执行器。
     *
     * @return 执行器实例
     */
    private AbstractThreadExecutor createExecutor() {
        return switch (executorType) {
            case PLATFORM -> {
                int size = resolvedPoolSize();
                yield new PlatformThreadExecutor(strategy, threshold, timeout, timeUnit, maxConcurrent,
                        new ThreadPoolExecutor(size, size, 0L, TimeUnit.MILLISECONDS,
                                new LinkedBlockingQueue<>(), threadFactory()),
                        affinityHook());
            }
            case VIRTUAL -> new VirtualThreadExecutor(strategy, threshold, timeout, timeUnit, maxConcurrent);
            case REACTIVE -> new ReactiveThreadExecutor(strategy, threshold, timeout, timeUnit, maxConcurrent);
            case SYNC -> new SyncThreadExecutor(strategy, threshold, timeout, timeUnit);
            default -> {
                // 兜底：未知执行器类型无法创建实例，直接失败并说明原因
                throw new IllegalStateException("未预期的取值: " + executorType);
            }
        };
    }

    /**
     * 构建绑核钩子（任务帧内调用），仅平台执行器使用。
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