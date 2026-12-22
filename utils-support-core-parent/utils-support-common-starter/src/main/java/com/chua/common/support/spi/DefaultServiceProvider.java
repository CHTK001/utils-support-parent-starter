package com.chua.common.support.spi;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.collection.ConcurrentReferenceHashMap;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.utils.ThreadUtils;
import com.chua.common.support.collection.SortedArrayList;
import com.chua.common.support.collection.SortedList;
import com.chua.common.support.constant.NameConstant;
import com.chua.common.support.function.InitializingAware;
import com.chua.common.support.function.SafeFunction;
import com.chua.common.support.proxy.ProxyMethod;
import com.chua.common.support.proxy.ProxyUtils;
import com.chua.common.support.proxy.intercept.DelegateMethodIntercept;
import com.chua.common.support.proxy.intercept.VoidMethodIntercept;
import lombok.extern.slf4j.Slf4j;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.spi.autowire.AutoServiceAutowire;
import com.chua.common.support.spi.autowire.ServiceAutowire;
import com.chua.common.support.spi.definition.ServiceDefinition;
import com.chua.common.support.spi.resolver.CustomServiceResolver;
import com.chua.common.support.spi.resolver.SamePackageServiceResolver;
import com.chua.common.support.spi.resolver.ServiceLoaderServiceResolver;
import com.chua.common.support.spi.resolver.ServiceResolver;
import com.chua.common.support.utils.*;
import com.chua.common.support.value.Value;
import com.google.common.base.Splitter;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static com.chua.common.support.constant.NameConstant.DEFAULT;
import static com.chua.common.support.constant.NumberConstant.DEFAULT_SIZE;
import static com.chua.common.support.spi.definition.ServiceDefinition.COMPARATOR;


/**
 * 默认服务提供者实现，提供 SPI 机制的完整功能。
 *
 * <p>该类实现了 {@link ServiceProvider} 接口，提供了服务发现、注册、获取、管理等完整功能。
 * 支持多种服务解析方式，包括注解解析、服务加载 解析、自定义解析等。</p>
 *
 * <p>主要功能：</p>
 * <ul>
 *   <li>服务注册和发现</li>
 *   <li>按名称获取服务实例</li>
 *   <li>条件加载（基于类存在性、属性配置等）</li>
 *   <li>服务优先级排序</li>
 *   <li>服务监控和生命周期管理</li>
 *   <li>自动装配</li>
 * </ul>
 *
 * @param <T> 服务接口类型
 * @author CH
 * @since 1.0
 * @see ServiceProvider
 * @see ServiceDefinition
 */
@SuppressWarnings({"ALL", "unchecked"})
@Slf4j
public class DefaultServiceProvider<T> implements ServiceProvider<T>, InitializingAware {
    /**
     * SPI 名称缓存
     * 使用弱引用的 类 作为键
     */
    private static final Map<Class<?>, String> SPI_NAME =
        new ConcurrentReferenceHashMap<>(64, ConcurrentReferenceHashMap.ReferenceType.WEAK);

    /**
     * 服务类型
     */
    private final Class<T> type;
    /**
     * 类加载器
     */
    private final ClassLoader classLoader;
    /**
     * 自动装配器：无状态共享单例。
     * <p>AutoServiceAutowire 只读静态 AUTOWIRES 链与 Spring 探测结果，实例本身不持状态，
     * 此前每个 provider 都 new 一份纯属常驻开销；且构造还会触发类初始化与 Spring 类探测。
     * 改为复用 INSTANCE 后属性语义不变（getServiceAutowire 返回同一对象）。</p>
     */
    private final ServiceAutowire serviceAutowire = AutoServiceAutowire.INSTANCE;
    /**
     * 服务定义映射表
     */
    private final Map<String, SortedList<ServiceDefinition>> definitions = new ConcurrentHashMap<>();

    /**
     * 降级代理缓存：同一扩展名复用同一个代理，避免每次 getExtension 都重建代理与实例。
     */
    private final Map<String, T> fallbackProxies = new ConcurrentHashMap<>();
    /**
     * 默认服务定义（单条失败定义）。
     * <p>原实现用 SortedList 持有失败的默认定义，实际只取首个能建出的实例；且
     * {@link #getPriorityServiceDefinitions()} 会把同一条定义再次 addAll 进结果，
     * 顺序依赖列表排序。改单引用后：失败时只留首条参与 getPriority 排序，
     * 成功后清掉，不再常驻 SortedArrayList。</p>
     */
    private volatile ServiceDefinition failedDefaultDefinition;
    /**
     * 默认解析器列表（惰性构建，初始化完成后置空）。
     */
    private List<ServiceResolver> defaultResolvers;
    /**
     * 初始化是否完成；volatile 保证 initialized=true 对所有线程可见。
     */
    private volatile boolean initialized;

    /**
     * 条件评估器（无状态共享单例）。
     */
    private static final ConditionEvaluator SHARED_EVALUATOR = new ConditionEvaluator();

    /**
     * 服务定义查找器
     */
    private final ServiceDefinitionFinder definitionFinder;

