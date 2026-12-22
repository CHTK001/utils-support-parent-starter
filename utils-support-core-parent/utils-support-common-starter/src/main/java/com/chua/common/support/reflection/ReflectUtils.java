package com.chua.common.support.reflection;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.modules.ModuleLoader;
import lombok.extern.slf4j.Slf4j;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import java.lang.invoke.*;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Function;
import com.chua.common.support.utils.StringUtils;

/**
 * 统一反射工具类 — 基于 方法处理 + lambdametafactory 实现。
 *
 * <p>所有反射操作必须通过本类完成，禁止在业务代码中直接调用 {@code java.lang.reflect} API。</p>
 *
 * <h3>核心能力</h3>
 * <ul>
 *   <li>方法调用：{@link #invoke}, {@link #invokeStatic}, {@link #invokeMethod}</li>
 *   <li>字段读写：{@link #getField}, {@link #setField}, {@link #findField}</li>
 *   <li>实例化：{@link #instantiate}, {@link #forName}</li>
 *   <li>动态代理：{@link #newProxy}</li>
 *   <li>Lambda 工厂：{@link #asFunctionalInterface}</li>
 *   <li>方法/构造器元数据查找：{@link #findMethod}, {@link #findDeclaredMethod},
 *   {@link #findDeclaredConstructors}（仅在需要 {@code Method}/{@code Constructor} 元数据时使用，
 *   纯调用请优先用 {@link #invoke} 系列方法）</li>
 * </ul>
 *
 * <h3>缓存策略</h3>
 * <p>所有 MethodHandle 和 FieldHandle 均按 (class, name, paramTypes) 键缓存，首次查找后零开销。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
public final class ReflectUtils {


    // ==================== 缓存 ====================

    /**
     * 按 owner 类弱键的句柄表：HandleKey 是 record 强持有 Class，WeakHashMap 以 record 为键
     * 永远不会弱（键对象本身可达）。故按 owner 分桶：外层 WeakHashMap[Class -> Map[op,handle]]，
     * owner 死亡即整桶回收。computeIfAbsent 在同一同步块内。
     */
    static final class HandleCache extends java.util.AbstractMap<Object, MethodHandle> {
        private final Map<Class<?>, Map<String, MethodHandle>> buckets =
                Collections.synchronizedMap(new WeakHashMap<>(64));

        private HandleKey keyOf(Object key) {
            return key instanceof HandleKey hk ? hk : null;
        }

        @Override public MethodHandle get(Object key) {
            HandleKey hk = keyOf(key);
            if (hk == null || hk.owner() == null) {
                return null;
            }
            synchronized (buckets) {
                Map<String, MethodHandle> b = buckets.get(hk.owner());
                return b == null ? null : b.get(hk.op());
            }
        }

        @Override public MethodHandle put(Object key, MethodHandle value) {
            HandleKey hk = keyOf(key);
            if (hk == null || hk.owner() == null) {
                return null;
            }
            synchronized (buckets) {
                return buckets.computeIfAbsent(hk.owner(), o -> new java.util.HashMap<>()).put(hk.op(), value);
            }
        }

        @Override public MethodHandle computeIfAbsent(Object key,
                java.util.function.Function<? super Object, ? extends MethodHandle> mappingFunction) {
            HandleKey hk = keyOf(key);
            if (hk == null || hk.owner() == null) {
                return null;
            }
            synchronized (buckets) {
                Map<String, MethodHandle> b = buckets.computeIfAbsent(hk.owner(), o -> new java.util.HashMap<>());
                return b.computeIfAbsent(hk.op(), op -> mappingFunction.apply(key));
            }
        }

        @Override public boolean containsKey(Object key) { return get(key) != null; }
        @Override public void clear() { buckets.clear(); }
        @Override public int size() {
            synchronized (buckets) {
                int n = 0;
                for (Map<String, MethodHandle> b : buckets.values()) {
                    n += b.size();
                }
                return n;
            }
        }
        @Override public java.util.Set<Map.Entry<Object, MethodHandle>> entrySet() {
            Set<Map.Entry<Object, MethodHandle>> out = new java.util.LinkedHashSet<>();
            synchronized (buckets) {
                buckets.forEach((owner, b) -> b.forEach((op, h) -> out.add(new java.util.AbstractMap.SimpleEntry<>(new HandleKey(owner, op), h))));
            }
            return out;
        }
        void removeOwner(Class<?> type) {
            synchronized (buckets) {
                buckets.remove(type);
            }
        }
        void clearHandlesFor(Class<?> type) { removeOwner(type); }
    }

    /**
     * 方法处理 缓存（按 owner 弱键，见 HandleCache）。
     */
    private static final HandleCache METHOD_HANDLE_CACHE = new HandleCache();

    /**
     * 方法句柄缓存键。
     *
     * <p>必须把 {@link Class} <b>本体</b>放进键里，而不是只用类名：动态编译
     * （{@code JdkCompiler}）每次重编都用**新的类加载器**装载同名类。若只用类名做键，
     * 第二次编译同名类时会命中上一次那条属于**旧 Class** 的句柄，随后
     * {@code clazz.cast(handle.invoke())} 抛 {@link ClassCastException}，
     * 被 {@link #instantiate(Class)} 吞成 null，上层就报「无法实例化」——
     * 表现为同一条任务时好时坏（首次跑成功、重编后失败）。
     * record 的相等性按组件比较，{@code Class} 相等即同一个类本体，天然按类加载器区分。</p>
     *
     * @param owner 目标类本体（不是类名）
     * @param op    操作签名描述
     */
    private record HandleKey(Class<?> owner, String op) {
    }

    /**
     * 字段 getter 方法处理 缓存（按 owner 弱键，理由同 METHOD_HANDLE_CACHE）。
     */
    private static final HandleCache FIELD_GETTER_CACHE = new HandleCache();

    /**
     * 字段 setter 方法处理 缓存（按 owner 弱键，理由同上）。
     */
    private static final HandleCache FIELD_SETTER_CACHE = new HandleCache();

    /**
     * 类加载 缓存：键为类名字符串，值为 Class 本体（弱值，与 ClassUtils 同口径）。
     * <p>值用 WeakReference 持有，避免按名强表钉住动态类加载器；显式 {@link #evict(Class)} 仍可摘除。</p>
     */
    private static final Map<String, Class<?>> CLASS_NAME_CACHE =
            new com.chua.common.support.utils.ClassUtils.WeakClassValueMap();

    /**
     * 声明构造器缓存：构造器集合在类加载后不再变化，按类缓存消除重复的 JVM 元数据复制
     * （{@code getDeclaredConstructors()} 每次调用都会在 JVM 侧复制元数据并分配新数组）。
     * <p>弱键：类卸载后条目随类加载器回收，不钉住动态/脚本类；值数组含 Constructor 本体，
     * 故键必须弱、值由键存活期间保持。</p>
     */
    private static final Map<Class<?>, Constructor<?>[]> DECLARED_CONSTRUCTOR_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>(64));

    /**
     * 声明构造器缓存条目上限，防止动态生成类等极端场景下无界增长
     */
    private static final int DECLARED_CONSTRUCTOR_CACHE_MAX = 4096;

    /**
     * 可持久化字段缓存：ORM 引擎按行摊平实体时逐行查询，按实体类缓存继承链字段清单。
     * 缓存值为不可变列表（{@code List.copyOf}），调用方只读。
     */
    private static final Map<Class<?>, java.util.List<java.lang.reflect.Field>> PERSISTENT_FIELDS_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>(64));

    /**
     * 可持久化字段缓存条目上限
     */
    private static final int PERSISTENT_FIELDS_CACHE_MAX = 4096;

    /**
     * 声明字段缓存：字段集合在类加载后不再变化，按类缓存消除重复的 JVM 元数据复制
     */
    private static final Map<Class<?>, Field[]> DECLARED_FIELDS_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>(64));

    /**
     * 声明方法缓存（含私有，不含继承）
     */
    private static final Map<Class<?>, Method[]> DECLARED_METHODS_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>(64));

    /**
     * 公共方法缓存（含父类/接口继承，语义同 {@code getMethods()}）
     */
    private static final Map<Class<?>, Method[]> PUBLIC_METHODS_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>(64));

    /**
     * 反射元数据缓存条目上限，防止动态生成类等极端场景下无界增长
     */
    private static final int REFLECT_METADATA_CACHE_MAX = 4096;

    /**
     * 方法处理.Lookup 实例
     */
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();

    /**
     * 私有构造，禁止实例化
     */
    private ReflectUtils() {
    }

    // ==================== Class 加载 ====================

    /**
     * 加载类（带缓存）。
     *
     * <p>底层调用 {@code Class.forName}（反射基础设施豁免，见规约 1.10）；
     * 加载失败时记录 debug 日志并返回 {@code null}，不抛异常。</p>
     *
     * @param className 全限定类名，为 null 或空时返回 null
     * @return Class 对象，加载失败返回 null
     */
    public static Class<?> forName(String className) {
        if (StringUtils.isEmpty(className)) {
            return null;
        }
        return CLASS_NAME_CACHE.computeIfAbsent(className, it -> {
            try {
                return Class.forName(it); // ReflectUtils 为反射基础设施本体（Class 加载封装）
            } catch (ClassNotFoundException e) {
                log.debug("[ReflectUtils] 类加载失败: {}", className);
                return null;
            }
        });
    }

    /**
     * 加载类（指定 类加载，带缓存）。
     *
     * <p>底层调用 {@code Class.forName}（反射基础设施豁免，见规约 1.10）；
     * 指定 initialize=true 以触发类的静态初始化（SPI 注册器依赖）。</p>
     *
     * @param className   全限定类名，为 null 或空时返回 null
     * @param classLoader 类加载器，为 null 时使用线程上下文类加载器
     * @return Class 对象，加载失败返回 null
     */
    public static Class<?> forName(String className, ClassLoader classLoader) {
        if (StringUtils.isEmpty(className)) {
            return null;
        }
        String key = className + "@" + (classLoader == null ? "system" : System.identityHashCode(classLoader));
        return CLASS_NAME_CACHE.computeIfAbsent(key, it -> {
            try {
                int idx = it.lastIndexOf('@');
                String clsName = it.substring(0, idx);
                ClassLoader cl = idx >= 0 ? classLoader : Thread.currentThread().getContextClassLoader();
                // initialize=true：触发静态块（SPI 注册器依赖类初始化执行 registerAll 等逻辑）
                return cl != null
                        ? Class.forName(clsName, true, cl)
                        : Class.forName(clsName); // ReflectUtils 为反射基础设施本体（Class 加载封装）
            } catch (ClassNotFoundException e) {
                log.debug("[ReflectUtils] 类加载失败: {}", className);
                return null;
            }
        });
    }

    /**
     * 加载类并校验其是否兼容指定的返回类型（泛型安全，避免外部强转）。
     *
     * @param className  全限定类名
     * @param returnType 期望的返回类型
     * @param <T>        泛型类型参数
     * @return 类型兼容时返回对应 {@link Class}，加载失败或不兼容返回 {@code null}
     */
    @SuppressWarnings("unchecked")
    public static <T> Class<T> forName(String className, Class<T> returnType) {
        Class<?> aClass = forName(className);
        if (aClass == null || !returnType.isAssignableFrom(aClass)) {
            return null;
        }
        return (Class<T>) (Class<?>) aClass;
    }

    /**
     * 加载类（指定 类加载）并校验其是否兼容指定的返回类型（泛型安全，避免外部强转）。
     *
     * @param className   全限定类名
     * @param classLoader 类加载器
     * @param returnType  期望的返回类型
     * @param <T>         泛型类型参数
     * @return 类型兼容时返回对应 {@link Class}，加载失败或不兼容返回 {@code null}
     */
    @SuppressWarnings("unchecked")
    public static <T> Class<T> forName(String className, ClassLoader classLoader, Class<T> returnType) {
        Class<?> aClass = forName(className, classLoader);
        if (aClass == null || !returnType.isAssignableFrom(aClass)) {
            return null;
        }
        return (Class<T>) (Class<?>) aClass;
    }

    /**
     * 仅加载类但不触发静态初始化。
     *
     * <p>供可选依赖存在性探测、SPI 扫描等只需确认类可解析、不得执行静态块的场景使用；
     * 不等价于 {@link #forName(String, ClassLoader)}（后者会初始化）。加载失败返回 null。</p>
     *
     * @param className   全限定类名，为 null 或空时返回 null
     * @param classLoader 类加载器；为 null 时与 {@link Class#forName(String, boolean, ClassLoader)}
     *                    的三参语义一致，走 bootstrap 加载器
     * @return Class 对象，加载失败返回 null
     */
    public static Class<?> forNameWithoutInit(String className, ClassLoader classLoader) {
        if (StringUtils.isEmpty(className)) {
            return null;
        }
        String loaderKey = classLoader == null ? "bootstrap" : String.valueOf(System.identityHashCode(classLoader));
        String key = className + "@" + loaderKey + "#noinit";
        return CLASS_NAME_CACHE.computeIfAbsent(key, it -> {
            try {
                return Class.forName(className, false, classLoader); // ReflectUtils 为反射基础设施本体（仅加载不初始化封装）
            } catch (Throwable e) {
                log.debug("[ReflectUtils] 类加载失败（仅加载）: {}", className);
                return null;
            }
        });
    }

    /**
     * 加载类（保留受检异常语义）。
     *
     * <p>与 {@link #forName(String)} 同为 {@code Class.forName} 的唯一受控入口，区别是类不存在时
     * 抛 {@link ClassNotFoundException} 而不是返回 {@code null}，供需要保留原有
     * {@code throws}/{@code catch} 语义的调用方使用。业务代码一律经本类加载类，
     * 不直接调用 {@code Class.forName}。</p>
     *
     * @param className 全限定类名
     * @return Class 对象
     * @throws ClassNotFoundException 类不存在
     */
    public static Class<?> loadClass(String className) throws ClassNotFoundException {
        return Class.forName(className); // ReflectUtils 为反射基础设施本体（Class 加载封装）
    }

    /**
     * 加载类（指定类加载器并触发静态初始化，保留受检异常语义）。
     *
     * <p>语义与 {@code Class.forName(className, true, classLoader)} 完全一致：{@code classLoader}
     * 为 {@code null} 时由 bootstrap 加载器解析。</p>
     *
     * @param className   全限定类名
     * @param classLoader 类加载器，可为 null（bootstrap）
     * @return Class 对象
     * @throws ClassNotFoundException 类不存在
     */
    public static Class<?> loadClass(String className, ClassLoader classLoader) throws ClassNotFoundException {
        return loadClass(className, true, classLoader);
    }

    /**
     * 加载类（保留受检异常语义，初始化开关由调用方决定）。
     *
     * <p>语义与 {@code Class.forName(className, initialize, classLoader)} 完全一致，供
     * 「仅探测、不触发静态块」或按变量决定是否初始化的调用方使用。</p>
     *
     * @param className   全限定类名
     * @param initialize  是否触发类静态初始化
     * @param classLoader 类加载器，可为 null（bootstrap）
     * @return Class 对象
     * @throws ClassNotFoundException 类不存在
     */
    public static Class<?> loadClass(String className, boolean initialize, ClassLoader classLoader)
            throws ClassNotFoundException {
        return Class.forName(className, initialize, classLoader); // ReflectUtils 为反射基础设施本体（Class 加载封装）
    }

    // ==================== 构造器 / 可访问性 ====================

    /**
     * 按参数类型匹配一个已声明构造器（含可赋值兼容）。
     *
     * <p>供 SPI、代理等基础设施复用；业务代码需要实例化时优先用
     * {@link #instantiate(Class, Object...)}。</p>
     *
     * @param type     目标类型，不能为 null
     * @param argTypes 参数类型数组，不能为 null
     * @param <T>      目标类型
     * @return 匹配的构造器；参数数量或类型不匹配时返回 null
     */
    @SuppressWarnings("unchecked")
    public static <T> Constructor<T> getConstructor(Class<T> type, Class<?>[] argTypes) {
        if (null == type || null == argTypes) {
            return null;
        }
        for (Constructor<?> constructor : declaredConstructors(type)) {
            Class<?>[] parameterTypes = constructor.getParameterTypes();
            if (parameterTypes.length != argTypes.length) {
                continue;
            }
            boolean matched = true;
            for (int i = 0; i < parameterTypes.length; i++) {
                Class<?> parameterType = parameterTypes[i];
                Class<?> argType = argTypes[i];
                boolean assignable = argType == parameterType
                        || parameterType.isAssignableFrom(argType)
                        || Void.class.isAssignableFrom(argType)
                        || void.class.isAssignableFrom(argType);
                if (!assignable) {
                    matched = false;
                    break;
                }
            }
            if (matched) {
                return (Constructor<T>) constructor;
            }
        }
        return null;
    }

    /**
     * 取类的声明构造器数组（带缓存）。
     *
     * <p>构造器集合在类加载完成后不再变化；{@code getDeclaredConstructors()} 每次调用
     * 都会在 JVM 侧复制元数据并分配新数组，而本查询位于 SPI 实例化、动态代理、Bean 装配
     * 的公共热路径上，按类缓存可消除重复的元数据读取。缓存容量封顶，超出后退化为
     * 每次直读（行为不变），防止动态生成类场景下无界膨胀。</p>
     *
     * @param type 目标类，不为 null
     * @return 声明构造器数组（命中缓存时为共享数组，调用方不得修改数组内容）
     */
    private static Constructor<?>[] declaredConstructors(Class<?> type) {
        Constructor<?>[] cached = DECLARED_CONSTRUCTOR_CACHE.get(type);
        if (null != cached) {
            return cached;
        }
        Constructor<?>[] constructors =
                type.getDeclaredConstructors(); // ReflectUtils 为反射基础设施本体（构造器元数据封装）
        if (DECLARED_CONSTRUCTOR_CACHE.size() < DECLARED_CONSTRUCTOR_CACHE_MAX) {
            DECLARED_CONSTRUCTOR_CACHE.put(type, constructors);
        }
        return constructors;
    }

    /**
     * 取类的声明字段数组（带缓存）。
     *
     * <p>字段集合在类加载完成后不再变化；{@code getDeclaredFields()} 每次调用都会在
     * JVM 侧复制元数据并分配新数组，按类缓存可消除重复读取。缓存容量封顶，超出后
     * 退化为每次直读（行为不变）。</p>
     *
     * @param type 目标类，不为 null
     * @return 声明字段数组（命中缓存时为共享数组，调用方不得修改数组内容）
     */
    private static Field[] declaredFields(Class<?> type) {
        Field[] cached = DECLARED_FIELDS_CACHE.get(type);
        if (null != cached) {
            return cached;
        }
        Field[] fields =
                type.getDeclaredFields(); // ReflectUtils 为反射基础设施本体（字段元数据封装）
        if (DECLARED_FIELDS_CACHE.size() < REFLECT_METADATA_CACHE_MAX) {
            DECLARED_FIELDS_CACHE.put(type, fields);
        }
        return fields;
    }

    /**
     * 取类的声明方法数组（带缓存，含私有、不含继承）。
     *
     * @param type 目标类，不为 null
     * @return 声明方法数组（命中缓存时为共享数组，调用方不得修改数组内容）
     */
    private static Method[] declaredMethods(Class<?> type) {
        Method[] cached = DECLARED_METHODS_CACHE.get(type);
        if (null != cached) {
            return cached;
        }
        Method[] methods =
                type.getDeclaredMethods(); // ReflectUtils 为反射基础设施本体（方法元数据封装）
        if (DECLARED_METHODS_CACHE.size() < REFLECT_METADATA_CACHE_MAX) {
            DECLARED_METHODS_CACHE.put(type, methods);
        }
        return methods;
    }

    /**
     * 取类的全部公共方法数组（带缓存，含父类/接口继承，语义同 {@code getMethods()}）。
     *
     * @param type 目标类，不为 null
     * @return 公共方法数组（命中缓存时为共享数组，调用方不得修改数组内容）
     */
    private static Method[] publicMethods(Class<?> type) {
        Method[] cached = PUBLIC_METHODS_CACHE.get(type);
        if (null != cached) {
            return cached;
        }
        Method[] methods =
                type.getMethods(); // ReflectUtils 为反射基础设施本体（方法元数据封装）
        if (PUBLIC_METHODS_CACHE.size() < REFLECT_METADATA_CACHE_MAX) {
            PUBLIC_METHODS_CACHE.put(type, methods);
        }
        return methods;
    }

    /**
     * 设置反射对象（Method / Field / Constructor）的可访问性。
     *
     * <p>这是全项目唯一的 {@code setAccessible} 实现；{@code ClassUtils#setAccessible}
     * 只保留兼容入口并委托到这里。</p>
     *
     * @param object 目标反射对象，为 null 时返回 false
     * @return 实际执行了 setAccessible(true) 时返回 true，否则返回 false
     */
    public static boolean setAccessible(Object object) {
        try {
            ModuleLoader.exportAllToAll();
        } catch (Throwable ignored) {
            // GraalVM native-image / 模块化环境下模块导出不可用时静默忽略
        }
        if (null == object) {
            return false;
        }
        if (object instanceof Method method && !method.isAccessible()) {
            method.setAccessible(true);
            return true;
        }
        if (object instanceof Field field && !field.isAccessible()) {
            field.setAccessible(true);
            if (Modifier.isPrivate(field.getModifiers()) && Modifier.isFinal(field.getModifiers())) {
                try {
                    Field modifiersField = Field.class.getDeclaredField("modifiers");
                    modifiersField.setAccessible(true);
                    modifiersField.setInt(field, field.getModifiers() & ~Modifier.FINAL);
                    return true;
                } catch (NoSuchFieldException e) {
                    return false;
                } catch (IllegalAccessException e) {
                    throw new RuntimeException("移除 final 修饰符失败: " + e.getMessage(), e);
                }
            }
        }
        if (object instanceof Constructor<?> constructor && !constructor.isAccessible()) {
            constructor.setAccessible(true);
            return true;
        }
        return false;
    }

    /**
     * 受控逃生口：仅为反射对象（Method / Field / Constructor）开启可访问性。
     *
     * <p>与 {@link #setAccessible(Object)} 的区别：本方法<b>只</b>调用
     * {@code setAccessible(true)}，不做 {@code private final} 字段修饰符处理等其它副作用，
     * 供仅需访问控制的反射元数据场景使用。</p>
     *
     * <p>仅供基础设施代码（导出元数据解析、ORM 引擎、代理工厂等）在无法改用本类
     * 高级 API（{@link #invoke}、{@link #getField}、{@link #setField}、
     * {@link #newInstance} 等）时收口使用；业务代码仍禁止直接调用
     * {@code java.lang.reflect} 的 {@code setAccessible}。</p>
     *
     * @param accessibleObject 目标反射对象，为 null 时忽略
     * @return 实际执行了 setAccessible(true) 时返回 true，否则返回 false
     */
    public static boolean setAccessibleAccessible(AccessibleObject accessibleObject) {
        if (null == accessibleObject || accessibleObject.isAccessible()) {
            return false;
        }
        try {
            ModuleLoader.exportAllToAll();
        } catch (Throwable ignored) {
            // GraalVM native-image / 模块化环境下模块导出不可用时静默忽略
        }
        accessibleObject.setAccessible(true);
        return true;
    }

    /**
     * 通过构造器实例化对象，保留受检异常语义。
     *
     * <p>与 {@link #instantiate(Class, Object...)} 的区别：本方法不吞异常，供需要
     * 记录失败原因的调用方（如 {@code ClassUtils}）使用。</p>
     *
     * @param constructor 目标构造器
     * @param args        构造参数
     * @param <T>         目标类型
     * @return 实例
     * @throws ReflectiveOperationException 构造器不可访问、参数不匹配或构造过程抛错
     */
    public static <T> T newInstance(Constructor<T> constructor, Object... args)
            throws ReflectiveOperationException {
        if (null == constructor) {
            throw new NoSuchMethodException("constructor is null");
        }
        setAccessible(constructor);
        return constructor.newInstance(args);
    }

    // ==================== 方法调用 ====================

    /**
     * 调用实例方法（方法处理 路径）。
     *
     * <p>找不到方法或调用异常时记录日志并返回 null，不向上抛出异常。</p>
     *
     * @param target       目标对象，静态方法传 null
     * @param methodName   方法名
     * @param returnType   返回类型
     * @param argTypes     参数类型数组
     * @param args         参数值
     * @return 方法返回值，未找到方法或调用异常时返回 null
     */
    public static Object invoke(Object target, String methodName, Class<?> returnType,
                                Class<?>[] argTypes, Object... args) {
        try {
            Class<?> targetClass = target == null ? Object.class : target.getClass();
            MethodHandle handle = findMethodHandle(targetClass, methodName, returnType, argTypes);
            if (handle == null) {
                log.warn("[ReflectUtils] 未找到方法: {}.{}({})",
                        targetClass.getSimpleName(), methodName, formatTypes(argTypes));
                return null;
            }
            if (target != null) {
                handle = handle.bindTo(target);
            }
            return handle.invokeWithArguments(args);
        } catch (Throwable e) {
            log.debug("[ReflectUtils] 方法调用异常: {}.{}({})",
                    target == null ? "?" : target.getClass().getSimpleName(), methodName, formatTypes(argTypes), e);
            return null;
        }
    }

    /**
     * 调用实例方法（自动推断参数类型）。
     *
     * @param target     目标对象
     * @param methodName 方法名
     * @param returnType 返回类型
     * @param args       参数值
     * @return 方法返回值，未找到方法或调用异常时返回 null
     */
    public static Object invoke(Object target, String methodName, Class<?> returnType, Object... args) {
        Class<?>[] argTypes = inferArgTypes(args);
        return invoke(target, methodName, returnType, argTypes, args);
    }

    /**
     * 调用无参实例方法。
     *
     * @param target     目标对象
     * @param methodName 方法名
     * @param returnType 返回类型
     * @return 方法返回值，未找到方法或调用异常时返回 null
     */
    public static Object invoke(Object target, String methodName, Class<?> returnType) {
        return invoke(target, methodName, returnType, new Class<?>[0], new Object[0]);
    }

    /**
     * 代理调用：按 JDK 动态代理传入的方法元数据在目标对象上调用。
     *
     * <p>与 {@link #invoke(Object, String, Class<?>, Class[], Object...)} 的"失败返回 null"不同，
     * 本方法把目标方法的原始异常（解开 {@code InvocationTargetException}）原样抛出，
     * 供 JDBC {@code InvocationHandler} 这类必须保留异常语义的场景使用。</p>
     *
     * @param target 目标对象
     * @param method 方法元数据
     * @param args   实参，可为空
     * @return 方法返回值
     * @throws Throwable 目标方法抛出的原始异常
     */
    public static Object invokeProxy(Object target, java.lang.reflect.Method method, Object[] args) throws Throwable {
        try {
            method.setAccessible(true);
            return method.invoke(target, args);
        } catch (java.lang.reflect.InvocationTargetException ex) {
            throw ex.getTargetException();
        }
    }

    /**
     * 取方法名（空安全）。
     *
     * @param method 方法元数据，可为空
     * @return 方法名；method 为空时返回空串
     */
    public static String methodName(java.lang.reflect.Method method) {
        return method == null ? "" : method.getName();
    }

    /**
     * 调用静态方法。
     *
     * <p>找不到方法或调用异常时记录日志并返回 null，不向上抛出异常。</p>
     *
     * @param clazz      目标类
     * @param methodName 方法名
     * @param returnType 返回类型
     * @param argTypes   参数类型数组
     * @param args       参数值
     * @return 方法返回值，未找到方法或调用异常时返回 null
     */
    public static Object invokeStatic(Class<?> clazz, String methodName, Class<?> returnType,
                                      Class<?>[] argTypes, Object... args) {
        try {
            MethodHandle handle = findStaticMethodHandle(clazz, methodName, returnType, argTypes);
            if (handle == null) {
                log.warn("[ReflectUtils] 未找到静态方法: {}.{}({})",
                        clazz.getSimpleName(), methodName, formatTypes(argTypes));
                return null;
            }
            return handle.invokeWithArguments(args);
        } catch (Throwable e) {
            log.debug("[ReflectUtils] 静态方法调用异常: {}.{}({})",
                    clazz.getSimpleName(), methodName, formatTypes(argTypes), e);
            return null;
        }
    }

    /**
     * 调用实例方法（目标对象 + 方法名，自动推断参数类型，失败返回 {@code null}）。
     *
     * <p>反射桥接内置/预览 API 时的便捷入口；与带 {@code returnType} 的重载同语义，
     * 只是省去调用方逐个写返回类型。宿主桥（OSGi/SPI）跨类加载器调用时亦用此形。</p>
     *
     * @param target     目标对象
     * @param methodName 方法名
     * @param args       参数值
     * @return 方法返回值，未找到方法或调用异常时返回 {@code null}
     */
    public static Object invoke(Object target, String methodName, Object... args) {
        // 空实参时走无参路径，避免把 methodName 误作 returnType 的重载歧义由编译期自然排除（这里只转发 count>=0 的实参形）
        return invoke(target, methodName, Object.class, args);
    }

    /**
     * 调用静态方法（目标类 + 方法名，自动推断参数类型，失败返回 {@code null}）。
     *
     * @param clazz      目标类
     * @param methodName 方法名
     * @param args       参数值
     * @return 方法返回值，未找到方法或调用异常时返回 {@code null}
     */
    public static Object invokeStatic(Class<?> clazz, String methodName, Object... args) {
        return invokeStatic(clazz, methodName, Object.class, inferArgTypes(args), args);
    }

    /**
     * 通过类名字符串调用静态方法。
     *
     * @param className  全限定类名，不存在时返回 null
     * @param methodName 方法名
     * @param returnType 返回类型
     * @param args       参数值
     * @return 方法返回值，类不存在或调用异常时返回 null
     */
    public static Object invokeStatic(String className, String methodName, Class<?> returnType, Object... args) {
        Class<?> clazz = forName(className);
        if (clazz == null) {
            log.warn("[ReflectUtils] 类不存在: {}", className);
            return null;
        }
        return invokeStatic(clazz, methodName, returnType, inferArgTypes(args), args);
    }

    /**
     * 获取能访问指定类成员的 Lookup。
     *
     * <p>{@code LOOKUP} 是 ReflectUtils 所在包（ {@code com.chua.common.support.reflection} ）的
     * 私有查找，当目标类是 {@code public} 时它可以顺利完成查找；但目标类是包级私有或私有类时
     * （最典型的场景是外层是另一个包的嵌套类，如各模块测试中的实体类）， {@code LOOKUP} 无法
     * 访问其成员。</p>
     *
     * <p>Java 9+ 通过 {@link MethodHandles#privateLookupIn(Class, Lookup)} 把 LOOKUP 的访问域
     * 扩大到目标类所在的包；若目标类不可访问，则按原样返回 LOOKUP，由调用方走不依赖类访问权限
     * 的降级路径（如 {@code findFieldGetter} 的 unreflectGetter 或 java.lang.reflect）。</p>
     *
     * @param clazz 目标类，为 null 时返回 LOOKUP
     * @return 可访问 clazz 的包级私有与私有成员的 Lookup
     */
    private static MethodHandles.Lookup accessLookup(Class<?> clazz) {
        if (clazz == null) {
            return LOOKUP;
        }
        try {
            return MethodHandles.privateLookupIn(clazz, LOOKUP);
        } catch (IllegalAccessException e) {
            log.debug("[ReflectUtils] 无法私有访问 {}: {}", clazz.getName(), e);
            return LOOKUP;
        }
    }

    /**
     * 获取实例方法处理（带缓存）。
     *
     * <p>通过 {@link MethodHandles#lookup()} 查找方法句柄，结果按 (类, 方法名, 参数类型) 键缓存于
     * {@link #METHOD_HANDLE_CACHE}，首次查找后零开销。找不到时返回 null。</p>
     *
     * @param clazz        目标类，为 null 时返回 null
     * @param methodName   方法名，为 null 时返回 null
     * @param returnType   返回类型
     * @param paramTypes   参数类型
     * @return MethodHandle，找不到时返回 null
     */
    public static MethodHandle findMethodHandle(Class<?> clazz, String methodName,
                                                 Class<?> returnType, Class<?>... paramTypes) {
        if (clazz == null || methodName == null) {
            return null;
        }
        Object key = buildMethodKey(clazz, methodName, returnType, paramTypes);
        try {
            return METHOD_HANDLE_CACHE.computeIfAbsent(key, k -> {
                MethodType mt = MethodType.methodType(returnType, paramTypes);
                try {
                    // 公共类：LOOKUP 足可以访问
                    return LOOKUP.findVirtual(clazz, methodName, mt);
                } catch (NoSuchMethodException | IllegalAccessException e) {
                    // 实例方法查找失败，尝试公共静态方法
                    try {
                        return LOOKUP.findStatic(clazz, methodName, mt);
                    } catch (NoSuchMethodException | IllegalAccessException ex) {
                        // 包级私有/私有类：LOOKUP 不在其所属包，通过 privateLookupIn 落到目标类所在包
                        //（与 findFieldGetter/findFieldSetter 一致的 privateLookupIn 对称实现）
                        MethodHandles.Lookup lkp = accessLookup(clazz);
                        try {
                            return lkp.findVirtual(clazz, methodName, mt);
                        } catch (NoSuchMethodException | IllegalAccessException ex1) {
                            try {
                                return lkp.findStatic(clazz, methodName, mt);
                            } catch (NoSuchMethodException | IllegalAccessException ex2) {
                                // 返回类型容错：请求的返回类型与方法实际类型不一致（如注解代理 value() 实际返回 String
                                // 而调用方请求 Object.class），查找虚拟方法为精确类型匹配会失败；
                                // 按实际返回类型查找后原样返回，由 invokeWithArguments 自动适配
                                return findWithActualReturnType(clazz, methodName, paramTypes);
                            }
                        }
                    }
                }
            });
        } catch (Exception e) {
            log.debug("[ReflectUtils] 获取 MethodHandle 失败: {}", key, e);
            return null;
        }
    }

    /**
     * 获取静态方法处理（带缓存）。
     *
     * <p>通过 {@link MethodHandles#lookup()} 查找静态方法句柄，结果按 (类, 方法名, 参数类型) 键缓存于
     * {@link #METHOD_HANDLE_CACHE}，首次查找后零开销。找不到时返回 null。</p>
     *
     * @param clazz      目标类，为 null 时返回 null
     * @param methodName 方法名，为 null 时返回 null
     * @param returnType  返回类型
     * @param paramTypes  参数类型
     * @return MethodHandle，找不到时返回 null
     */
    public static MethodHandle findStaticMethodHandle(Class<?> clazz, String methodName,
                                                       Class<?> returnType, Class<?>... paramTypes) {
        if (clazz == null || methodName == null) {
            return null;
        }
        Object key = buildStaticMethodKey(clazz, methodName, returnType, paramTypes);
        try {
            return METHOD_HANDLE_CACHE.computeIfAbsent(key, k -> {
                MethodType mt = MethodType.methodType(returnType, paramTypes);
                try {
                    // 公共类： LOOKUP 足可以访问
                    return LOOKUP.findStatic(clazz, methodName, mt);
                } catch (NoSuchMethodException | IllegalAccessException e) {
                    // 包级私有/私有类：通过 privateLookupIn 落到目标类所在包
                    try {
                        return accessLookup(clazz).findStatic(clazz, methodName, mt);
                    } catch (NoSuchMethodException | IllegalAccessException ex) {
                        return null;
                    }
                }
            });
        } catch (Exception e) {
            log.debug("[ReflectUtils] 获取静态 MethodHandle 失败: {}", key, e);
            return null;
        }
    }

    // ==================== 字段访问 ====================

    /**
     * 读取字段值（沿继承链查找，结果缓存）。
     *
     * @param target    目标对象，为 null 时返回 null
     * @param fieldName 字段名，为 null 时返回 null
     * @return 字段值，找不到或异常返回 null
     */
    public static Object getField(Object target, String fieldName) {
        if (target == null || fieldName == null) {
            return null;
        }
        try {
            MethodHandle handle = findFieldGetter(target.getClass(), fieldName);
            if (handle == null) {
                log.debug("[ReflectUtils] 字段不存在: {}.{}", target.getClass().getSimpleName(), fieldName);
                return null;
            }
            return handle.invoke(target);
        } catch (Throwable e) {
            log.debug("[ReflectUtils] 读取字段异常: {}.{}", target.getClass().getSimpleName(), fieldName, e);
            return null;
        }
    }

    /**
     * 写入字段值（沿继承链查找，结果缓存）。
     *
     * @param target    目标对象，为 null 时返回 false
     * @param fieldName 字段名，为 null 时返回 false
     * @param value     新值
     * @return 写入成功时返回 true，找不到字段或异常时返回 false
     */
    public static boolean setField(Object target, String fieldName, Object value) {
        if (target == null || fieldName == null) {
            return false;
        }
        try {
            MethodHandle handle = findFieldSetter(target.getClass(), fieldName);
            if (handle == null) {
                log.debug("[ReflectUtils] 字段不存在: {}.{}", target.getClass().getSimpleName(), fieldName);
                return false;
            }
            handle.invoke(target, adaptValue(handle.type().parameterType(1), value));
            return true;
        } catch (Throwable e) {
            log.debug("[ReflectUtils] 写入字段异常: {}.{}", target.getClass().getSimpleName(), fieldName, e);
            return false;
        }
    }

    /**
     * 将外部值适配成字段类型。
     *
     * <p>配置表（如 sys_setting）里的值一律是字符串，而 Bean 字段常是布尔、数值或枚举，
     * 方法处理无法把字符串自适应成基本类型，必须先显式转换。</p>
     *
     * @param fieldType 字段类型
     * @param value     原始值
     * @return 适配后的值；类型本就匹配或无法适配时返回原值
     */
    private static Object adaptValue(Class<?> fieldType, Object value) {
        if (value == null || fieldType.isInstance(value)) {
            return value;
        }
        String text = String.valueOf(value).trim();
        if (fieldType == String.class) {
            return text;
        }
        if (fieldType == boolean.class || fieldType == Boolean.class) {
            return Boolean.parseBoolean(text) || "1".equals(text);
        }
        if (fieldType == int.class || fieldType == Integer.class) {
            return Integer.parseInt(text);
        }
        if (fieldType == long.class || fieldType == Long.class) {
            return Long.parseLong(text);
        }
        if (fieldType == double.class || fieldType == Double.class) {
            return Double.parseDouble(text);
        }
        if (fieldType == float.class || fieldType == Float.class) {
            return Float.parseFloat(text);
        }
        if (fieldType == short.class || fieldType == Short.class) {
            return Short.parseShort(text);
        }
        if (fieldType == byte.class || fieldType == Byte.class) {
            return Byte.parseByte(text);
        }
        if (fieldType == char.class || fieldType == Character.class) {
            return text.isEmpty() ? '\0' : text.charAt(0);
        }
        if (fieldType.isEnum()) {
            return adaptEnum(fieldType, text);
        }
        return value;
    }

    /**
     * 按名称（忽略大小写）匹配枚举常量。
     *
     * @param fieldType 枚举类型
     * @param text      枚举名
     * @return 匹配的枚举常量，找不到返回原字符串
     */
    private static Object adaptEnum(Class<?> fieldType, String text) {
        for (Object constant : fieldType.getEnumConstants()) {
            if (((Enum<?>) constant).name().equalsIgnoreCase(text)) {
                return constant;
            }
        }
        return text;
    }

    /**
     * 查找字段（沿继承链），返回 方法处理 getter。
     *
     * <p>结果按 (类本体, 字段名) 键缓存于 {@link #FIELD_GETTER_CACHE}。</p>
     *
     * @param clazz     目标类
     * @param fieldName 字段名称
     * @return 字段 getter 的 MethodHandle，找不到或异常时返回 null
     */
    private static MethodHandle findFieldGetter(Class<?> clazz, String fieldName) {
        Object key = new HandleKey(clazz, "GET|" + fieldName);
        try {
            return FIELD_GETTER_CACHE.computeIfAbsent(key, k -> {
                Class<?> c = clazz;
                while (c != null) {
                    try {
                        java.lang.reflect.Field f =
                                c.getDeclaredField(fieldName); // ReflectUtils 为反射基础设施本体（unreflectGetter）
                        // Java 9+ 使用 privateLookupIn：解决内部类/嵌套类私有字段的方法处理权限问题
                        MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(c, LOOKUP);
                        return lookup.unreflectGetter(f);
                    } catch (NoSuchFieldException | IllegalAccessException e) {
                        c = c.getSuperclass();
                    }
                }
                return null;
            });
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 查找字段（沿继承链），返回 方法处理 setter。
     *
     * <p>结果按 (类本体, 字段名) 键缓存于 {@link #FIELD_SETTER_CACHE}。</p>
     *
     * @param clazz     目标类
     * @param fieldName 字段名称
     * @return 字段 setter 的 MethodHandle，找不到或异常时返回 null
     */
    private static MethodHandle findFieldSetter(Class<?> clazz, String fieldName) {
        Object key = new HandleKey(clazz, "SET|" + fieldName);
        try {
            return FIELD_SETTER_CACHE.computeIfAbsent(key, k -> {
                Class<?> c = clazz;
                while (c != null) {
                    try {
                        java.lang.reflect.Field f =
                                c.getDeclaredField(fieldName); // ReflectUtils 为反射基础设施本体（unreflectSetter）
                        // Java 9+ 使用 privateLookupIn：解决内部类/嵌套类私有字段的方法处理权限问题
                        MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(c, LOOKUP);
                        return lookup.unreflectSetter(f);
                    } catch (NoSuchFieldException | IllegalAccessException e) {
                        c = c.getSuperclass();
                    }
                }
                return null;
            });
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 查找字段（沿继承链），返回 java.lang.reflect.Field（用于兼容场景）。
     *
     * @param clazz 目标类
     * @param name  字段名
     * @return Field 对象，找不到返回 null
     */
    public static java.lang.reflect.Field findField(Class<?> clazz, String name) {
        Class<?> c = clazz;
        while (c != null) {
            try {
                return c.getDeclaredField(name); // ReflectUtils 为反射基础设施本体（findField 对外封装）
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    /**
     * 列出可持久化字段（沿继承链，父类字段在前）。
     *
     * <p>供需要“按声明顺序枚举实体列”的场景使用，如 ORM 插入语句的列清单构建。
     * 过滤规则：跳过 {@code static}、{@code transient}、合成字段（如 Groovy
     * {@code $staticClassInfo}、lambda 捕获类字段）与匿名内部类捕获字段，
     * 避免把运行时结构当成业务列写入。</p>
     *
     * <p>父类字段排在子类之前：多数 ORM 的列顺序约定为继承层次自顶向下，
     * 保持该顺序可让生成的 INSERT 稳定可预期。</p>
     *
     * @param clazz 目标类，null 返回空列表
     * @return 可持久化字段列表（不可变，非 null）
     */
    public static java.util.List<java.lang.reflect.Field> getPersistentFields(Class<?> clazz) {
        if (clazz == null) {
            return java.util.List.of();
        }
        java.util.List<java.lang.reflect.Field> cached = PERSISTENT_FIELDS_CACHE.get(clazz);
        if (null != cached) {
            return cached;
        }
        java.util.Deque<Class<?>> hierarchy = Wraps.deque();
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            hierarchy.addFirst(c);
        }
        java.util.List<java.lang.reflect.Field> fields = Wraps.list();
        for (Class<?> c : hierarchy) {
            // ReflectUtils 为反射基础设施本体（getPersistentFields 对外封装）
            for (java.lang.reflect.Field f : declaredFields(c)) {
                int mods = f.getModifiers();
                if (Modifier.isStatic(mods) || Modifier.isTransient(mods) || f.isSynthetic()) {
                    continue;
                }
                // 匿名/局部内部类为访问外部变量而生成的 final 合成字段不属于业务列
                if (c.isAnonymousClass() || c.isLocalClass()) {
                    continue;
                }
                fields.add(f);
            }
        }
        java.util.List<java.lang.reflect.Field> result = java.util.List.copyOf(fields);
        if (PERSISTENT_FIELDS_CACHE.size() < PERSISTENT_FIELDS_CACHE_MAX) {
            PERSISTENT_FIELDS_CACHE.put(clazz, result);
        }
        return result;
    }

    /**
     * 查找包含子串的字段名（用于 Kafka broker 等模糊匹配场景）。
     *
     * @param target        目标对象，为 null 时返回 null
     * @param nameSubstring 字段名字符串片段（忽略大小写匹配），为 null 时返回 null
     * @return 第一个匹配的字段值，找不到或异常时返回 null
     */
    public static Object findFieldBySubstring(Object target, String nameSubstring) {
        if (target == null || nameSubstring == null) {
            return null;
        }
        try {
            for (java.lang.reflect.Field f : declaredFields(target.getClass())) {
                if (f.getName().toLowerCase().contains(nameSubstring.toLowerCase())) {
                    MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(f.getDeclaringClass(), LOOKUP);
                    MethodHandle handle = lookup.unreflectGetter(f);
            return handle.invoke(target);
                }
            }
        } catch (Throwable e) {
            log.debug("[ReflectUtils] 按子串查找字段异常: {}", nameSubstring, e);
        }
        return null;
    }

    // ==================== 注解查找 ====================

    /**
     * 查找类上的注解（含父类与接口继承）。
     *
     * @param clazz           目标类，为 null 时返回 null
     * @param annotationType  注解类型
     * @param <A>             注解泛型
     * @return 命中的注解实例，未标注或入参非法时返回 null
     */
    public static <A extends java.lang.annotation.Annotation> A findClassAnnotation(
            Class<?> clazz, Class<A> annotationType) {
        if (clazz == null || annotationType == null) {
            return null;
        }
        for (Class<?> current = clazz; null != current; current = current.getSuperclass()) {
            A annotation = current.getAnnotation(annotationType);
            if (null != annotation) {
                return annotation;
            }
            for (Class<?> iface : current.getInterfaces()) {
                A fromInterface = iface.getAnnotation(annotationType);
                if (null != fromInterface) {
                    return fromInterface;
                }
            }
        }
        return null;
    }

    /**
     * 查找方法上的注解（先精确签名，再按方法名匹配任一重载）。
     *
     * @param clazz           目标类，为 null 时返回 null
     * @param methodName      方法名，为 null 时返回 null
     * @param annotationType  注解类型
     * @param <A>             注解泛型
     * @return 命中的注解实例，未标注或入参非法时返回 null
     */
    public static <A extends java.lang.annotation.Annotation> A findMethodAnnotation(
            Class<?> clazz, String methodName, Class<A> annotationType) {
        if (clazz == null || methodName == null || annotationType == null) {
            return null;
        }
        for (java.lang.reflect.Method method : publicMethods(clazz)) {
            if (method.getName().equals(methodName)) {
                A annotation = method.getAnnotation(annotationType);
                if (null != annotation) {
                    return annotation;
                }
            }
        }
        for (Class<?> current = clazz; null != current; current = current.getSuperclass()) {
            for (java.lang.reflect.Method method : declaredMethods(current)) {
                if (method.getName().equals(methodName)) {
                    A annotation = method.getAnnotation(annotationType);
                    if (null != annotation) {
                        return annotation;
                    }
                }
            }
        }
        return null;
    }

    // ==================== 方法与构造器查找 ====================

    /**
     * 查找公共方法（含父类与接口继承），语义等价于 {@code Class.getMethod}。
     *
     * <p>供需要拿到 {@link java.lang.reflect.Method} 元数据（如读取返回类型、修饰符、注解）
     * 或需要自行判定"方法不存在"再抛错的场景使用；仅调用方法请优先使用
     * {@link #invoke(Object, String, Class, Class[], Object...)}。</p>
     *
     * @param clazz      目标类，为 null 时返回 null
     * @param methodName 方法名，为 null 时返回 null
     * @param paramTypes 参数类型，按精确签名匹配，可为空数组表示无参方法
     * @return 匹配的 Method，未找到或入参非法时返回 null（不抛 {@code NoSuchMethodException}）
     */
    public static java.lang.reflect.Method findMethod(Class<?> clazz, String methodName,
                                                      Class<?>... paramTypes) {
        if (clazz == null || methodName == null) {
            return null;
        }
        try {
            return clazz.getMethod(methodName, paramTypes); // ReflectUtils 为反射基础设施本体（findMethod 对外封装）
        } catch (NoSuchMethodException e) {
            log.debug("[ReflectUtils] 未找到公共方法: {}.{}({} 个参数)", clazz.getSimpleName(), methodName,
                    paramTypes.length);
            return null;
        }
    }

    /**
     * 查找本类声明的方法（含私有，不含继承），语义等价于 {@code Class.getDeclaredMethod}。
     *
     * <p>与 {@link #findMethod(Class, String, Class[])} 的区别：本方法只看入参 {@code clazz}
     * 自身声明的方法，可用于定位私有/包级方法；需要沿继承链查找时由调用方自行向上遍历。</p>
     *
     * @param clazz      目标类，为 null 时返回 null
     * @param methodName 方法名，为 null 时返回 null
     * @param paramTypes 参数类型，按精确签名匹配，可为空数组表示无参方法
     * @return 匹配的 Method，未找到或入参非法时返回 null（不抛 {@code NoSuchMethodException}）
     */
    public static java.lang.reflect.Method findDeclaredMethod(Class<?> clazz, String methodName,
                                                              Class<?>... paramTypes) {
        if (clazz == null || methodName == null) {
            return null;
        }
        try {
            // ReflectUtils 为反射基础设施本体（findDeclaredMethod 对外封装）
            return clazz.getDeclaredMethod(methodName, paramTypes);
        } catch (NoSuchMethodException e) {
            log.debug("[ReflectUtils] 未找到声明方法: {}.{}({} 个参数)", clazz.getSimpleName(), methodName,
                    paramTypes.length);
            return null;
        }
    }

    /**
     * 取类的全部 public 方法（含继承自父类/接口的默认实现）。
     *
     * <p>语义等价于 {@code Class.getMethods()}，供脚本引擎这类需要自行挑选入口方法
     * 的场景使用；纯调用请优先使用 {@link #invoke(Object, String, Class, Object...)}。</p>
     *
     * @param clazz 目标类，允许为 null
     * @return 方法列表；clazz 为 null 时返回空列表
     */
    public static List<java.lang.reflect.Method> getPublicMethods(Class<?> clazz) {
        List<java.lang.reflect.Method> methods = Wraps.list();
        if (clazz == null) {
            return methods;
        }
        for (java.lang.reflect.Method method : publicMethods(clazz)) {
            methods.add(method);
        }
        return methods;
    }

    /**
     * 查找本类声明的全部构造器（含私有），语义等价于 {@code Class.getDeclaredConstructors}。
     *
     * <p>供构造器挑选场景（如按参数个数最多、按参数类型可赋值性匹配）使用；
     * 已知参数类型时请优先使用 {@link #instantiate(Class, Object...)}。</p>
     *
     * @param clazz 目标类，为 null 时返回空数组
     * @return 声明构造器数组，无声明构造器或入参非法时返回空数组（不为 null）
     */
    public static java.lang.reflect.Constructor<?>[] findDeclaredConstructors(Class<?> clazz) {
        if (clazz == null) {
            return new java.lang.reflect.Constructor<?>[0];
        }
        // 元数据按类缓存，返回防御性拷贝：调用方拿到的仍是独立可变数组，
        // 但不再重复触发 JVM 侧的构造器元数据读取
        return declaredConstructors(clazz).clone();
    }

    // ==================== 保留受检异常的元数据查找 ====================

    /**
     * 查找公共方法（保留受检异常语义）。
     *
     * <p>语义与 {@code Class.getMethod(name, paramTypes)} 完全一致：方法不存在时抛
     * {@link NoSuchMethodException}，供需要保留原有 {@code throws}/{@code catch} 分支的调用方使用。
     * 与 {@link #findMethod(Class, String, Class[])} 的区别仅在于异常处理：后者吞异常返回 null。</p>
     *
     * @param clazz      目标类
     * @param name       方法名
     * @param paramTypes 参数类型
     * @return 匹配的公共方法
     * @throws NoSuchMethodException 方法不存在
     */
    public static java.lang.reflect.Method getMethod(Class<?> clazz, String name, Class<?>... paramTypes)
            throws NoSuchMethodException {
        return clazz.getMethod(name, paramTypes); // ReflectUtils 为反射基础设施本体（getMethod 对外封装）
    }

    /**
     * 查找本类声明的方法（保留受检异常语义）。
     *
     * <p>语义与 {@code Class.getDeclaredMethod(name, paramTypes)} 完全一致：方法不存在时抛
     * {@link NoSuchMethodException}，供需要保留原有 {@code throws}/{@code catch} 分支的调用方使用。
     * 与 {@link #findDeclaredMethod(Class, String, Class[])} 的区别仅在于异常处理。</p>
     *
     * @param clazz      目标类
     * @param name       方法名
     * @param paramTypes 参数类型
     * @return 匹配的声明方法
     * @throws NoSuchMethodException 方法不存在
     */
    public static java.lang.reflect.Method getDeclaredMethod(Class<?> clazz, String name, Class<?>... paramTypes)
            throws NoSuchMethodException {
        return clazz.getDeclaredMethod(name, paramTypes); // ReflectUtils 为反射基础设施本体（getDeclaredMethod 对外封装）
    }

    /**
     * 查找本类声明的字段（保留受检异常语义）。
     *
     * <p>语义与 {@code Class.getDeclaredField(name)} 完全一致：字段不存在时抛
     * {@link NoSuchFieldException}。与 {@link #findField(Class, String)} 的区别：后者沿继承链查找并吞异常返回 null。</p>
     *
     * @param clazz 目标类
     * @param name  字段名
     * @return 匹配的声明字段
     * @throws NoSuchFieldException 字段不存在
     */
    public static java.lang.reflect.Field getDeclaredField(Class<?> clazz, String name)
            throws NoSuchFieldException {
        return clazz.getDeclaredField(name); // ReflectUtils 为反射基础设施本体（getDeclaredField 对外封装）
    }

    /**
     * 查找公共构造器（保留受检异常语义）。
     *
     * <p>语义与 {@code Class.getConstructor(argTypes)} 完全一致：构造器不存在时抛
     * {@link NoSuchMethodException}。已知参数类型时用本入口保留原 {@code throws}/{@code catch}；
     * 无需区分失败原因时优先 {@link #instantiate(Class, Object...)}。名称带 Checked 以免与既有
     * {@link #getConstructor(Class, Class[])}（返回 null、按可赋值匹配）冲突。</p>
     *
     * @param <T>      目标类型
     * @param clazz    目标类
     * @param argTypes 参数类型
     * @return 匹配的公共构造器
     * @throws NoSuchMethodException 构造器不存在
     */
    public static <T> java.lang.reflect.Constructor<T> getConstructorChecked(Class<T> clazz, Class<?>... argTypes)
            throws NoSuchMethodException {
        return clazz.getConstructor(argTypes); // ReflectUtils 为反射基础设施本体（getConstructor 对外封装）
    }

    /**
     * 查找声明构造器（含私有，保留受检异常语义）。
     *
     * <p>语义与 {@code Class.getDeclaredConstructor(argTypes)} 完全一致：构造器不存在时抛
     * {@link NoSuchMethodException}。与 {@link #getConstructorChecked(Class, Class[])} 的区别仅在于
     * 是否包含非公共构造器。</p>
     *
     * @param <T>      目标类型
     * @param clazz    目标类
     * @param argTypes 参数类型
     * @return 匹配的声明构造器
     * @throws NoSuchMethodException 构造器不存在
     */
    public static <T> java.lang.reflect.Constructor<T> getDeclaredConstructorChecked(Class<T> clazz, Class<?>... argTypes)
            throws NoSuchMethodException {
        return clazz.getDeclaredConstructor(argTypes); // ReflectUtils 为反射基础设施本体（getDeclaredConstructor 对外封装）
    }

    // ==================== 实例化 ====================

    /**
     * 无参实例化（方法处理 路径）。
     *
     * <p>通过 {@link MethodHandles#lookup()} 查找无参构造器并调用，结果缓存于
     * {@link #METHOD_HANDLE_CACHE}。实例化失败时记录日志并返回 null。</p>
     *
     * @param clazz 目标类，为 null 时返回 null
     * @param <T>   返回类型
     * @return 实例，失败时返回 null
     */
    @SuppressWarnings("unchecked")
    public static <T> T instantiate(Class<T> clazz) {
        if (clazz == null) {
            return null;
        }
        try {
            MethodHandle handle = findConstructorHandle(clazz);
            if (handle == null) {
                return null;
            }
            /* invoke 会自动做 asType 适配；invokeExact 在泛型擦除后调用点签名
              * 为 ()对象，与构造器句柄类型 ()X 不匹配，必然抛 wrong方法类型异常 */
            return clazz.cast(handle.invoke());
        } catch (Throwable e) {
            log.debug("[ReflectUtils] 实例化失败: {}", clazz.getName(), e);
            return null;
        }
    }

    /**
     * 带参实例化（方法处理 路径）。
     *
     * <p>通过 {@link MethodHandles#lookup()} 查找匹配参数类型的构造器并调用，结果缓存于
     * {@link #METHOD_HANDLE_CACHE}。实例化失败时记录日志并返回 null。</p>
     *
     * @param clazz  目标类，为 null 时返回 null
     * @param args   构造参数
     * @param <T>    返回类型
     * @return 实例，失败时返回 null
     */
    @SuppressWarnings("unchecked")
    public static <T> T instantiate(Class<T> clazz, Object... args) {
        if (clazz == null) {
            return null;
        }
        try {
            Class<?>[] argTypes = inferArgTypes(args);
            MethodHandle handle = findConstructorHandle(clazz, argTypes);
            if (handle == null) {
                return null;
            }
            return (T) handle.invokeWithArguments(args);
        } catch (Throwable e) {
            log.debug("[ReflectUtils] 带参实例化失败: {}", clazz.getName(), e);
            return null;
        }
    }

    /**
     * 通过类名无参实例化。
     *
     * @param className 全限定类名，类不存在时返回 null
     * @param <T>       返回类型
     * @return 实例，失败时返回 null
     */
    @SuppressWarnings("unchecked")
    public static <T> T instantiate(String className) {
        Class<?> clazz = forName(className);
        if (clazz == null) {
            return null;
        }
        return (T) instantiate(clazz);
    }

    /**
     * 获取构造器 方法处理（带缓存）。
     *
     * <p>结果按 (类名, 参数类型) 键缓存于 {@link #METHOD_HANDLE_CACHE}。</p>
     *
     * @param clazz      目标类
     * @param paramTypes 参数类型
     * @return 构造器 MethodHandle，找不到或异常时返回 null
     */
    private static MethodHandle findConstructorHandle(Class<?> clazz, Class<?>... paramTypes) {
        Object key = new HandleKey(clazz, "CTOR:@" + formatTypes(paramTypes));
        try {
            return METHOD_HANDLE_CACHE.computeIfAbsent(key, k -> {
                try {
                    MethodType mt = MethodType.methodType(void.class, paramTypes);
                    return LOOKUP.findConstructor(clazz, mt);
                } catch (NoSuchMethodException | IllegalAccessException e) {
                    return null;
                }
            });
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== 动态代理 ====================

    /**
     * 创建 JDK 动态代理（通过 方法处理 桥接）。
     *
     * @param loader     类加载器
     * @param interfaces 接口数组
     * @param handler    调用处理器
     * @param <T>        代理类型
     * @return 代理实例
     */
    @SuppressWarnings("unchecked")
    public static <T> T newProxy(ClassLoader loader, Class<?>[] interfaces,
                                  java.lang.reflect.InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(loader, interfaces, handler);
    }

    // ==================== LambdaMetafactory ====================

    /**
     * 将 方法处理 适配为函数式接口的 lambda 实例（使用 lambdametafactory）。
     *
     * <p>典型用法：将私有方法或静态方法转换为 {@link Function}/{@link Runnable} 等。</p>
     *
     * <pre>{@code
     *   // 将 ObjIntConsumer&lt;Integer&gt; 适配为 MethodHandle
     *   MethodHandle mh = LOOKUP.findVirtual(SomeClass.class, "process",
     *           MethodType.methodType(void.class, int.class));
     *   ObjIntConsumer&lt;Integer&gt; fn = ReflectUtils.asFunctionalInterface(
     *           mh, ObjIntConsumer.class, Integer.class, int.class);
     * }</pre>
     *
     * @param implMethod          实现方法的 方法处理（已 bind 转为 Target）
     * @param functionalInterface 目标函数式接口 类
     * @param paramTypes         函数式接口方法参数类型（按顺序）
     * @param <T>               函数式接口类型
     * @return lambda 实例，创建失败时返回 null
     */
    @SuppressWarnings("unchecked")
    public static <T> T asFunctionalInterface(MethodHandle implMethod,
                                               Class<T> functionalInterface,
                                               Class<?>... paramTypes) {
        try {
            MethodType mt = MethodType.methodType(void.class, paramTypes);
            // 实现方法返回非 Void 时，需调整返回类型为 Object 以便自动装箱/拆箱
            MethodType implType = implMethod.type();
            if (implType.returnType() != void.class) {
                // 调整为返回 Object 以便 Box/unbox
                implMethod = implMethod.asType(MethodType.methodType(Object.class, paramTypes));
            }
            return functionalInterface.cast(LambdaMetafactory.metafactory(
                    LOOKUP,
                    functionalInterface.getMethod("apply", paramTypes).getName(),
                    MethodType.methodType(functionalInterface),
                    MethodType.methodType(Object.class, paramTypes),
                    implMethod,
                    implMethod.type().changeReturnType(Object.class)
            ).getTarget().invoke());
        } catch (Throwable e) {
            log.debug("[ReflectUtils] LambdaMetafactory 创建失败", e);
            return null;
        }
    }

    /**
     * 将无参 方法处理 适配为 {@link java.util.concurrent.Callable}。
     *
     * @param mh         实现方法的 方法处理
     * @param returnType  返回类型（未使用，保留以表达目标泛型）
     * @param <T>        返回类型泛型
     * @return Callable 实例，适配失败时返回 null
     */
    @SuppressWarnings("unchecked")
    public static <T> java.util.concurrent.Callable<T> asCallable(MethodHandle mh, Class<T> returnType) {
        try {
            return (java.util.concurrent.Callable<T>) LambdaMetafactory.metafactory(
                    LOOKUP,
                    "call",
                    MethodType.methodType(java.util.concurrent.Callable.class),
                    MethodType.methodType(Object.class),
                    mh,
                    mh.type().changeReturnType(Object.class)
            ).getTarget().invokeExact();
        } catch (Throwable e) {
            log.debug("[ReflectUtils] Callable 适配失败", e);
            return null;
        }
    }

    // ==================== 内部工具 ====================

    /**
     * 返回类型容错查找：请求的返回类型与方法实际类型不一致时，
     * 遍历 公共 方法按名称与参数类型定位，返回实际类型的 方法处理。
     *
     * @param clazz      目标类
     * @param methodName 方法名
     * @param paramTypes 参数类型
     * @return 实际类型的 方法处理；未找到返回 null
     */
    private static MethodHandle findWithActualReturnType(Class<?> clazz, String methodName,
                                                         Class<?>[] paramTypes) {
        for (java.lang.reflect.Method method : publicMethods(clazz)) {
            if (!method.getName().equals(methodName)
                    || method.getParameterCount() != paramTypes.length) {
                continue;
            }
            Class<?>[] actual = method.getParameterTypes();
            boolean matched = true;
            for (int i = 0; i < paramTypes.length; i++) {
                if (!paramTypes[i].isAssignableFrom(actual[i])) {
                    matched = false;
                    break;
                }
            }
            if (matched) {
                try {
                    // 包级私有/私有类必须落到方音类所在包，否则 unreflect 拒绝访问
                    return accessLookup(method.getDeclaringClass()).unreflect(method);
                } catch (IllegalAccessException e) {
                    return null;
                }
            }
        }
        return null;
    }

    /**
     * 构建方法处理缓存键（实例方法，带返回类型）。
     *
     * @param clazz      目标类
     * @param methodName 方法名
     * @param returnType 返回类型
     * @param paramTypes 参数类型
     * @return 缓存键字符串
     */
    /**
     * 清掉某个类相关的反射缓存。
     *
     * <p>动态编译的脚本类会被 {@link #PUBLIC_METHODS_CACHE}、{@link #METHOD_HANDLE_CACHE}
     * 等静态强引用缓存持有；脚本卸载时必须调用本方法，否则旧 {@link Class} 及其
     * ClassLoader 一直可达，Metaspace 无法回收。</p>
     *
     * @param type 目标类，允许为 null
     */
    public static void evict(Class<?> type) {
        if (type == null) {
            return;
        }
        DECLARED_CONSTRUCTOR_CACHE.remove(type);
        DECLARED_FIELDS_CACHE.remove(type);
        DECLARED_METHODS_CACHE.remove(type);
        PUBLIC_METHODS_CACHE.remove(type);
        PERSISTENT_FIELDS_CACHE.remove(type);
        CLASS_NAME_CACHE.entrySet().removeIf(entry -> entry.getValue() == type);
        METHOD_HANDLE_CACHE.removeOwner(type);
        FIELD_GETTER_CACHE.removeOwner(type);
        FIELD_SETTER_CACHE.removeOwner(type);
    }

    private static Object buildMethodKey(Class<?> clazz, String methodName,
                                         Class<?> returnType, Class<?>... paramTypes) {
        return new HandleKey(clazz, "MH:" + methodName + "@"
                + formatTypes(paramTypes) + "->" + returnType.getName());
    }

    /**
     * 构建静态方法处理缓存键（带返回类型）。
     *
     * @param clazz      目标类
     * @param methodName 方法名
     * @param returnType 返回类型
     * @param paramTypes 参数类型
     * @return 缓存键字符串
     */
    private static Object buildStaticMethodKey(Class<?> clazz, String methodName,
                                               Class<?> returnType, Class<?>... paramTypes) {
        return new HandleKey(clazz, "SMH:" + methodName + "@"
                + formatTypes(paramTypes) + "->" + returnType.getName());
    }

    /**
     * 格式化类型数组为字符串。
     *
     * @param types 类型
     * @return 格式化类型的结果
     */
    private static String formatTypes(Class<?>... types) {
        if (types == null || types.length == 0) {
            return "()";
        }
        StringBuilder sb = new StringBuilder(64);
        for (int i = 0; i < types.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(types[i].getSimpleName());
        }
        return sb.toString();
    }

    /**
     * 根据参数值推断参数类型数组。
     *
     * @param args 参数
     * @return 推断出的参数类型数组，null/空输入时返回空数组
     */
    private static Class<?>[] inferArgTypes(Object... args) {
        if (args == null || args.length == 0) {
            return new Class<?>[0];
        }
        Class<?>[] types = new Class<?>[args.length];
        for (int i = 0; i < args.length; i++) {
            types[i] = args[i] == null ? Object.class : args[i].getClass();
        }
        return types;
    }

    // ==================== 函数表与数组 ====================

    /**
     * 枚举目标类的公开静态方法。
     *
     * <p>用于把某个类整体登记成函数表：调用方拿到方法名与形参类型后自行组织成
     * 按名字索引的结构，再交给 {@link #invokeStaticStrict} 调用，因此本方法只做
     * 元数据枚举，不预建任何句柄。合成方法（桥接方法）会被跳过，避免编译器生成的
     * 桥接重载污染函数表。</p>
     *
     * @param clazz 目标类，为 null 时返回空列表
     * @return 公开静态方法描述列表，按 {@code getMethods()} 的返回顺序
     */
    public static List<MethodDescriptor> publicStaticMethods(Class<?> clazz) {
        List<MethodDescriptor> methods = Wraps.list();
        if (clazz == null) {
            return methods;
        }
        for (java.lang.reflect.Method method : publicMethods(clazz)) {
            int modifiers = method.getModifiers();
            if (!Modifier.isPublic(modifiers) || !Modifier.isStatic(modifiers) || method.isSynthetic()) {
                continue;
            }
            methods.add(new MethodDescriptor(method.getName(), method.getParameterTypes()));
        }
        return methods;
    }

    /**
     * 严格调用静态方法：找不到方法直接抛异常，方法自身抛出的异常原样透出。
     *
     * <p>与 {@link #invokeStatic} 的区别在于不吞异常。返回值语义上抛的是被调方法
     * 真正的异常，而不是包装过的 {@code InvocationTargetException}，因此调用方
     * 直接读 {@code getMessage()} 就能拿到业务原因。</p>
     *
     * @param clazz  目标类
     * @param method 方法描述
     * @param args   实参数组，为 null 时按空参调用
     * @return 方法返回值
     * @throws NoSuchMethodException 目标类上没有同名同形参的静态方法
     * @throws Throwable            被调方法自身抛出的异常，或方法不可访问
     */
    public static Object invokeStaticStrict(Class<?> clazz, MethodDescriptor method, Object[] args)
            throws Throwable {
        if (clazz == null || method == null) {
            throw new IllegalArgumentException("静态方法调用缺少目标类或方法描述");
        }
        java.lang.reflect.Method target = findStaticMethod(clazz, method);
        if (target == null) {
            throw new NoSuchMethodException(clazz.getName() + "." + method.name()
                    + formatTypes(method.parameterTypes()));
        }
        if (!target.canAccess(null)) {
            target.setAccessible(true);
        }
        return accessLookup(target.getDeclaringClass()).unreflect(target).invokeWithArguments(args == null ? new Object[0] : args);
    }

    /**
     * 严格调用实例方法：找不到方法直接抛异常，方法自身抛出的异常原样透出。
     *
     * @param target     目标对象，不可为 {@code null}
     * @param methodName 方法名
     * @param args       实参数组，为 null 时按空参调用
     * @return 方法返回值
     * @throws Throwable 被调方法自身抛出的异常，或方法不可访问
     */
    public static Object invokeStrict(Object target, String methodName, Object... args) throws Throwable {
        if (target == null) {
            throw new IllegalArgumentException("实例方法调用缺少目标对象: " + methodName);
        }
        java.lang.reflect.Method method = findMethod(target.getClass(), methodName, args);
        if (method == null) {
            throw new NoSuchMethodException(target.getClass().getName() + "." + methodName);
        }
        if (!method.canAccess(target)) {
            method.setAccessible(true);
        }
        return accessLookup(method.getDeclaringClass()).unreflect(method).invokeWithArguments(args == null ? new Object[0] : args);
    }

    /**
     * 按方法名与实参定位实例方法（先精确形参，再按名取首个同名可调用方法）。
     */
    private static java.lang.reflect.Method findMethod(Class<?> clazz, String methodName, Object[] args) {
        int argCount = args == null ? 0 : args.length;
        for (java.lang.reflect.Method method : clazz.getMethods()) {
            if (!method.getName().equals(methodName) || method.isSynthetic()) {
                continue;
            }
            if (method.getParameterCount() == argCount) {
                return method;
            }
        }
        for (java.lang.reflect.Method method : clazz.getDeclaredMethods()) {
            if (!method.getName().equals(methodName) || method.isSynthetic()) {
                continue;
            }
            if (method.getParameterCount() == argCount) {
                return method;
            }
        }
        return null;
    }

    /**
     * 严格调用接口方法（经接口的 MethodHandle 查找，不触碰实现类的可达性）。
     *
     * <p>当目标方法声明在公开接口上、运行时实现却是包私有类（如 JDK 内置
     * {@code StructuredTaskScope.Configuration} 的实现）时，普通反射
     * {@code setAccessible} 会被模块封装拒绝（{@code InaccessibleObjectException}）；
     * 本方法改用 {@link MethodHandles} 按接口查找句柄并绑定到实现实例，
     * 既保留严格抛错语义，又不要求宿主 {@code --add-opens}。</p>
     *
     * @param iface      声明目标方法的接口类型
     * @param target     实现该接口的对象，不可为 {@code null}
     * @param methodName 方法名
     * @param returnType 返回类型（句柄精确签名用；未知时传 {@code Object.class} 走实际返回类型容错）
     * @param args       实参数组，为 null 时按空参调用
     * @return 方法返回值
     * @throws Throwable 被调方法自身抛出的异常，或方法不可访问
     */
    public static Object invokeInterfaceStrict(Class<?> iface, Object target, String methodName,
                                               Class<?> returnType, Object... args) throws Throwable {
        if (iface == null || target == null || methodName == null) {
            throw new IllegalArgumentException("接口方法调用缺少接口、目标或方法名: " + methodName);
        }
        Object[] effectiveArgs = args == null ? new Object[0] : args;
        // 按接口上实际声明签名定位方法（返回类型/形参以接口声明为准，不依赖调用方推断）；
        // 同名多重载时按实参可赋值性精确匹配（如 fork(Callable) vs fork(Runnable)），
        // 避免按参数个数首命中选错重载导致 ClassCastException
        java.lang.reflect.Method declared = null;
        java.lang.reflect.Method fallback = null;
        for (java.lang.reflect.Method candidate : iface.getMethods()) {
            if (!candidate.getName().equals(methodName)
                    || candidate.getParameterCount() != effectiveArgs.length) {
                continue;
            }
            if (fallback == null) {
                fallback = candidate;
            }
            boolean matches = true;
            for (int i = 0; i < effectiveArgs.length; i++) {
                Class<?> param = candidate.getParameterTypes()[i];
                Object arg = effectiveArgs[i];
                if (arg == null) {
                    continue;
                }
                if (!param.isAssignableFrom(arg.getClass())) {
                    matches = false;
                    break;
                }
            }
            if (matches) {
                declared = candidate;
                break;
            }
        }
        if (declared == null) {
            declared = fallback;
        }
        if (declared == null) {
            throw new NoSuchMethodException(iface.getName() + "." + methodName
                    + formatTypes(inferArgTypes(effectiveArgs)));
        }
        MethodHandle handle = findMethodHandle(iface, methodName, declared.getReturnType(),
                declared.getParameterTypes());
        if (handle == null) {
            // LOOKUP 找不到时用 privateLookupIn 取接口所在模块的句柄（不触碰实现类）
            try {
                handle = MethodHandles.privateLookupIn(iface, MethodHandles.lookup())
                        .findVirtual(iface, methodName,
                                MethodType.methodType(declared.getReturnType(), declared.getParameterTypes()));
            } catch (Throwable ignored) {
                handle = null;
            }
        }
        if (handle == null && declared.trySetAccessible()) {
            handle = accessLookup(iface).unreflect(declared);
        }
        if (handle == null) {
            throw new NoSuchMethodException("接口方法句柄不可达: " + iface.getName() + "." + methodName);
        }
        return handle.bindTo(target).invokeWithArguments(effectiveArgs);
    }

    /**
     * 取数组长度，非数组按 0 处理。
     *
     * <p>数组在泛型里被擦成 {@code Object}，遍历长度必须走反射；对外统一走本方法，
     * 业务代码不直接调用 {@code java.lang.reflect.Array}。</p>
     *
     * @param array 数组实例
     * @return 数组长度，非数组或入参为 null 时返回 0
     */
    public static int arrayLength(Object array) {
        if (array == null || !array.getClass().isArray()) {
            return 0;
        }
        return java.lang.reflect.Array.getLength(array);
    }

    /**
     * 取数组元素，下标越界返回 null。
     *
     * <p>越界返回 null 而不是抛下标异常，是为了与 {@code elementAt} 这类
     * 「取不到就是取不到」的语义保持一致，采集流程里一次越界不该中断整条链路。</p>
     *
     * @param array 数组实例
     * @param index 下标
     * @return 元素值，非数组、入参为 null 或下标越界时返回 null
     */
    public static Object arrayGet(Object array, int index) {
        if (array == null || !array.getClass().isArray()) {
            return null;
        }
        if (index < 0 || index >= java.lang.reflect.Array.getLength(array)) {
            return null;
        }
        return java.lang.reflect.Array.get(array, index);
    }

    /**
     * 按方法名与形参类型定位静态方法。
     *
     * @param clazz       目标类
     * @param descriptor  方法描述
     * @return 定位到的方法，声明类上也没有时返回 null
     */
    private static java.lang.reflect.Method findStaticMethod(Class<?> clazz, MethodDescriptor descriptor) {
        try {
            return clazz.getMethod(descriptor.name(), descriptor.parameterTypes());
        } catch (NoSuchMethodException e) {
            try {
                return clazz.getDeclaredMethod(descriptor.name(), descriptor.parameterTypes());
            } catch (NoSuchMethodException ex) {
                return null;
            }
        }
    }

    /**
     * 静态方法描述：方法名 + 形参类型。
     *
     * <p>刻意不携带返回类型：函数表的调用方只按名字匹配，拿到描述后交给
     * {@link #invokeStaticStrict} 解析，返回类型由目标方法自身决定。形参类型数组
     * 进出都做防御性拷贝，描述因此是不可变值对象。</p>
     *
     * @param name           方法名
     * @param parameterTypes 形参类型
     */
    public record MethodDescriptor(String name, Class<?>[] parameterTypes) {

        /**
         * 规范化入参。
         *
         * @param name           方法名
         * @param parameterTypes 形参类型，为 null 时按空参处理
         */
        public MethodDescriptor {
            parameterTypes = parameterTypes == null ? new Class<?>[0] : parameterTypes.clone();
        }

        /**
         * 取形参类型副本，避免外部改动描述内部状态。
         *
         * @return 形参类型数组副本
         */
        @Override
        public Class<?>[] parameterTypes() {
            return parameterTypes.clone();
        }

        /**
         * 可读的描述文本，供日志使用。
         *
         * <p>形参列表带括号，避免 {@code joinString} 与 {@code join(String)} 这类
         * 描述在日志里长得一样。</p>
         *
         * @return 方法名与形参列表，形参为空时形如 {@code answer()}
         */
        @Override
        public String toString() {
            return name + "(" + formatTypes(parameterTypes) + ")";
        }
    }

    // ==================== 缓存清理 ====================

    /**
     * 清空所有缓存（调试/测试用）。
     */
    public static void clearCache() {
        METHOD_HANDLE_CACHE.clear();
        FIELD_GETTER_CACHE.clear();
        FIELD_SETTER_CACHE.clear();
        CLASS_NAME_CACHE.clear();
        log.info("[ReflectUtils] 所有缓存已清空");
    }

    /**
     * 返回当前缓存条目数（方法处理缓存 + 字段 getter 缓存 + 字段 setter 缓存的总和）。
     *
     * @return 当前缓存条目总数
     */
    public static int cacheSize() {
        return METHOD_HANDLE_CACHE.size() + FIELD_GETTER_CACHE.size() + FIELD_SETTER_CACHE.size();
    }
}