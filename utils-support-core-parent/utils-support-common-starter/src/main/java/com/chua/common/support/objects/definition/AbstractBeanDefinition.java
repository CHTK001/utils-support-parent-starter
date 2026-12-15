package com.chua.common.support.objects.definition;

import com.chua.common.support.collection.ConcurrentReferenceHashMap;
import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.objects.register.BeanDefinitionRegister;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.utils.ClassUtils;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.objects.inject.BeanDefinitionConfigInjector;
import com.chua.common.support.objects.environment.ConfigValueResolvers;
import com.chua.common.support.objects.inject.BeanDefinitionMethodInjector;
import com.chua.common.support.objects.inject.BeanDefinitionServiceInjector;
import com.chua.common.support.objects.lifecycle.BeanDefinitionLifecycleManager;
import com.chua.common.support.objects.environment.Environment;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.CollectionUtils;

/**
 * Bean 定义抽象基类。
 *
 * <p>提供 Bean 元数据管理的通用实现，包括：
 * <ul>
 *   <li>类型层次缓存（快速判断 Bean 是否可赋值给指定类型）</li>
 *   <li>注解信息缓存（快速判断 Bean 是否标注了指定注解）</li>
 *   <li>依赖注入流程（服务注入 + 配置注入）</li>
 *   <li>Bean 生命周期管理（初始化 + 销毁）</li>
 * </ul></p>
 *
 * <p>子类需要实现 {@link #setBean(Object)} 方法来保存创建的实例。</p>
 *
 * @author CH
 * @since 2024/12/20
 */
@Slf4j
@SuppressWarnings("unchecked")
public abstract class AbstractBeanDefinition implements BeanDefinition {

    /**
     * 初始化状态标志
     *
     * Initialized
     */
    @Getter
    protected final AtomicBoolean initialized = new AtomicBoolean(false);

    /**
     * 销毁状态标志
     *
     * 销毁
     */
    @Getter
    protected final AtomicBoolean destroyed = new AtomicBoolean(false);

    /**
     * 初始化完成信号：赢家线程在 setBean 后计数，失败者在此等待发布完成。
     * <p>替代固定自旋：创建+注入+代理包装耗时远超 1000 次 onSpinWait，
     * 自旋耗尽后返回 null 是真实缺陷（冷并发首访全量落空）。等待有界 30 秒，
     * 超时或被中断时放弃并回落到当前缓存值，不无限阻塞。</p>
     */
    protected final java.util.concurrent.CountDownLatch initDone = new java.util.concurrent.CountDownLatch(1);

    /**
     * 是否启用代理
     *
     * 代理
     */
    @Getter
    @Setter
    private boolean proxy = true;

    /**
     * 优先级，值越大优先级越高
     *
     * 优先级
     */
    @Getter
    @Setter
    private int priority;

    /**
     * Bean 作用域
     *
     * 作用域
     */
    @Getter
    @Setter
    private BeanScope scope = BeanScope.SINGLETON;

    /**
     * Bean 名称
     *
     * 名称
     */
    @Getter
    @Setter
    private String name;

    /**
     * Bean 类型全限定名
     *
     * 类型
     */
    @Getter
    @Setter
    private String type;

    /**
     * Bean 类
     */
    @Getter
    @Setter
    private Class<?> beanClass; // Bean类

    /**
     * 是否可用
     *
     * 可用
     */
    @Getter
    @Setter
    private boolean available = true;

    /**
     * 关联的注册器
     */
    private volatile BeanDefinitionRegister register;