    /**
     * 保活实例表（惰性，二维数组分桶代替 Guava Cache）。
     *
     * <p>语义：expireAfterAccess 10 分钟、到期只淘汰不 close、getKeepExtension 命中时刷新访问时间。
     * Guava Cache 每实例都带一组并发结构与调度字段，绝大多数 provider 从不调用 keep 接口却常驻整套缓存；
     * 改惰性 ConcurrentHashMap 值为 [实例, 最后访问纳秒] 数组，未用过 keep 的 provider 零分配。</p>
     *
     * <p>注：check() 只清理已过期条目、不刷新访问时间（与 Guava cleanUp 语义一致）。</p>
     */
    private volatile java.util.Map<String, Object[]> keepAlive;

    /**
     * 默认实现
     */
    private T defaultImpl;

    /**
     * 定时任务执行器
     */
    private static volatile ScheduledExecutorService executor;

    /**
     * 创建默认服务提供者实例。
     *
     * <p>构造器只存 type/classLoader 与建 finder，不再急切扫 classpath。
     * 非动态解析器（ServiceLoader/Custom/SamePackage）推迟到首次真正查询时
     * （{@link #ensureInitialized()}）一次性完成；Spring/OSGi/script 等动态解析器
     * 在 finder.setDynamicResolvers 时同步登记可见。Void 与历史直接 new 后立即
     * 调 afterPropertiesSet 的路径都走同一确保逻辑，重复调用幂等。</p>
     *
     * @param type 类型
     * @param classLoader 类加载
     */
    public DefaultServiceProvider(Class<T> type, ClassLoader classLoader) {
        this.type = type;
        this.classLoader = classLoader;
        this.definitionFinder = new ServiceDefinitionFinder(definitions, serviceAutowire);
        if (Void.class == type) {
            initialized = true;
            return;
        }
        definitionFinder.setDynamicResolvers(buildDefaultResolvers(), type, classLoader);
    }

    /**
     * 构建默认解析器列表（仅构造期一次性）。
     */
    private List<ServiceResolver> buildDefaultResolvers() {
        List<ServiceResolver> resolvers = Wraps.list(6);
        resolvers.add(new ServiceLoaderServiceResolver());
        resolvers.add(new CustomServiceResolver());
        resolvers.add(new SamePackageServiceResolver());
        ClassUtils.isPresent("com.chua.extension.support.spi.resolver.ScriptLoaderServiceResolver",
                             ServiceResolver.class, resolvers::add);
        ClassUtils.isPresent("com.chua.spring.support.configuration.spi.SpringServiceResolver", ServiceResolver.class,
                             resolvers::add);
        ClassUtils.isPresent("com.chua.common.support.spi.resolver.OsgiServiceResolver", ServiceResolver.class,
                             resolvers::add);
        return resolvers;
    }

    /**
     * 确保非动态静态发现完成（幂等、双检）。
     * <p>首次查询触发：逐个非动态 resolver resolve 后 registerDefinition。
     * 动态 resolver 不在此解析（仍由 finder 按需实时解析，语义不变）。
     * 初始化期间的 register() 竞争由 registerDefinition 的 synchronized(list) 与
     * ConcurrentHashMap 保证；重复条目仍按原行为追加（不做额外去重）。</p>
     */
    private void ensureInitialized() {
        if (initialized) {
            return;
        }
        if (Void.class == type) {
            initialized = true;
            return;
        }
        synchronized (this) {
            if (initialized) {
                return;
            }
            List<ServiceResolver> resolvers = definitionFinder.dynamicResolversSnapshot();
            if (resolvers != null) {
                for (ServiceResolver resolver : resolvers) {
                    if (resolver.isDynamic()) {
                        continue;
                    }
                    List<ServiceDefinition> resolved = resolver.resolve(type, classLoader);
                    if (resolved != null && !resolved.isEmpty()) {
                        registerDefinition(resolved);
                    }
                }
            }
            initialized = true;
        }
    }

    /**
     * 惰性取保活表。
     */
    private java.util.Map<String, Object[]> keepAliveTable() {
        java.util.Map<String, Object[]> table = this.keepAlive;
        if (table == null) {
            synchronized (this) {
                table = this.keepAlive;
                if (table == null) {
                    table = new ConcurrentHashMap<>(8);
                    this.keepAlive = table;
                }
            }
        }
        return table;
    }

    /**
     * 保活条目是否过期（10 分钟未访问）。
     */
    private boolean keepExpired(Object[] entry) {
        return entry == null || System.nanoTime() - (Long) entry[1] > TimeUnit.MINUTES.toNanos(10);
    }

    /**
     * 获取延伸
     */
    @Override
    public Set<String> getExtensions() {
        ensureInitialized();
        return Collections.unmodifiableSet(new LinkedHashSet<>(currentNamedDefinitions().keySet()));
    }

