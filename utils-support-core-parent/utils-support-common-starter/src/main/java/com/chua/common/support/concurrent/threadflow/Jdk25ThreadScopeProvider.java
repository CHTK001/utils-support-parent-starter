package com.chua.common.support.concurrent.threadflow;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.function.NamedThreadFactory;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.spi.annotations.Spi;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * JDK 25 内置作用域实现（别名 {@code jdk25}，经反射桥调用）。
 *
 * <p>{@code StructuredTaskScope} 在 JDK 25 仍是预览特性：直接引用它的类文件
 * 带预览标记，未开 {@code --enable-preview} 时类加载直接
 * {@code UnsupportedClassVersionError}（SPI 扫描静默吞掉，整类不可见）。
 * 故本实现不直接 import 内置类型，全部经 {@link ReflectUtils} 反射调用，
 * 宿主未开预览开关时 {@link #available()} 判不可用并回落自研实现，
 * 开了预览开关则走内置作用域，两条路径同契约、同结果形状。</p>
 *
 * <p>策略映射与契约层统一：聚合结果与回调按 {@link ThreadStrategySupport}
 * 判定，不直接使用 {@code Joiner.result()} 形状；内置作用域的 {@code join()}
 * 只负责子任务调度、取消与收口等待。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi(value = "jdk25", order = 100)
public class Jdk25ThreadScopeProvider implements ThreadScopeProvider {

    /**
     * JDK 主版本门槛：内置 {@code StructuredTaskScope} 新 API 自 25 起可用。
     */
    static final int MIN_JDK_FEATURE = 25;

    /**
     * 内置作用域类名（反射加载，避免预览标记污染本类文件）。
     */
    static final String SCOPE_CLASS = "java.util.concurrent.StructuredTaskScope";

    /**
     * 当前运行时是否可用：主版本达标、内置类可加载且预览特性已启用。
     *
     * @return 可用返回 {@code true}
     */
    @Override
    public boolean available() {
        if (Runtime.version().feature() < MIN_JDK_FEATURE) {
            return false;
        }
        try {
            Class<?> scopeClass = ReflectUtils.loadClass(SCOPE_CLASS);
            // 预览特性未启用时类文件标记与运行时不一致会抛 UnsupportedClassVersionError（已在上方捕获面）
            // 再探 open 方法存在性做二次确认
            ReflectUtils.getMethod(scopeClass, "open");
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 打开 JDK25 内置作用域（反射桥构造）。
     *
     * @param name      作用域名称
     * @param executor  保留契约一致性（不直接用，任务经线程工厂起线程）
     * @param factory   线程工厂，可为 {@code null}
     * @param strategy  聚合策略
     * @param threshold 策略阈值
     * @param listener  生命周期回调，可为 {@code null}
     * @return 作用域实例
     */
    @Override
    public ThreadScope open(String name, ExecutorService executor, ThreadFactory factory,
                            ThreadStrategy strategy, int threshold, ThreadFlowListener listener) {
        ThreadFactory effectiveFactory = factory != null ? factory : new NamedThreadFactory(name);
        return new Jdk25ThreadScope(name, effectiveFactory, strategy, threshold, listener);
    }

    /**
     * 内置子任务 → Future 桥（反射读写状态，不直接引用预览类型）。
     *
     * <p>{@code Subtask.state()} 在 join 前为 UNAVAILABLE；桥的 {@code get()}
     * 轮询到落定后返回/抛错，与自研实现同语义。</p>
     */
    static final class SubtaskFuture implements Future<Object> {

        /**
         * JDK 子任务句柄（反射对象）
         */
        private final Object subtask;

        SubtaskFuture(Object subtask) {
            this.subtask = subtask;
        }

        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            return false;
        }

        @Override
        public boolean isCancelled() {
            return "UNAVAILABLE".equals(stateName());
        }

        @Override
        public boolean isDone() {
            return !"UNAVAILABLE".equals(stateName());
        }

        @Override
        public Object get() throws InterruptedException, ExecutionException {
            boolean done = awaitDone(Long.MAX_VALUE);
            if (!done) {
                throw new CancellationException("子任务未完成或已取消");
            }
            return resultOrThrow();
        }

        @Override
        public Object get(long timeout, TimeUnit unit) throws InterruptedException, ExecutionException, TimeoutException {
            if (!awaitDone(unit.toNanos(timeout))) {
                throw new TimeoutException("子任务在超时内未完成");
            }
            return resultOrThrow();
        }

        /**
         * 取值：成功返回结果，失败抛 ExecutionException 包原始异常。
         * 严格反射调用，失败直接透出（不静默返回 null 导致上层假挂死/假成功）。
         */
        private Object resultOrThrow() throws ExecutionException {
            String state = stateName();
            if ("FAILED".equals(state)) {
                Object error;
                try {
                    error = ReflectUtils.invokeInterfaceStrict(subtaskClass(), subtask, "exception", Object.class);
                } catch (Throwable ignored) {
                    error = null;
                }
                Throwable cause = error instanceof Throwable throwable ? throwable : null;
                throw new ExecutionException(cause != null ? cause : new IllegalStateException("子任务失败（无异常信息）"));
            }
            if ("UNAVAILABLE".equals(state)) {
                throw new CancellationException("子任务未完成或已取消");
            }
            try {
                return ReflectUtils.invokeInterfaceStrict(subtaskClass(), subtask, "get", Object.class);
            } catch (Throwable e) {
                throw new ExecutionException(e);
            }
        }

        /**
         * 当前状态名（SUCCESS / FAILED / UNAVAILABLE）。经接口句柄严格调用，定位失败时直接抛错而非伪装 UNAVAILABLE。
         */
        private String stateName() {
            try {
                Object state = ReflectUtils.invokeInterfaceStrict(subtaskClass(), subtask, "state", Object.class);
                return state == null ? "UNAVAILABLE" : state.toString();
            } catch (Throwable e) {
                throw new IllegalStateException("读取子任务状态失败", e);
            }
        }

        /**
         * 子任务接口类型（反射加载，避免预览标记污染本类文件）。
         */
        private static Class<?> subtaskClass() {
            try {
                return ReflectUtils.loadClass("java.util.concurrent.StructuredTaskScope$Subtask");
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException("未找到内置子任务类型", e);
            }
        }

        /**
         * 忙等轮询直到子任务落定或超时（带硬上限保护：无限等待也封顶 60s，防反射失败时假挂死）。
         *
         * @param nanos 等待上限（纳秒），{@code Long.MAX_VALUE} 表示取默认 60s 上限
         * @return 已落定返回 {@code true}
         */
        private boolean awaitDone(long nanos) throws InterruptedException {
            long effective = nanos == Long.MAX_VALUE ? TimeUnit.SECONDS.toNanos(60) : nanos;
            long deadline = System.nanoTime() + effective;
            while (!isDone()) {
                if (System.nanoTime() - deadline >= 0) {
                    throw new IllegalStateException("子任务 60s 内未落定（疑似内置作用域未真正调度，state 恒为 "
                            + stateName() + "）");
                }
                if (Thread.interrupted()) {
                    throw new InterruptedException();
                }
                Thread.yield();
            }
            return true;
        }
    }

    /**
     * JDK25 内置作用域（反射桥）。
     */
    static final class Jdk25ThreadScope implements ThreadScope {

        /**
         * 作用域名称
         */
        private final String name;

        /**
         * 聚合策略
         */
        private final ThreadStrategy strategy;

        /**
         * 策略阈值
         */
        private final int threshold;

        /**
         * 生命周期回调，可为 {@code null}
         */
        private final ThreadFlowListener listener;

        /**
         * 内置作用域句柄（反射对象）
         */
        private final Object scope;

        /**
         * 桥接句柄（提交顺序即下标顺序）
         */
        private final List<Future<Object>> handles = Wraps.list();

        /**
         * 成功子任务计数（供阈值收口）
         */
        private final AtomicInteger successSeen = new AtomicInteger();

        /**
         * 失败子任务计数（供阈值收口）
         */
        private final AtomicInteger failSeen = new AtomicInteger();

        /**
         * 是否已收口
         */
        private final AtomicBoolean finished = new AtomicBoolean(false);

        /**
         * 内置作用域类型（反射加载）
         */
        private final Class<?> scopeClass;

        Jdk25ThreadScope(String name, ThreadFactory factory, ThreadStrategy strategy, int threshold, ThreadFlowListener listener) {
            this.name = name;
            this.strategy = strategy;
            this.threshold = threshold;
            this.listener = listener;
            try {
                this.scopeClass = ReflectUtils.loadClass(SCOPE_CLASS);
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException("JDK 内置作用域不可用: " + SCOPE_CLASS, e);
            }
            Object joiner = createJoiner();
            Object configuration = createConfiguration(factory);
            String openDesc = describeOpenMethods();
            try {
                // 显式按 (Joiner, Function) 形参经 MethodHandle 查找，避免 getMethods 枚举选到其他重载
                java.lang.invoke.MethodHandle openHandle = findOpenHandle();
                this.scope = openHandle.invokeWithArguments(joiner, configuration);
            } catch (Throwable e) {
                throw new IllegalStateException("打开 JDK 内置作用域失败（已枚举 open 重载：" + openDesc + "）", e);
            }
            if (listener != null) {
                listener.onStart(null);
            }
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> Future<T> fork(Callable<T> task) {
            if (finished.get()) {
                throw new IllegalStateException("作用域已关闭，不能再提交子任务: " + name);
            }
            Object subtask;
            try {
                // fork 声明在公开 StructuredTaskScope 接口上、实现是包私有类：经接口句柄调用；
                // 实参显式转为 Callable 接口类型，避免与 fork(Runnable) 重载混淆
                subtask = ReflectUtils.invokeInterfaceStrict(scopeClass, scope, "fork", Object.class,
                        (Callable<Object>) task);
            } catch (Throwable e) {
                throw new IllegalStateException("fork 子任务失败（作用域: " + name + "）", e);
            }
            if (subtask == null) {
                throw new IllegalStateException("fork 返回空子任务句柄（作用域: " + name + "）");
            }
            Future<Object> future = new SubtaskFuture(subtask);
            synchronized (handles) {
                handles.add(future);
            }
            return (Future<T>) future;
        }

        @Override
        public Future<?> fork(Runnable task) {
            if (finished.get()) {
                throw new IllegalStateException("作用域已关闭，不能再提交子任务: " + name);
            }
            return fork(() -> {
                task.run();
                return null;
            });
        }

        @Override
        public ThreadFlowResult<Object> join() throws Exception {
            if (!finished.compareAndSet(false, true)) {
                throw new IllegalStateException("作用域已收口（join/close 已执行）: " + name);
            }
            long start = System.currentTimeMillis();
            List<Future<Object>> snapshot;
            synchronized (handles) {
                snapshot = Wraps.list(handles);
            }
            int total = snapshot.size();
            // 阈值策略先轮询计数收口：达阈值直接 close 取消在途慢任务并收口
            // （JDK impl 约束：close 后不可再 join，见 StructuredTaskScopeImpl.ensureNotJoined）；
            // 全部落定时走正常 join 路径等待落定。轮询上限 60s 防假挂死。其余策略直接 join。
            if (strategy == ThreadStrategy.N_SUCCESS || strategy == ThreadStrategy.N_FAIL) {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
                while (System.nanoTime() - deadline < 0) {
                    int seen = strategy == ThreadStrategy.N_SUCCESS
                            ? successSeen.get() : failSeen.get();
                    if (seen >= threshold) {
                        closeScopeQuietly();
                        return collectResult(snapshot, start);
                    }
                    if (allDone(snapshot)) {
                        break;
                    }
                    Thread.yield();
                }
            }
            try {
                ReflectUtils.invokeInterfaceStrict(scopeClass, scope, "join", Object.class);
            } catch (Throwable e) {
                closeScopeQuietly();
                if (e instanceof InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw interrupted;
                }
                if (e instanceof Exception exception) {
                    throw exception;
                }
                throw new IllegalStateException("内置作用域 join 失败", e);
            }
            return collectResult(snapshot, start);
        }

        /**
         * 按提交顺序收集句柄结果并回调，判定整体成败并（失败时）抛首错。
         *
         * @param snapshot 句柄快照（提交顺序）
         * @param start    作用域开始时刻（毫秒）
         * @return 聚合结果
         * @throws Exception 策略判定失败时抛首个任务异常
         */
        private ThreadFlowResult<Object> collectResult(List<Future<Object>> snapshot, long start) throws Exception {
            int total = snapshot.size();
            List<Object> results = Wraps.list();
            List<Throwable> errors = Wraps.list();
            int successCount = 0;
            int failCount = 0;
            for (int i = 0; i < snapshot.size(); i++) {
                Future<Object> future = snapshot.get(i);
                if (listener != null) {
                    listener.onTaskStart(i);
                }
                // 阈值收口后被取消的慢任务句柄状态恒 UNAVAILABLE：跳过等待按失败计，
                // 避免在收口阶段再卡 60s（与自研实现 cancel 后 Future.isCancelled 同口径）
                if (future instanceof SubtaskFuture subtask && !subtask.isDone()) {
                    CancellationException cancelled = new CancellationException("子任务被作用域取消（阈值收口）");
                    errors.add(cancelled);
                    failCount++;
                    if (listener != null) {
                        listener.onError(i, cancelled);
                    }
                } else {
                    try {
                        Object result = future.get();
                        if (result != null) {
                            results.add(result);
                        }
                        successCount++;
                        if (listener != null) {
                            listener.onNext(i, result);
                        }
                    } catch (CancellationException e) {
                        errors.add(e);
                        failCount++;
                        if (listener != null) {
                            listener.onError(i, e);
                        }
                    } catch (ExecutionException e) {
                        Throwable cause = e.getCause() != null ? e.getCause() : e;
                        errors.add(cause);
                        failCount++;
                        if (listener != null) {
                            listener.onError(i, cause);
                        }
                    }
                }
                if (listener != null) {
                    listener.onProcess(successCount + failCount, total);
                }
            }
            boolean overallSuccess = ThreadStrategySupport.evaluate(strategy, successCount, failCount, total, threshold);
            long cost = System.currentTimeMillis() - start;
            ThreadFlowResult<Object> result = new ThreadFlowResult<>(overallSuccess, results, errors,
                    total, successCount, failCount, cost, strategy);
            if (listener != null) {
                listener.onComplete(result);
            }
            closeScopeQuietly();
            if (!overallSuccess) {
                Throwable first = errors.isEmpty() ? null : errors.getFirst();
                if (first instanceof Exception exception) {
                    throw exception;
                }
                throw new IllegalStateException("作用域策略判定失败: strategy=" + strategy
                        + ", success=" + successCount + ", fail=" + failCount + ", total=" + total, first);
            }
            return result;
        }

        @Override
        public void close() {
            if (!finished.compareAndSet(false, true)) {
                return;
            }
            closeScopeQuietly();
        }

        /**
         * 全部句柄是否已落定（供阈值轮询提前退出）。
         */
        private boolean allDone(List<Future<Object>> snapshot) {
            for (Future<Object> future : snapshot) {
                if (!future.isDone()) {
                    return false;
                }
            }
            return true;
        }

        /**
         * 关闭内置作用域（反射调用，失败忽略）。
         */
        private void closeScopeQuietly() {
            try {
                ReflectUtils.invokeInterfaceStrict(scopeClass, scope, "close", Object.class);
            } catch (Throwable ignored) {
                // 收尾失败不影响业务结果
            }
        }

        /**
         * 构造 Joiner：按策略映射。集合形策略用内置 allSuccessful 语义
         * （等待全部完成，成败由契约层判定）；首成用内置 anySuccessful；阈值用计数收口代理。
         */
        private Object createJoiner() {
            Class<?> joinerClass = loadNested("Joiner");
            try {
                return switch (strategy) {
                    case ALL_SUCCESS, ANY_FAIL -> ReflectUtils.invokeStaticStrict(joinerClass,
                            new ReflectUtils.MethodDescriptor("allSuccessfulOrThrow", new Class<?>[0]), new Object[0]);
                    case ANY_SUCCESS -> ReflectUtils.invokeStaticStrict(joinerClass,
                            new ReflectUtils.MethodDescriptor("anySuccessfulResultOrThrow", new Class<?>[0]), new Object[0]);
                    case N_SUCCESS, N_FAIL -> ThresholdJoiner.create(joinerClass, new ThresholdJoiner(this));
                    default -> throw new IllegalStateException("未预期的取值: " + strategy);
                };
            } catch (Throwable e) {
                if (e instanceof IllegalStateException illegal) {
                    throw illegal;
                }
                throw new IllegalStateException("构造 Joiner 失败（策略: " + strategy + "）", e);
            }
        }

        /**
         * 构造 open 的第二参数（Configuration 函数桥）。
         */
        private Object createConfiguration(ThreadFactory factory) {
            return createOpenArgument(factory);
        }

        /**
         * 构造 open 的第二参数（Function<Configuration,Configuration>）。
         * 反射下以动态代理实现 Function 接口，apply 时调 withThreadFactory/withName。
         */
        private Object createOpenArgument(ThreadFactory factory) {
            Class<?> configClass = loadNested("Configuration");
            return ReflectUtils.newProxy(
                    ThreadFlow.class.getClassLoader(),
                    new Class<?>[]{java.util.function.Function.class},
                    (proxy, method, args) -> {
                        if ("apply".equals(method.getName()) && args != null && args.length == 1) {
                            Object cfg = args[0];
                            try {
                                // with* 声明在公开 Configuration 接口上、实现是包私有类：
                                // 经接口 MethodHandle 调用（invokeInterfaceStrict），不触碰实现类可达性
                                Object withFactory = ReflectUtils.invokeInterfaceStrict(
                                        configClass, cfg, "withThreadFactory", Object.class, (Object) factory);
                                return ReflectUtils.invokeInterfaceStrict(
                                        configClass, withFactory, "withName", Object.class, name);
                            } catch (Throwable e) {
                                throw new IllegalStateException("构造内置作用域配置失败", e);
                            }
                        }
                        if ("toString".equals(method.getName())) {
                            return "jdk25-configuration-function";
                        }
                        if ("hashCode".equals(method.getName())) {
                            return 0;
                        }
                        if ("equals".equals(method.getName())) {
                            return proxy == (args != null && args.length > 0 ? args[0] : null);
                        }
                        throw new UnsupportedOperationException(method.getName());
                    });
        }

        /**
         * 按 (Joiner, Function) 精确签名查找 open 的 MethodHandle。
         * 形参类型取接口本身（擦除后的声明签名），返回类型用声明的实际类型
         * （StructuredTaskScope 接口本身，而非 Object——精确签名要求返回类型一致）。
         */
        private java.lang.invoke.MethodHandle findOpenHandle() throws Throwable {
            Class<?> joinerClass = loadNested("Joiner");
            java.lang.invoke.MethodHandle handle = ReflectUtils.findStaticMethodHandle(
                    scopeClass, "open", scopeClass, joinerClass, java.util.function.Function.class);
            if (handle == null) {
                handle = ReflectUtils.findStaticMethodHandle(scopeClass, "open", Object.class,
                        joinerClass, java.util.function.Function.class);
            }
            if (handle == null) {
                throw new NoSuchMethodException("未找到内置作用域 open(Joiner, Function) 签名"
                        + "（已枚举：" + describeOpenMethods() + "）");
            }
            return handle;
        }

        /**
         * 枚举当前运行时 open 重载签名（诊断用，失败文案里贴全）。
         */
        private String describeOpenMethods() {
            StringBuilder builder = new StringBuilder();
            for (Method method : scopeClass.getMethods()) {
                if ("open".equals(method.getName())) {
                    builder.append(method.getParameterCount()).append("参:");
                    for (Class<?> param : method.getParameterTypes()) {
                        builder.append(param.getName()).append(",");
                    }
                    builder.append(" ");
                }
            }
            return builder.toString().trim();
        }

        /**
         * 加载内置作用域的嵌套类型（Joiner / Configuration）。
         */
        private Class<?> loadNested(String simpleName) {
            try {
                return ReflectUtils.loadClass(SCOPE_CLASS + "$" + simpleName);
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException("未找到内置嵌套类型: " + simpleName, e);
            }
        }

        /**
         * 阈值 Joiner：JDK25 的 Joiner 接口经动态代理实现（onComplete 计数收口）。
         */
        static final class ThresholdJoiner implements java.lang.reflect.InvocationHandler {

            /**
             * 所属作用域（计数器归属）
             */
            private final Jdk25ThreadScope scopeOwner;

            ThresholdJoiner(Jdk25ThreadScope scopeOwner) {
                this.scopeOwner = scopeOwner;
            }

            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                String methodName = method.getName();
                if ("onComplete".equals(methodName) && args != null && args.length == 1) {
                    Object subtask = args[0];
                    String stateName;
                    try {
                        Class<?> subtaskClass = ReflectUtils.loadClass("java.util.concurrent.StructuredTaskScope$Subtask");
                        Object state = ReflectUtils.invokeInterfaceStrict(subtaskClass, subtask, "state", Object.class);
                        stateName = state == null ? "UNAVAILABLE" : state.toString();
                    } catch (Throwable e) {
                        throw new IllegalStateException("读取子任务状态失败", e);
                    }
                    if ("SUCCESS".equals(stateName)) {
                        scopeOwner.successSeen.incrementAndGet();
                    } else if ("FAILED".equals(stateName)) {
                        scopeOwner.failSeen.incrementAndGet();
                    }
                    // JDK Joiner 契约：onComplete 返回 true = 取消作用域（中断其余子任务）；
                    // 阈值收口由契约层判定并 close 取消，故这里恒返回 false 只计数，不在 Joiner 层取消。
                    // 这样慢任务不会被误中断成 UNAVAILABLE 假挂死，收口时机仍由 join() 轮询控制。
                    return false;
                }
                if ("result".equals(methodName)) {
                    return null;
                }
                if ("onFork".equals(methodName)) {
                    // JDK Joiner 契约：onFork 返回 true 表示取消作用域且不启动该子任务
                    // （默认实现返回 false 才起线程）；这里恒 false 放行，与接口默认语义一致。
                    return false;
                }
                if ("toString".equals(methodName)) {
                    return "threshold-joiner";
                }
                if ("hashCode".equals(methodName)) {
                    return System.identityHashCode(proxy);
                }
                if ("equals".equals(methodName)) {
                    return proxy == (args != null && args.length > 0 ? args[0] : null);
                }
                throw new UnsupportedOperationException(methodName);
            }

            /**
             * 创建 Joiner 代理实例。
             *
             * @param joinerClass Joiner 接口类
             * @param handler     阈值处理器
             * @return 代理实例
             */
            static Object create(Class<?> joinerClass, ThresholdJoiner handler) {
                return ReflectUtils.newProxy(
                        Jdk25ThreadScopeProvider.class.getClassLoader(),
                        new Class<?>[]{joinerClass}, handler);
            }
        }
    }
}