    /**
     * 类级类型层次缓存（Class -> 类型名集合）。
     * <p>原实现每实例各持三字段并各自复制一份集合；同类多 Bean 时重复占用且每次查都要同步。
     * 改静态共享后同类只建一份，弱键随类加载器回收。集合为不可变快照，查时同步短临界区。</p>
     */
    private static final Map<Class<?>, Set<String>> TYPE_HIERARCHY_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>(16));
    private static final Map<Class<?>, Set<String>> ANNOTATION_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>(16));

    /**
     * 当前环境配置，注入时需要
     *
     * 环境
     */
    @Setter
    @Getter
    private Environment environment;

    /**
     * 按名称查找 Bean 的函数，用于服务注入
     */
    @Getter
    @Setter
    protected Function<String, Object> beanNameProvider; // Bean名称提供者

    /**
     * 按类型查找 Bean 的函数，用于服务注入
     */
    @Getter
    @Setter
    protected Function<Class<?>, Object> beanTypeProvider; // Bean类型提供者

    /**
     * 占位符解析最大迭代次数，防止无限循环
     */
    private static final int MAX_PLACEHOLDER_ITERATIONS = 100;

    /**
     * 构造空的抽象 Bean 定义。
     */
    public AbstractBeanDefinition() {
    }

    /**
     * 构造抽象 Bean 定义。
     *
     * @param name      Bean 名称
     * @param beanClass Bean 类
     * @param scope     Bean 作用域
     */
    public AbstractBeanDefinition(String name, Class<?> beanClass, BeanScope scope) {
        this.name = name;
        this.beanClass = beanClass;
        this.scope = scope;
        this.type = beanClass != null ? beanClass.getName() : null;
    }

    /**
     * 获取 Bean 实例，未初始化时自动触发懒加载。
     *
     * <p>调用链：getBean() → 未初始化则 initializeBean() → createInstance() → setBean() → 注入 → 生命周期</p>
     *
     * @return Bean 实例，初始化失败返回 空
     */
    @Override
    public Object getBean() {
        if (!initialized.get()) {
            return initializeBean();
        }
        Object bean = doGetBean();
        if (bean == null && !destroyed.get()) {
            // Another thread won the CAS and is still initializing (initialized==true but
            // setBean not yet done). Wait for completion instead of returning null.
            // Route through initializeBean() so subclass overrides share the same wait.
            return initializeBean();
        }
        return bean;
    }

    /**
     * 子类实现返回已缓存的 Bean 实例。
     *
     * @return Bean 实例，默认返回 空
     */
    protected Object doGetBean() {
        return null;
    }

    /**
     * 无副作用窥视已缓存实例（不触发初始化）。
     * <p>供 containsInstance 判重：已初始化返回缓存实例，未初始化返回 null，
     * 不再为判重而把全部 Bean 提前实例化。</p>
     */
    public Object peekBean() {
        return initialized.get() ? doGetBean() : null;
    }

    /**
     * 保存 Bean 实例。
     *
     * @param bean Bean 实例
     */
    protected void setBean(Object bean) {
    }

    /**
     * 获取类加载器。
     *
     * @return 类加载器
     */
    @Override
    public ClassLoader getClassLoader() {
        Class<?> cl = getBeanClass();
        if (cl != null) {
            return cl.getClassLoader();
        }
        return Thread.currentThread().getContextClassLoader();
    }

    /**
     * 创建 Bean 实例。
     *
     * @return Bean 实例，默认返回 空，子类按需重写
     */
    @Override
    public Object createInstance() {
        return null;
    }

    /**
     * 获取注册
     */
    @Override
    public BeanDefinitionRegister getRegister() {
        return register;
    }

    /**
     * 设置注册
     */
    @Override
    public void setRegister(BeanDefinitionRegister register) {
        this.register = register;
    }

    /**
     * 是否Initialized
     */
    @Override
    public boolean isInitialized() {
        return initialized.get();
    }

    /**
     * 是否销毁
     */
    @Override
    public boolean isDestroyed() {
        return destroyed.get();
    }

    // ==================== 注解检测 ====================

    /**
     * 是否存在注解
     */
    @Override
    public boolean isAnnotationPresent(Class<? extends Annotation> annotationType) {
        if (annotationType == null) {
            return false;
        }
        Class<?> beanClass = getBeanClass();
        if (beanClass == null) {
            return false;
        }
        // 直接检查类上的注解
        if (beanClass.isAnnotationPresent(annotationType)) {
            return true;
        }
        // 从缓存中检查
        return annotationNamesOf(beanClass).contains(annotationType.getName());
    }

    /**
     * 是否存在注解
     */
    @Override
    public boolean isAnnotationPresent(String annotationTypeName) {
        if (StringUtils.isEmpty(annotationTypeName)) {
            return false;
        }
        Class<?> beanClass = getBeanClass();
        if (beanClass == null) {
            return false;
        }
        return annotationNamesOf(beanClass).contains(annotationTypeName);
    }

    /**
     * 获取注解
     */
    @Override
    public <T extends Annotation> T getAnnotation(Class<T> annotationType) {
        if (annotationType == null) {
            return null;
        }
        Class<?> beanClass = getBeanClass();
        if (beanClass == null) {
            return null;
        }
        // 直接从类上获取
        T annotation = beanClass.getAnnotation(annotationType);
        if (annotation != null) {
            return annotation;
        }
        // 从缓存中查找
        if (!annotationNamesOf(beanClass).contains(annotationType.getName())) {
            return null;
        }
        return getAnnotationFromHierarchy(beanClass, annotationType);
    }

    /**
     * 获取注解
     */
    @Override
    public Annotation getAnnotation(String annotationTypeName) {
        if (StringUtils.isEmpty(annotationTypeName)) {
            return null;
        }
        Class<?> beanClass = getBeanClass();
        if (beanClass == null) {
            return null;
        }
        if (!annotationNamesOf(beanClass).contains(annotationTypeName)) {
            return null;
        }
        return getAnnotationFromHierarchy(beanClass, annotationTypeName);
    }

    // ==================== 类型判断 ====================

    /**
     * 是否可赋值从
     */
    @Override
    public boolean isAssignableFrom(Class<?> clazz) {
        if (clazz == null) {
            return false;
        }
        Class<?> beanClass = getBeanClass();
        if (beanClass == null) {
            return false;
        }
        // 直接 JDK 判断
        if (ClassUtils.isAssignable(beanClass, clazz)) {
            return true;
        }
        return typeHierarchyNamesOf(beanClass).contains(clazz.getName());
    }

    /**
     * 是否可赋值从
     */
    @Override
    public boolean isAssignableFrom(String clazz) {
        if (StringUtils.isEmpty(clazz)) {
            return false;
        }
        Class<?> beanClass = getBeanClass();
        if (beanClass == null) {
            return false;
        }
        return typeHierarchyNamesOf(beanClass).contains(clazz);
    }

    /**
     * 是否可赋值转为
     */
    @Override
    public boolean isAssignableTo(Class<?> clazz) {
        if (clazz == null) {
            return false;
        }
        Class<?> beanClass = getBeanClass();
        if (beanClass == null) {
            return false;
        }
        // 直接 JDK 判断
        if (ClassUtils.isAssignable(clazz, beanClass)) {
            return true;
        }
        return typeHierarchyNamesOf(beanClass).contains(clazz.getName());
    }

    /**
     * 是否可赋值转为
     */
    @Override
    public boolean isAssignableTo(String clazz) {
        if (StringUtils.isEmpty(clazz)) {
            return false;
        }
        Class<?> beanClass = getBeanClass();
        if (beanClass == null) {
            return false;
        }
        return typeHierarchyNamesOf(beanClass).contains(clazz);
    }

    /**
     * 是否类型
     */
    @Override
    public boolean isType(Class<?> clazz) {
        if (clazz == null) {
            return false;
        }
        Class<?> beanClass = getBeanClass();
        if (beanClass == null) {
            return false;
        }
        // 直接 JDK 判断
        if (beanClass == clazz || clazz.isAssignableFrom(beanClass)) {
            return true;
        }
        return typeHierarchyNamesOf(beanClass).contains(clazz.getName());
    }

    /**
     * 是否类型
     */
    @Override
    public boolean isType(String clazz) {
        if (StringUtils.isEmpty(clazz)) {
            return false;
        }
        Class<?> beanClass = getBeanClass();
        if (beanClass == null) {
            return false;
        }
        return typeHierarchyNamesOf(beanClass).contains(clazz);
    }

    // ==================== 方法查询 ====================

    /**
     * 获取带指定注解的方法列表
     */
    @Override
    public List<Method> getMethodsWithAnnotation(Class<? extends Annotation> annotationType) {
        if (annotationType == null) {
            return Collections.emptyList();
        }
        return getMethodsWithAnnotation(annotationType.getName());
    }

    /**
     * 获取带指定注解的方法列表
     */
    @Override
    public List<Method> getMethodsWithAnnotation(String annotationTypeName) {
        if (StringUtils.isEmpty(annotationTypeName)) {
            return Collections.emptyList();
        }
        Class<?> beanClass = getBeanClass();
        if (beanClass == null) {
            return Collections.emptyList();
        }
        return ClassUtils.getLocalMethods(beanClass).stream()
                .filter(method -> hasAnnotation(method, annotationTypeName))
                .toList();
    }

    /**
     * 获取方法definitions
     */
    @Override
    public List<MethodDefinition> getMethodDefinitions() {
        Class<?> beanClass = getBeanClass();
        if (beanClass == null) {
            return Collections.emptyList();
        }
        return ClassUtils.getLocalMethods(beanClass).stream()
                .map(method -> new MethodDefinition(this, method))
                .toList();
    }

    /**
     * 获取方法definition
     */
    @Override
    public MethodDefinition getMethodDefinition(Method method) {
        if (method == null || getBeanClass() == null) {
            return null;
        }
        return new MethodDefinition(this, method);
    }

    /**
     * 获取带指定注解的方法列表
     */
    @Override
    public Method getMethodWithAnnotation(Class<? extends Annotation> annotationType) {
        if (annotationType == null) {
            return null;
        }
        return getMethodWithAnnotation(annotationType.getName());
    }

    /**
     * 获取带指定注解的方法列表
     */
    @Override
    public Method getMethodWithAnnotation(String annotationTypeName) {
        if (StringUtils.isEmpty(annotationTypeName)) {
            return null;
        }
        Class<?> beanClass = getBeanClass();
        if (beanClass == null) {
            return null;
        }
        return ClassUtils.getLocalMethods(beanClass).stream()
                .filter(method -> hasAnnotation(method, annotationTypeName))
                .findFirst()
                .orElse(null);
    }

    /**
     * 是否存在带指定注解的方法
     */
    @Override
    public boolean hasMethodWithAnnotation(Class<? extends Annotation> annotationType) {
        if (annotationType == null) {
            return false;
        }
        return hasMethodWithAnnotation(annotationType.getName());
    }

    /**
     * 是否存在带指定注解的方法
     */
    @Override
    public boolean hasMethodWithAnnotation(String annotationTypeName) {
        if (StringUtils.isEmpty(annotationTypeName)) {
            return false;
        }
        Class<?> beanClass = getBeanClass();
        if (beanClass == null) {
            return false;
        }
        return ClassUtils.getLocalMethods(beanClass).stream()
                .anyMatch(method -> hasAnnotation(method, annotationTypeName));
    }

    // ==================== Bean 生命周期 ====================

    /**
     * 初始化Bean
     */
    @Override
    public Object initializeBean() {
        // 已初始化则直接返回
        if (initialized.get()) {
            return getBean();
        }
 // 已销毁则返回 空
        if (destroyed.get()) {
            return null;
        }
        if (initialized.compareAndSet(false, true)) {
            try {
                // 1. 创建原始实例
                Object bean = createInstance();
                if (bean == null) {
                    initialized.set(false);
                    initDone.countDown();
                    return null;
                }
                // 2. 保存实例
                setBean(bean);
 // 3. 依赖注入（@autoinject、@配置值 等）
                injectAndAssemble(bean);
                // 4. 执行生命周期初始化
                BeanDefinitionLifecycleManager.init(this, bean);
                initDone.countDown();
                return bean;
            } catch (Exception e) {
                initialized.set(false);
                initDone.countDown();
                throw e instanceof RuntimeException re ? re : new RuntimeException(e);
            }
        }
        // CAS loser: wait for the winner to publish via setBean + countDown.
        awaitInitDone();
        Object bean = doGetBean();
        if (bean != null) {
            return bean;
        }
        if (destroyed.get()) {
            return null;
        }
        if (!initialized.get()) {
            return initializeBean();
        }
        return null;
    }

    /**
     * 等待赢家线程完成初始化发布（有界 30 秒，被中断则恢复中断位后放弃等待）。
     */
    protected void awaitInitDone() {
        try {
            initDone.await(30, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 销毁Bean
     */
    @Override
    public void destroyBean() {
        if (destroyed.get()) {
            return;
        }
        if (!initialized.get()) {
            return;
        }
        if (destroyed.compareAndSet(false, true)) {
            Object bean = getBean();
            if (bean != null) {
                BeanDefinitionLifecycleManager.destroy(this, bean);
            }
        }
    }

    // ==================== 注入 SPI 与反射元数据缓存 ====================

    /**
     * 空的按名称查找兜底函数（避免每次注入都分配 lambda）。
     */
    private static final Function<String, Object> NULL_NAME_PROVIDER = name -> null;

    /**
     * 空的按类型查找兜底函数（避免每次注入都分配 lambda）。
     */
    private static final Function<Class<?>, Object> NULL_TYPE_PROVIDER = type -> null;

    /**
     * 服务注入器缓存。注入器属于「启动期 SPI」：实现由类路径装配阶段确定，运行期不预期动态增删，
     * 因此按 CAS 缓存 {@code collect()} 结果——此前每次建 Bean 都要重建实例映射、过滤并拷贝列表。
     * 失败时不落缓存，下次调用重试，保持与逐次调用一致的失败语义。
     */
    private static final AtomicReference<List<BeanDefinitionServiceInjector>> SERVICE_INJECTORS = new AtomicReference<>();

    /**
     * 方法注入器缓存（语义同 {@link #SERVICE_INJECTORS}）。
     */
    private static final AtomicReference<List<BeanDefinitionMethodInjector>> METHOD_INJECTORS = new AtomicReference<>();

    /**
     * 配置注入器缓存（语义同 {@link #SERVICE_INJECTORS}）。
     */
    private static final AtomicReference<List<BeanDefinitionConfigInjector>> CONFIG_INJECTORS = new AtomicReference<>();

    /**
     * 全部字段（沿继承链）缓存（弱键：类卸载后条目随加载器回收，不钉住）。
     */
    private static final Map<Class<?>, List<Field>> ALL_FIELDS_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>(64));

    /**
     * 单参 setter 方法缓存（沿继承链，子类优先；弱键，理由同上）。
     */
    private static final Map<Class<?>, Map<String, Method>> SETTER_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>(64));

    /** 摘除某个类的定义层静态缓存条目（类卸载收尾，由 {@code ClassCacheEvictor} 调用）。 */
    public static void evictClassCaches(Class<?> type) {
        if (type == null) {
            return;
        }
        TYPE_HIERARCHY_CACHE.remove(type);
        ANNOTATION_CACHE.remove(type);
        ALL_FIELDS_CACHE.remove(type);
        SETTER_CACHE.remove(type);
    }

    private static List<BeanDefinitionServiceInjector> serviceInjectors() {
        return cachedInjectors(SERVICE_INJECTORS, BeanDefinitionServiceInjector.class);
    }

    private static List<BeanDefinitionMethodInjector> methodInjectors() {
        return cachedInjectors(METHOD_INJECTORS, BeanDefinitionMethodInjector.class);
    }

    private static List<BeanDefinitionConfigInjector> configInjectors() {
        return cachedInjectors(CONFIG_INJECTORS, BeanDefinitionConfigInjector.class);
    }

    /**
     * 按 CAS 缓存 SPI {@code collect()} 结果；并发下重复计算以先到者为准。
     */
    private static <T> List<T> cachedInjectors(AtomicReference<List<T>> cache, Class<T> type) {
        List<T> list = cache.get();
        if (list == null) {
            list = List.copyOf(ServiceProvider.of(type).collect());
            cache.compareAndSet(null, list);
            list = cache.get();
        }
        return list;
    }

    /**
     * 获取类及其父类中所有单参 setter（方法名 -> 方法，子类覆盖父类），结果缓存。
     */
    private static Map<String, Method> settersOf(Class<?> clazz) {
        return SETTER_CACHE.computeIfAbsent(clazz, c -> {
            Map<String, Method> setters = new HashMap<>();
            for (Class<?> current = c; current != null && current != Object.class; current = current.getSuperclass()) {
                for (Method method : current.getDeclaredMethods()) {
                    if (method.getParameterCount() == 1 && method.getName().startsWith("set")) {
                        setters.putIfAbsent(method.getName(), method);
                    }
                }
            }
            return Map.copyOf(setters);
        });
    }

    // ==================== 依赖注入 ====================

    /**
     * 执行 Bean 的依赖注入和装配。
     *
     * <p>包括字段注入（服务注入 + 配置注入）和方法注入。</p>
     *
     * @param instance Bean 实例
     */
    public void injectAndAssemble(Object instance) {
        if (instance == null) {
            return;
        }
        injectFields(instance);
        injectMethods(instance);
    }

    /**
     * 字段注入：遍历所有字段，尝试服务注入和配置注入。
     *
     * @param instance Bean 实例
     */
    protected void injectFields(Object instance) {
        if (instance == null) {
            return;
        }
        List<Field> fields = getAllFields(instance.getClass());
        var serviceInjectors = serviceInjectors();
        var configInjectors = configInjectors();

        for (Field field : fields) {
            // 先服务注入
            try {
                Object serviceValue = injectService(field, instance, serviceInjectors);
                if (serviceValue != null) {
                    setFieldOrSetter(field, instance, serviceValue);
                    continue;
                }
            } catch (Exception e) {
                log.error("注入服务字段失败: {}", field.getName(), e);
                throw e instanceof RuntimeException re ? re : new RuntimeException(e);
            }
            // 后配置注入
            Object configValue = injectConfig(field, instance, configInjectors);
            if (configValue != null) {
                try {
                    setFieldOrSetter(field, instance, configValue);
                } catch (Exception e) {
                    log.warn("注入配置字段失败: {}", field.getName(), e);
                }
            }
        }
    }

    /**
     * 先按字段名找 setter 方法，有则调用 setter，无则直接设字段。
     *
     * <p>setter 查找结果按类缓存（{@link #SETTER_CACHE}），不再以「反射调用失败」探测 setter
     * 是否存在——原实现 {@code ReflectUtils.invoke} 找不到方法时返回 null 而不抛异常，
     * 导致方法末尾的字段回退分支不可达、无 setter 的字段实际永远不会被写入；
     * 这里显式查找后再调用，缺失时真正回退到字段写入。</p>
     *
     * @param field   目标字段
     * @param instance Bean 实例
     * @param value   注入值
     */
    private void setFieldOrSetter(Field field, Object instance, Object value) {
        String fieldName = field.getName();
        if (!fieldName.isEmpty()) {
            String setterName = "set" + Character.toUpperCase(fieldName.charAt(0)) + fieldName.substring(1);
            Method setter = settersOf(instance.getClass()).get(setterName);
            if (setter != null && setter.getParameterTypes()[0] == field.getType()) {
                try {
                    ReflectUtils.setAccessibleAccessible(setter);
                    setter.invoke(instance, value);
                    return;
                } catch (Exception e) {
                    log.warn("setter 调用失败，回退到字段注入: {}.{}", instance.getClass().getSimpleName(), setterName, e);
                }
            }
        }
        ClassUtils.setFieldValue(field, instance.getClass(), value, instance);
    }

    /**
     * 方法注入：遍历所有 setter 方法，尝试注入。
     *
     * @param instance Bean 实例
     */
    protected void injectMethods(Object instance) {
        if (instance == null) {
            return;
        }
        List<Method> methods = ClassUtils.getLocalMethods(instance.getClass());
        var methodInjectors = methodInjectors();
        var configInjectors = configInjectors();
        Function<String, Object> nameProvider = beanNameProvider != null ? beanNameProvider : NULL_NAME_PROVIDER;
        Function<Class<?>, Object> typeProvider = beanTypeProvider != null ? beanTypeProvider : NULL_TYPE_PROVIDER;

        for (Method method : methods) {
            if (method.getParameterCount() == 0) {
                continue;
            }
            boolean injected = false;

            // 先尝试服务注入（按 SPI 链）
            for (BeanDefinitionMethodInjector injector : methodInjectors) {
                if (injector.isSupport(method, this)) {
                    injector.inject(method, instance, this, nameProvider, typeProvider);
                    injected = true;
                    break;
                }
            }
            if (injected) {
                continue;
            }

 // 后尝试配置注入（@配置值 参数），统一解析 字符串 类型表达式
            if (environment != null) {
                for (BeanDefinitionConfigInjector injector : configInjectors) {
                    if (injector.isSupport(method, this)) {
                        Object[] args = injector.inject(method, instance, this, environment);
                        if (args != null) {
                            Parameter[] params = method.getParameters();
                            for (int i = 0; i < args.length; i++) {
                                if (args[i] instanceof String str) {
                                    Object resolved = ConfigValueResolvers.resolve(str, params[i].getType(),
                                            environment);
                                    if (resolved != null) {
                                        args[i] = resolved;
                                    } else {
                                        Object fromEnv = environment.getProperty(str, params[i].getType());
                                        if (fromEnv != null) {
                                            args[i] = fromEnv;
                                        }
                                    }
                                }
                            }
                            try {
                                ReflectUtils.setAccessibleAccessible(method);
                                ReflectUtils.invoke(instance, method.getName(), method.getReturnType(),
                                                    method.getParameterTypes(), args);
                            } catch (Exception e) {
                                log.warn("配置方法注入失败: {}.{}", instance.getClass().getSimpleName(), method.getName(), e);
                            }
                        }
                        break;
                    }
                }
            }
        }
    }

    /**
     * 执行服务注入（通过 SPI 注入器链）。
     *
     * @param field            目标字段
     * @param instance         Bean 实例
     * @param serviceInjectors 服务注入器列表
     * @return 注入的值，null 表示不适配
     */
    protected Object injectService(Field field, Object instance, List<BeanDefinitionServiceInjector> serviceInjectors) {
        if (CollectionUtils.isEmpty(serviceInjectors)) {
            return null;
        }
        for (BeanDefinitionServiceInjector injector : serviceInjectors) {
            if (injector.isSupport(field, this)) {
                Function<String, Object> nameProvider = beanNameProvider != null ? beanNameProvider : NULL_NAME_PROVIDER;
                Function<Class<?>, Object> typeProvider = beanTypeProvider != null ? beanTypeProvider : NULL_TYPE_PROVIDER;
                return injector.inject(field, instance, this, nameProvider, typeProvider);
            }
        }
        return null;
    }

    /**
     * 执行配置注入（通过 SPI 注入器链）。
     *
     * @param field           目标字段
     * @param instance        Bean 实例
     * @param configInjectors 配置注入器列表
     * @return 注入的值，null 表示不适配
     */
    protected Object injectConfig(Field field, Object instance, List<BeanDefinitionConfigInjector> configInjectors) {
        if (CollectionUtils.isEmpty(configInjectors)) {
            return null;
        }
        if (environment == null) {
            return null;
        }
        for (BeanDefinitionConfigInjector injector : configInjectors) {
            if (injector.isSupport(field, this)) {
                Object value = injector.inject(field, instance, this, environment);
                if (value instanceof String str) {
 // 统一处理表达式（${} / #{}）和直接 键 查找
                    Object resolved = ConfigValueResolvers.resolve(str, field.getType(), environment);
                    if (resolved != null) {
                        return resolved;
                    }
                    Object fromEnv = environment.getProperty(str, field.getType());
                    if (fromEnv != null) {
                        return fromEnv;
                    }
                }
                return value;
            }
        }
        return null;
    }

    /**
     * 获取类及其所有父类的所有字段（包括私有字段）。
     *
     * <p>结果按类缓存（{@link #ALL_FIELDS_CACHE}，Entry 软可达），同一类的重复实例化
     * 不再反复沿继承链做反射扫描。</p>
     *
     * @param clazz 目标类
     * @return 所有字段列表
     */
    protected List<Field> getAllFields(Class<?> clazz) {
        return ALL_FIELDS_CACHE.computeIfAbsent(clazz, c -> {
            List<Field> fields = Wraps.list();
            Class<?> current = c;
            while (current != null && current != Object.class) {
                fields.addAll(Arrays.asList(current.getDeclaredFields()));
                current = current.getSuperclass();
            }
            return List.copyOf(fields);
        });
    }

    // ==================== 类型缓存 ====================

    /**
     * 类级类型层次名集合（同类共享，只建一次）。
     */
    private static Set<String> typeHierarchyNamesOf(Class<?> beanClass) {
        if (beanClass == null) {
            return Collections.emptySet();
        }
        synchronized (TYPE_HIERARCHY_CACHE) {
            return TYPE_HIERARCHY_CACHE.computeIfAbsent(beanClass, c -> {
                Set<String> hierarchy = Wraps.set();
                collectTypeHierarchy(c, hierarchy);
                return Set.copyOf(hierarchy);
            });
        }
    }

    /**
     * 类级注解类型名集合（同类共享，只建一次）。
     */
    private static Set<String> annotationNamesOf(Class<?> beanClass) {
        if (beanClass == null) {
            return Collections.emptySet();
        }
        synchronized (ANNOTATION_CACHE) {
            return ANNOTATION_CACHE.computeIfAbsent(beanClass, c -> {
                Set<String> annotations = Wraps.set();
                collectAnnotationTypes(c, annotations);
                return Set.copyOf(annotations);
            });
        }
    }

    /**
     * 收集类型层次结构中的所有类型名。
     *
     * @param type 当前类型
     * @param out  输出集合
     */
    private static void collectTypeHierarchy(Class<?> type, Set<String> out) {
        if (type == null || type == Object.class) {
            return;
        }
        out.add(type.getName());
        for (Class<?> iface : type.getInterfaces()) {
            collectTypeHierarchy(iface, out);
        }
        collectTypeHierarchy(type.getSuperclass(), out);
    }

    /**
     * 收集类型层次结构中所有注解类型名。
     *
     * @param type 当前类型
     * @param out  输出集合
     */
    private static void collectAnnotationTypes(Class<?> type, Set<String> out) {
        if (type == null || type == Object.class) {
            return;
        }
        for (Annotation a : type.getAnnotations()) {
            out.add(a.annotationType().getName());
        }
        for (Class<?> iface : type.getInterfaces()) {
            collectAnnotationTypes(iface, out);
        }
        collectAnnotationTypes(type.getSuperclass(), out);
    }

    /**
     * 从类型层次结构中获取指定注解。
     *
     * @param type           当前类型
     * @param annotationType 注解类型
     * @param <T>            注解泛型
     * @return 找到的注解，不存在返回 空
     */
    private static <T extends Annotation> T getAnnotationFromHierarchy(Class<?> type, Class<T> annotationType) {
        if (type == null || type == Object.class) {
            return null;
        }
        T annotation = type.getAnnotation(annotationType);
        if (annotation != null) {
            return annotation;
        }
        for (Class<?> iface : type.getInterfaces()) {
            T fromIface = getAnnotationFromHierarchy(iface, annotationType);
            if (fromIface != null) {
                return fromIface;
            }
        }
        return getAnnotationFromHierarchy(type.getSuperclass(), annotationType);
    }

    /**
     * 从类型层次结构中按类名获取注解。
     *
     * @param type               当前类型
     * @param annotationTypeName 注解类型名
     * @return 找到的注解，不存在返回 空
     */
    private static Annotation getAnnotationFromHierarchy(Class<?> type, String annotationTypeName) {
        if (type == null || type == Object.class) {
            return null;
        }
        for (Annotation a : type.getAnnotations()) {
            if (a.annotationType().getName().equals(annotationTypeName)) {
                return a;
            }
        }
        for (Class<?> iface : type.getInterfaces()) {
            Annotation fromIface = getAnnotationFromHierarchy(iface, annotationTypeName);
            if (fromIface != null) {
                return fromIface;
            }
        }
        return getAnnotationFromHierarchy(type.getSuperclass(), annotationTypeName);
    }

    /**
     * 判断方法是否标注了指定注解（按类名）。
     *
     * @param method             方法
     * @param annotationTypeName 注解类型名
     * @return 是否标注
     */
    private static boolean hasAnnotation(Method method, String annotationTypeName) {
        if (method == null) {
            return false;
        }
        for (Annotation a : method.getAnnotations()) {
            if (a.annotationType().getName().equals(annotationTypeName)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 转为字符串
     */
    @Override
    public String toString() {
        return getType();
    }
}