    /**
     * 获取新延伸
     */
    @Override
    public List<T> getNewExtensions(String name, Object... args) {
        ensureInitialized();
        SortedList<ServiceDefinition> serviceDefinitions = getDefinitions(name);
        List<T> result = Wraps.list();
        for (ServiceDefinition serviceDefinition : serviceDefinitions) {
            Object newInstance = newExtension(serviceDefinition, args);
            if (null == newInstance) {
                continue;
            }
            result.add((T) newInstance);
        }

        if (result.isEmpty() && null != defaultImpl) {
            result.add(defaultImpl);
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * OSGi 实例由框架管理生命周期；不得绕过注册实例重新调用插件构造器。
     *
     * @param definition 当前服务定义
     * @param args 静态扩展构造参数
     * @return 已注册的 OSGi 实例，或新建的静态扩展
     */
    private T newExtension(ServiceDefinition definition, Object... args) {
        if (isFrameworkManaged(definition)) {
            return (T) definition.getObj();
        }
        return definition.newInstance(serviceAutowire, args);
    }

    /**
     * 判断定义是否携带由 OSGi 框架管理的注册实例。
     *
     * @param definition 服务定义
     * @return 是否由框架管理
     */
    private boolean isFrameworkManaged(ServiceDefinition definition) {
        if (definition == null) {
            return false;
        }
        Class<?> finderType = definition.getFinderType();
        return finderType != null
                && com.chua.common.support.spi.resolver.OsgiServiceResolver.class.isAssignableFrom(finderType)
                && definition.getObj() != null;
    }

    /**
     * 空名称仍要求唯一扩展名，但候选必须包含当前动态服务。
     *
     * @return 唯一扩展名中优先级最高的定义，不唯一时返回 null
     */
    private ServiceDefinition singleDefinition() {
        ensureInitialized();
        SortedList<ServiceDefinition> current = getDefinitions(null);
        if (current.isEmpty()) {
            return null;
        }
        ServiceDefinition first = current.first();
        for (ServiceDefinition definition : current) {
            if (!Objects.equals(first.getName(), definition.getName())) {
                return null;
            }
        }
        return first;
    }

    /**
     * 按当前优先级为每个名称选取一个定义，静态和动态入口共用同一视图。
     *
     * @return 当前名称到定义的有序快照
     */
    private Map<String, ServiceDefinition> currentNamedDefinitions() {
        ensureInitialized();
        Map<String, ServiceDefinition> current = new LinkedHashMap<>();
        for (ServiceDefinition definition : getDefinitions(null)) {
            current.putIfAbsent(definition.getName(), definition);
        }
        return current;
    }

    /**
     * 获取延伸
     */
    @Override
    public T getExtension(String name) {
        ensureInitialized();
        if (StringUtils.isEmpty(name)) {
            ServiceDefinition single = singleDefinition();
            T instance = single == null ? getDefaultImpl() : single.getObj(serviceAutowire);
            return withFallback(single, instance);
        }
        ServiceDefinition serviceDefinition = definitionFinder.getServiceDefinition(name);
        T instance = (T) Optional.ofNullable(serviceDefinition.getObj(serviceAutowire)).orElseGet(this::getDefaultImpl);
        return withFallback(serviceDefinition, instance);
    }

    /**
     * 按 {@link Spi#fallback()} 决定是否把实现包装成降级代理。
     *
     * @param definition 命中的服务定义
     * @param instance   原始实现实例
     * @return 原始实例或降级代理
     */
    private T withFallback(ServiceDefinition definition, T instance) {
        if (instance == null || definition == null || definition.getImplClass() == null) {
            return instance;
        }
        Spi spi = definition.getImplClass().getAnnotation(Spi.class);
        if (spi == null || !spi.fallback()) {
            return instance;
        }
        String key = StringUtils.isEmpty(definition.getName()) ? type.getName() : definition.getName();
        return fallbackProxies.computeIfAbsent(key, ignored -> buildFallbackProxy());
    }

    /**
     * 构建降级代理：同接口全部实现按 {@code order} 降序，由代理内部逐级尝试。
     *
     * @return 降级代理；无任何实例时返回 null
     */
    private T buildFallbackProxy() {
        List<T> instances = Wraps.list();
        for (ServiceDefinition definition : getPriorityServiceDefinitions()) {
            try {
                T instance = newExtension(definition);
                if (instance != null) {
                    instances.add(instance);
                }
            } catch (Throwable e) {
                log.debug("[ServiceProvider] 降级链实例化失败: {}", definition.getName(), e);
            }
        }
        return proxyFactory(instances);
    }

    /**
     * 获取延伸
     */
    @Override
    public T getExtension(String... name) {
        ensureInitialized();
        for (String s : name) {
            ServiceDefinition definition = definitionFinder.getServiceDefinition(s);
            if (null != definition) {
                return withFallback(definition, definition.getObj(serviceAutowire));
            }
        }
        return getDefaultImpl();
    }


    /**
     * 获取新延伸
     */
    @Override
    public T getNewExtension(String name, Object... args) {
        ensureInitialized();
        if (StringUtils.isEmpty(name)) {
            ServiceDefinition single = singleDefinition();
            return single == null ? getDefaultImpl(args) : withFallback(single, newExtension(single, args));
        }
        ServiceDefinition serviceDefinition = definitionFinder.getServiceDefinition(name, args);
        T instance = newExtension(serviceDefinition, args);
        if (instance == null) {
            // 与 getExtension(name) 的语义对齐：名字没命中任何实现时，getServiceDefinition 返回的是
            // 空的 DEFAULT_DEFINITION（implClass 为 null，newInstance 必然得到 null），此时回落到
            // @SpiDefault 标注的默认实现。原实现只有「名字为空」才走默认实现，非空但未注册的名字
            // 会返回 null——调用方往往直接拿它调方法，于是把「没这个扩展」放大成 NPE/500，
            // 而真正有用的信息（扩展名是什么）在调用栈里反而消失。
            T fallback = getDefaultImpl(args);
            if (null != fallback) {
                log.debug("[ServiceProvider] 未命中扩展，回落到默认实现: name={}", name);
                return fallback;
            }
            // 原实现直接 orElse(getDefaultImpl(args))，实例化失败与「没有默认实现」都表现为
            // 返回 null，调用方只能报「未注册 / 实例化失败」，真实原因（构造器签名不匹配、
            // 还是构造过程抛异常）被完全丢弃。此处按 WARN 记一条，让失败可诊断。
            log.warn("[ServiceProvider] 扩展实例化失败: name={} args={} 原因={}", name,
                    args == null ? 0 : args.length, serviceDefinition.getFailureMessage());
        }
        return instance == null ? null : withFallback(serviceDefinition, instance);
    }

    /**
     * 获取新延伸
     */
    @Override
    public T getNewExtension(Class<?> type, Object... args) {
        ensureInitialized();
        if (ClassUtils.isVoid(type)) {
            return null;
        }
        ServiceDefinition serviceDefinition = definitionFinder.getServiceDefinition(type, args);
        return null == serviceDefinition
                ? getDefaultImpl(args)
                : (T) Optional.ofNullable(newExtension(serviceDefinition, args)).orElseGet(() -> defaultImpl);
    }

    /**
     * 获取deep新延伸
     */
    @Override
    public T getDeepNewExtension(String name, Object... args) {
        ensureInitialized();
        if (null == name) {
            return getDefaultImpl(args);
        }
        name = name.toUpperCase();
        ServiceDefinition definition = definitionFinder.getServiceDefinition(name);
        if (ServiceDefinitionFinder.DEFAULT_DEFINITION != definition) {
            T created = newExtension(definition, args);
            return created == null ? getDefaultImpl(args) : withFallback(definition, created);
        }

        while (StringUtils.isNotEmpty(name)) {
            name = FileUtils.getSimpleExtension(name);
            name = name.toUpperCase();
            definition = definitionFinder.getServiceDefinition(name);
            if (ServiceDefinitionFinder.DEFAULT_DEFINITION != definition) {
                T created = newExtension(definition, args);
                return created == null ? getDefaultImpl(args) : withFallback(definition, created);
            }
        }

        return getDefaultImpl(args);
    }


    /**
     * 获取保活扩展
     */
    @Override
    public T getKeepExtension(String uid, String name, Object... args) {
        ensureInitialized();
        ServiceDefinition current = StringUtils.isEmpty(name) ? singleDefinition()
                : definitionFinder.getServiceDefinition(name, args);
        java.util.Map<String, Object[]> table = keepAliveTable();
        if (isFrameworkManaged(current)) {
            table.remove(uid);
            return (T) current.getObj();
        }
        if (current == null || current == ServiceDefinitionFinder.DEFAULT_DEFINITION) {
            table.remove(uid);
            return getNewExtension(name, args);
        }
        Object[] hit = table.get(uid);
        if (hit != null && !keepExpired(hit)) {
            hit[1] = System.nanoTime();
            return (T) hit[0];
        }
        if (hit != null) {
            table.remove(uid, hit);
        }
        T newExtension = newExtension(current, args);
        if (newExtension == null) {
            return getDefaultImpl(args);
        }
        checkDaemon();
        table.put(uid, new Object[]{newExtension, System.nanoTime()});
        return newExtension;
    }

    /**
     * 校验Daemon
     */
    private void checkDaemon() {
        if (null == executor) {
            synchronized (DefaultServiceProvider.class) {
                if (null == executor) {
                    executor = ThreadUtils.newScheduledThreadPoolExecutor("spi-scheduler");
                    executor.scheduleAtFixedRate(() -> {
                        Collection<ServiceProvider<?>> values = ServiceProvider.CACHE.values();
                        for (ServiceProvider value : values) {
                            value.check();
                        }
                    }, 10, 10, TimeUnit.SECONDS);
                }
            }
        }
    }

    /**
     * 关闭保活扩展
     */
    @Override
    public void closeKeepExtension(String uid) {
        java.util.Map<String, Object[]> table = this.keepAlive;
        if (table == null) {
            return;
        }
        Object[] entry = table.remove(uid);
        if (entry != null) {
            Object value = entry[0];
            if (value instanceof AutoCloseable) {
                IoUtils.closeQuietly((AutoCloseable) value);
            }
        }
    }

    /**
     * 获取valid提供者
     */
    @Override
    public T getValidProvider(Object... args) {
        ensureInitialized();
        return ProxyUtils.newProxy(type, classLoader, new DelegateMethodIntercept<>(type, proxyMethod -> {
            for (ServiceDefinition serviceDefinition : currentNamedDefinitions().values()) {
                Object t = newExtension(serviceDefinition, args);
                if (null == t) {
                    continue;
                }
                try {
                    Method method = proxyMethod.getMethod();
                    ReflectUtils.setAccessibleAccessible(method);
                    Object invoke = ReflectUtils.invoke(t, method.getName(), method.getReturnType(),
                            method.getParameterTypes(), proxyMethod.getArgs());
                    if (null != invoke && !Proxy.isProxyClass(invoke.getClass())) {
                        return invoke;
                    }
                } catch (Exception e) {
                    log.debug("[spi] 默认方法调用失败，继续查找其他实现: {}", e.getMessage());
                }
            }
            return ProxyUtils.proxy(type, classLoader, new VoidMethodIntercept<>());
        }));
    }

    /**
     * 获取ifpresent
     */
    @Override
    public Optional<T> getIfPresent(String name) {
        ensureInitialized();
        if (null == name) {
            ServiceDefinition single = singleDefinition();
            return single == null ? Optional.empty() : Optional.ofNullable(single.getObj(serviceAutowire));
        }

        return Optional.ofNullable(newExtension(definitionFinder.getServiceDefinition(name)));
    }

    /**
     * Collect
     *
     * <p>{@link #list()} 的 value 允许为 {@code null}（某个扩展实例化失败，例如缺少所需依赖或配置）。
     * 原实现直接 {@code List.copyOf(values)}，只要集合里存在一个 {@code null} 就会抛
     * {@code NullPointerException}，而该异常被此处的 {@code catch (Exception ignore)} 静默吞掉，
     * 方法随即返回空列表 —— 于是「16 个扩展里 14 个实例化失败」被放大成「一个都没有」，
     * 且没有任何日志，极难排查（AI 侧表现为「SPI 发现 0 个 ChatClient」）。</p>
     *
     * <p>这里改为先滤掉 {@code null} 再拷贝，并保持返回不可变列表：实例化失败的项被跳过，
     * 成功的项照常返回。</p>
     */
    @Override
    public List<T> collect() {
        ensureInitialized();
        Collection<T> values = list().values();
        if (CollectionUtils.isEmpty(values)) {
            return Collections.emptyList();
        }
        List<T> available = Wraps.list(values.size());
        int failed = 0;
        for (T value : values) {
            if (value == null) {
                failed++;
                continue;
            }
            available.add(value);
        }
        if (failed > 0) {
            log.warn("[ServiceProvider] {} 个扩展实例化失败已跳过（可用 {} 个）", failed, available.size());
        }
        return Collections.unmodifiableList(available);
    }

    /**
     * 列表类型
     */
    @Override
    public Map<String, Class<T>> listType() {
        Map<String, Class<T>> result = new LinkedHashMap<>();
        for (ServiceDefinition definition : currentNamedDefinitions().values()) {
            result.put(definition.getName(), (Class<T>) definition.getImplClass());
        }
        return Collections.unmodifiableMap(result);
    }

    /**
     * Collect
     */
    @Override
    public List<T> collect(Object... args) {
        ensureInitialized();
        List<T> result = new ArrayList<>();
        for (ServiceDefinition definition : currentNamedDefinitions().values()) {
            T instance = newExtension(definition, args);
            if (instance != null) {
                result.add(instance);
            }
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * 列表
     */
    @Override
    public Map<String, T> list() {
        ensureInitialized();
        Map<String, T> result = new LinkedHashMap<>();
        for (ServiceDefinition definition : currentNamedDefinitions().values()) {
            T object = definition.getObj(serviceAutowire);
            // 与 list(Object...) 同口径：实例化失败的实现不进入结果，
            // 否则调用方遍历 values() 会拿到 null 并抛 NPE（缺失依赖/无无参构造的注册项）
            if (object != null) {
                result.put(definition.getName(), object);
            }
        }
        return Collections.unmodifiableMap(result);
    }

    /**
     * 列表
     */
    @Override
    public Map<String, T> list(Object... args) {
        ensureInitialized();
        Map<String, T> result = new LinkedHashMap<>();
        for (ServiceDefinition definition : currentNamedDefinitions().values()) {
            Object object = newExtension(definition, args);
            if (null == object) {
                continue;
            }
            result.put(definition.getName(), (T) object);
        }
        return Collections.unmodifiableMap(result);
    }

    @Override
    public List<?> options(boolean showAll) {
        return Collections.emptyList();
    }

    /**
     * 获取spi服务
     */
    @Override
    public T getSpiService() {
        String s = SPI_NAME.get(type);
        if (StringUtils.isEmpty(s)) {
            com.chua.common.support.spi.annotations.Spi spi =
                    type.getDeclaredAnnotation(com.chua.common.support.spi.annotations.Spi.class);
            if (null == spi) {
                throw new IllegalStateException("The " + type.getName() + " must contain the [@Spi] annotation!");
            }

            String[] value = spi.value();
            if (value.length == 0) {
                s = NameConstant.DEFAULT.toUpperCase();
            } else {
                s = value[0].toUpperCase();
            }
            SPI_NAME.putIfAbsent(type, s);
        }
        return getExtension(s);
    }

    /**
     * 是否支持
     */
    @Override
    public boolean isSupport(String name) {
        ensureInitialized();
        return null != name && !getDefinitions(name).isEmpty();
    }

    /**
     * foreach
     */
    @Override
    public void forEach(BiConsumer<String, T> consumer, Object... args) {
        ensureInitialized();
        list(args).forEach(consumer);
    }

    /**
     * fordefinitioneach
     */
    @Override
    public void forDefinitionEach(Consumer<ServiceDefinition> consumer) {
        ensureInitialized();
        currentNamedDefinitions().values().forEach(consumer);
    }

    /**
     * for任意definitioneach
     */
    @Override
    public void forAnyDefinitionEach(Consumer<ServiceDefinition> consumer) {
        ensureInitialized();
        getDefinitions(null).forEach(consumer);
    }

    /**
     * moreeach
     */
    @Override
    public void moreEach(BiConsumer<String, T> consumer) {
        ensureInitialized();
        Set<String> visited = new HashSet<>();
        for (ServiceDefinition definition : getDefinitions(null)) {
            String name = definition.getName();
            if (!visited.contains(name)) {
                T imageConverter = definition.getObj(serviceAutowire);
                if (null == imageConverter) {
                    continue;
                }
                consumer.accept(name, imageConverter);
                visited.add(name);
            }
        }
    }

    /**
     * 注销
     */
    @Override
    public void unregister(String baseName, Class<? extends ServiceResolver> resolverType) {
        ensureInitialized();
        Map<String, List<ServiceDefinition>> remove = Wraps.map(DEFAULT_SIZE);
        for (Map.Entry<String, SortedList<ServiceDefinition>> entry : definitions.entrySet()) {
            SortedList<ServiceDefinition> value = entry.getValue();
            for (ServiceDefinition serviceDefinition : value) {
                doRegisterRemoveCollection(remove, baseName, resolverType, serviceDefinition, entry.getKey());
            }
        }

        if (remove.isEmpty()) {
            return;
        }

        for (Map.Entry<String, List<ServiceDefinition>> entry : remove.entrySet()) {
            SortedList<ServiceDefinition> remaining = definitions.get(entry.getKey());
            if (null == remaining) {
                continue;
            }
            synchronized (remaining) {
                remaining.removeAll(entry.getValue());
                // 摘空后连同 key 一起移除：否则 getExtension(null) 的唯一键分支
                // 会对空列表调用 first() 抛 NoSuchElementException，
                // 宿主在 bundle 卸载后取服务应回落默认实现而不是抛异常
                if (remaining.isEmpty()) {
                    definitions.remove(entry.getKey());
                }
            }
        }
    }

    /**
     * 执行注册移除集合
     *
     * @param remove 移除
     * @param baseName 基础名称
     * @param resolverType 解析器类型
     * @param serviceDefinition 服务definition
     * @param key 键
     */
    private void doRegisterRemoveCollection(Map<String, List<ServiceDefinition>> remove, String baseName,
                                            Class<? extends ServiceResolver> resolverType,
                                            ServiceDefinition serviceDefinition, String key) {
        Class<?> finderType = serviceDefinition.getFinderType();
        if (null != finderType && resolverType.isAssignableFrom(finderType)) {
            doRegisterRemoveCollectionItem(baseName, key, remove, serviceDefinition);
        }
    }

    /**
     * 执行注册移除集合item
     *
     * @param baseName 基础名称
     * @param key 键
     * @param remove 移除
     * @param serviceDefinition 服务definition
     */
    private void doRegisterRemoveCollectionItem(String baseName, String key,
                                                Map<String, List<ServiceDefinition>> remove,
                                                ServiceDefinition serviceDefinition) {
        if (StringUtils.isBlank(baseName)) {
            remove.computeIfAbsent(key, it -> Wraps.list()).add(serviceDefinition);
            return;
        }
        if (baseName.equalsIgnoreCase(serviceDefinition.getName())) {
            remove.computeIfAbsent(key, it -> Wraps.list()).add(serviceDefinition);
        }
    }

    /**
     * 注册
     */
    @Override
    public void register(ServiceDefinition... definitions) {
        ensureInitialized();
        registerDefinition(List.of(definitions));
    }

    /**
     * 注册
     */
    @Override
    public void register(ServiceResolver resolver) {
        ensureInitialized();
        List<ServiceDefinition> resolve = resolver.resolve(type, classLoader);
        if (resolve != null) {
            registerDefinition(resolve);
        }
    }


    /**
     * 注册
     */
    @Override
    public void register(String name, Object ref) {
        ensureInitialized();
        name = name.toUpperCase();
        ServiceDefinition serviceDefinition = new ServiceDefinition();
        serviceDefinition.setName(name);
        serviceDefinition.setObj(ref);
        serviceDefinition.setType(type);
        serviceDefinition.setImplClass(ref.getClass());
        SortedList<ServiceDefinition> list =
                definitions.computeIfAbsent(name, it -> new SortedArrayList<>(COMPARATOR));
        synchronized (list) {
            list.add(serviceDefinition);
        }
        definitionFinder.clearMissCache();
    }

    /**
     * 注册
     */
    @Override
    public void register(String name, Class<T> ref) {
        ensureInitialized();
        name = name.toUpperCase();
        ServiceDefinition serviceDefinition = new ServiceDefinition();
        serviceDefinition.setName(name);
        serviceDefinition.setImplClass(ref);
        serviceDefinition.setType(type);
        SortedList<ServiceDefinition> list =
                definitions.computeIfAbsent(name, it -> new SortedArrayList<>(COMPARATOR));
        synchronized (list) {
            list.add(serviceDefinition);
        }
        definitionFinder.clearMissCache();
    }

    /**
     * 获取对象提供者
     */
    @Override
    public T getObjectProvider(String names, Object... args) {
        ensureInitialized();
        List<String> requestedNames = new ArrayList<>();
        for (String name : Splitter.on(',').omitEmptyStrings().trimResults().splitToList(names)) {
            requestedNames.add(name);
        }
        final List<String> orderedNames = List.copyOf(requestedNames);
        // 首次方法调用时按「名称顺序 + 每名内部优先级」解析，成功即绑定，之后每次调用都走同一实例。
        final Object[] bound = new Object[]{null};
        return ProxyUtils.newProxy(type, classLoader,
                new DelegateMethodIntercept<>(type, new SafeFunction<ProxyMethod, Object>() {
            @Override
            public Object safeApply(ProxyMethod proxyMethod) throws Throwable {
                Object target = bound[0];
                if (target == null) {
                    synchronized (bound) {
                        target = bound[0];
                        if (target == null) {
                            for (String name : orderedNames) {
                                // getNewExtensions 按 order 降序返回；取第一个成功实例化的候选。
                                List<T> candidates = getNewExtensions(name, args);
                                if (candidates == null || candidates.isEmpty()) {
                                    continue;
                                }
                                target = candidates.get(0);
                                if (target != null) {
                                    bound[0] = target;
                                    break;
                                }
                            }
                        }
                    }
                }
                if (target == null) {
                    log.warn("[SPI] getObjectProvider 无可绑定实现: names={} type={}", names, type.getName());
                    return null;
                }
                return proxyMethod.getValue(target);
            }
        }));
    }

    /**
     * 获取Definitions
     */
    @Override
    public SortedList<ServiceDefinition> getDefinitions(String name) {
        ensureInitialized();
        return definitionFinder.getDefinitions(name, (Object[]) null);
    }

    /**
     * 获取Definition
     */
    @Override
    public ServiceDefinition getDefinition(String type) {
        return CollectionUtils.findFirst(getDefinitions(type));
    }

    /**
     * 获取Definitions
     *
     * @param name 名称
     * @param args 参数
     * @return 获取definitions的结果
     */
    public SortedList<ServiceDefinition> getDefinitions(String name, Object... args) {
        ensureInitialized();
        return definitionFinder.getDefinitions(name, args);
    }

    /**
     * 校验：触发保活缓存的过期清理。
     * <p>历史实现会逐个 getIfPresent 刷新所有保活条目，导致 expireAfterAccess
     * 形同虚设、不再使用的会话被永久保留；此处改为仅清理已过期条目，
     * 让真正不再访问的会话按过期时间正常释放。</p>
     */
    @Override
    public void check() {
        java.util.Map<String, Object[]> table = this.keepAlive;
        if (table == null || table.isEmpty()) {
            return;
        }
        long now = System.nanoTime();
        long ttlNanos = TimeUnit.MINUTES.toNanos(10);
        table.forEach((uid, entry) -> {
            if (entry == null || now - (Long) entry[1] > ttlNanos) {
                table.remove(uid, entry);
            }
        });
    }

    /**
     * collect新
     */
    @Override
    public List<T> collectNew() {
        ensureInitialized();
        List<T> result = new ArrayList<>();
        for (ServiceDefinition noneObject : currentNamedDefinitions().values()) {
            if (!isFrameworkManaged(noneObject)) {
                noneObject.setObj(null);
                noneObject.setLoaded(false);
            }
            Object obj = noneObject.getObj(serviceAutowire);
            if (null == obj) {
                continue;
            }
            result.add((T) obj);
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * 监控
     */
    @Override
    public ServiceProvider<T> monitor(boolean open) {
        return this;
    }

    /**
     * 是否空
     */
    @Override
    public boolean isEmpty() {
        ensureInitialized();
        return getDefinitions(null).isEmpty();
    }

    /**
     * 获取if可用
     */
    @Override
    public T getIfAvailable(String name, Object... args) {
        ensureInitialized();
        SortedList<ServiceDefinition> temp = definitionFinder.getDefinitions(name, args);
        for (ServiceDefinition serviceDefinition : temp) {
            Object object = newExtension(serviceDefinition, args);
            if (null != object) {
                return (T) object;
            }
        }
        return getDefaultImpl(args);
    }

    /**
     * 获取类型
     */
    @Override
    public Class<T> getType() {
        return type;
    }

    /**
     * 获取类加载
     */
    @Override
    public ClassLoader getClassLoader() {
        return classLoader;
    }

    /**
     * 支持类型
     */
    @Override
    public Set<String> supportedTypes() {
        return getExtensions();
    }

    /**
     * 获取新默认延伸
     */
    @Override
    public T getNewDefaultExtension(Object... args) {
        return getNewExtension(DEFAULT, args);
    }

    /**
     * 获取默认
     */
    @Override
    public T getDefault() {
        ensureInitialized();
        return defaultImpl;
    }

    /**
     * 获取priority服务definition
     */
    @Override
    public ServiceDefinition getPriorityServiceDefinition() {
        ensureInitialized();
        return CollectionUtils.findFirst(getPriorityServiceDefinitions());
    }

    /**
     * 获取Priority
     */
    @Override
    public T getPriority() {
        ServiceDefinition definition = getPriorityServiceDefinition();
        return definition == null ? null : withFallback(definition, newExtension(definition));
    }

    /**
     * 获取priority服务definitions
     */
    @Override
    public List<ServiceDefinition> getPriorityServiceDefinitions() {
        ensureInitialized();
        SortedList<ServiceDefinition> tempList = new SortedArrayList<>(COMPARATOR);
        tempList.addAll(getDefinitions(null));
        ServiceDefinition failed = this.failedDefaultDefinition;
        if (failed != null) {
            tempList.add(failed);
        }
        return tempList;
    }

    /**
     * 名称
     */
    @Override
    public Set<String> names() {
        return getExtensions();
    }

    /**
     * 获取服务autowire
     */
    @Override
    public ServiceAutowire getServiceAutowire() {
        return serviceAutowire;
    }




    /**
     * 之后属性设置（兼容入口，委托惰性初始化）。
     * <p>历史实现每次被调用都会追加一轮解析器并重复 resolve；现统一走
     * {@link #ensureInitialized()}，重复调用直接返回，不再重复扫描 classpath。</p>
     */
    @Override
    public void afterPropertiesSet() {
        if (Void.class == type) {
            return;
        }
        ensureInitialized();
    }
    /**
     * 注册服务定义列表。
     * <p>
     * 遍历传入的服务定义集合，对每个定义进行名称校验、条件评估，
     * 并将符合条件的定义添加到内部映射表中。如果该定义被标记为默认实现，
     * 则调用 {@link #registerDefault(ServiceDefinition)} 进行特殊处理。
     * </p>
     *
     * @param analyze 待注册的服务定义列表
     */
    private void registerDefinition(List<ServiceDefinition> analyze) {
        for (ServiceDefinition serviceDefinition : analyze) {
            String name = serviceDefinition.getName();
            if (StringUtils.isEmpty(name)) {
                continue;
            }

            // 评估服务定义的条件是否满足（如类存在性、属性配置等）
            if (!SHARED_EVALUATOR.evaluate(serviceDefinition)) {
                continue;
            }

            // 将服务定义存入按优先级排序的列表中
            SortedList<ServiceDefinition> list =
                    definitions.computeIfAbsent(name, it -> new SortedArrayList<>(COMPARATOR));
            synchronized (list) {
                list.add(serviceDefinition);
            }
            // 注册后清未命中缓存：否则之前查不到的名字会一直被缓存成"不存在"
            definitionFinder.clearMissCache();

            // 如果该定义是默认实现，则执行默认注册的逻辑
            if (serviceDefinition.isDefault()) {
                registerDefault(serviceDefinition);
            }
        }
    }

    /**
     * 注册默认服务实现。
     * <p>
     * 尝试从提供的服务定义中获取实例对象。如果实例创建成功，则缓存到成员变量中并设置加载标志；
     * 如果实例创建失败（例如依赖注入失败），则将定义添加到 {@code defaultDefinitions} 列表中以备后续重试或延迟加载。
     * 该方法具有幂等性，一旦默认实例加载完成，后续调用将直接返回。
     * </p>
     *
     * @param serviceDefinition 需要注册为默认实现的服务定义
     */
    private void registerDefault(ServiceDefinition serviceDefinition) {
        // 框架实例随插件生命周期变化，默认选择交给当前定义视图，不持久缓存实例。
        if (isFrameworkManaged(serviceDefinition)) {
            return;
        }
        if (defaultImpl != null) {
            return;
        }
        T impl = (T) serviceDefinition.getObj(serviceAutowire);
        if (null != impl) {
            this.defaultImpl = impl;
            this.failedDefaultDefinition = null;
            return;
        }
        if (this.failedDefaultDefinition == null) {
            this.failedDefaultDefinition = serviceDefinition;
        }
    }


    /**
     * 获取所有服务定义的映射表。
     * <p>
     * 该方法遍历当前注册的所有服务定义，提取每个名称对应的第一个（优先级最高）定义实例。
     * 如果 {@code definitions} 为空，则返回空映射。
     * </p>
     *
     * @param args 实例化参数，本方法未实际使用，但保持接口一致性
     * @return 包含服务名称到服务定义映射的不可变或可变 映射，若为空则返回空 映射
     */
    private Map<String, ServiceDefinition> listDefinition(Object[] args) {
        // 如果定义列表为空，直接返回空映射
        if (definitions.isEmpty()) {
            return Collections.emptyMap();
        }

        // 初始化结果映射，容量预设为定义数量以提高性能
        Map<String, ServiceDefinition> result = Wraps.map(definitions.size());

        // 遍历所有服务名称对应的定义列表
        for (SortedList<ServiceDefinition> value : this.definitions.values()) {
            // 获取列表中优先级最高的定义对象
            ServiceDefinition noneObject = value.first();

            // 如果该定义对象为空，跳过本次循环
            if (null == noneObject) {
                continue;
            }

            // 将服务名称与定义对象存入结果映射
            result.put(noneObject.getName(), noneObject);
        }

        // 返回构建完成的映射表
        return result;
    }

    /**
     * 获取默认实现实例。
     * <p>
     * 首先尝试返回已缓存的 {@code defaultImpl}，
     * 如果不存在则遍历 {@code defaultDefinitions} 列表，
     * 创建并返回第一个可用的实例；框架托管的默认实现从当前定义中实时选择。
     * </p>
     *
     * @param args 实例化参数
     * @return 默认实现实例，若未找到则返回 空
     */
    private T getDefaultImpl(Object... args) {
        ensureInitialized();
        // 如果已经存在默认的实例对象，直接返回
        if (null != defaultImpl) {
            return defaultImpl;
        }

        ServiceDefinition failed = this.failedDefaultDefinition;
        if (failed != null) {
            Object object = failed.newInstance(AutoServiceAutowire.INSTANCE, args);
            if (null != object) {
                return (T) object;
            }
        }

        // 插件默认实现不能写入静态默认缓存，卸载后当前定义视图即不再包含它。
        for (ServiceDefinition definition : getDefinitions(null)) {
            if (definition.isDefault() && isFrameworkManaged(definition)) {
                return (T) definition.getObj();
            }
        }

        // 如果所有尝试都失败，返回空。
        return null;
    }
}
