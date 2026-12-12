package com.chua.asm.support.script;

import com.chua.common.support.lang.compile.Compiler;
import com.chua.common.support.lang.compile.JdkCompiler;
import com.chua.common.support.lang.script.marker.AbstractScriptMarker;
import com.chua.common.support.lang.script.marker.BeanDefinition;
import com.chua.common.support.lang.script.marker.ScriptMarker;
import com.chua.common.support.lang.script.marker.listener.Listener;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.ClassUtils;
import com.chua.common.support.utils.StringUtils;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;

/**
 * 动态脚本标记器：把一段完整 Java 类源码（字段 / 方法 / 方法体）编译成对象。
 *
 * <p>SPI 类型：{@code dynamic} / {@code asm}。与 {@code JavaScriptMarker} 的区别是
 * 编译器经 {@link Compiler} SPI 解析（优先 {@code asm}，缺省回落 {@link JdkCompiler}），
 * 因此同一个类源码既能走 ASM 字节码后处理，也能在只有 JDK 的环境里编译。</p>
 *
 * <p>示例（字段 + 方法 + 方法体都由字符串描述）：</p>
 * <pre>{@code
 * public class DynamicBean {
 *     private String name;
 *
 *     public void setName(String name) { this.name = name; }
 *
 *     public String hello(String who) { return "hi " + who + " from " + name; }
 * }
 * }</pre>
 *
 * <p>每次调用都直接走 {@link Compiler#doCompile} 重新编译（绕过
 * {@code Compiler#compiler} 的类名缓存），因此同一类名改了方法体也会得到新类；
 * {@link #close()} 会清掉反射缓存并解除类加载器引用。</p>
 *
 * <p><b>纯字符串用法</b>（不需要任何脚本文件）：</p>
 * <pre>{@code
 * DynamicScriptMarker marker = new DynamicScriptMarker();
 * Object bean = marker.createObject(
 *     "public class DynamicBean {"
 *   + "  private String name;"
 *   + "  public void setName(String n) { this.name = n; }"
 *   + "  public String hello(String who) { return \"hi \" + who + \" from \" + name; }"
 *   + "}");
 * }</pre>
 *
 * <p><b>链式构建</b>（门户 {@link BeanDefinition}；经 SPI 取标记器后 {@code create(...)} 起链）：</p>
 * <pre>{@code
 * BeanDefinition account = marker.create("demo.Account")
 *         .field("name").string().withGetter().withSetter().done()
 *         .method("hello").withReturn(String.class).withParam(String.class, "who")
 *             .withBody("return \"hi \" + who + \" from \" + name;")
 *             .done()
 *         .done();
 * Object bean = account.build();
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.53
 */
@Spi({"dynamic", "asm"})
public class DynamicScriptMarker extends AbstractScriptMarker {

    /**
     * 当前编译类
     */
    private Class<?> compiledClass;

    /**
     * 当前编译类使用的类加载器
     */
    private ClassLoader lastClassLoader;

    /**
     * 开启链式类构建（门户 {@link BeanDefinition}）。
     *
     * <p>调用方经 {@code ServiceProvider} 取本标记器后 {@code create(className)} 起链；
     * 字段 / 构造器 / 方法 / 访问器 / 实现与继承 / 跨类加载器 / 映射与兜底都在链上：</p>
     *
     * <pre>{@code
     * BeanDefinition bean = marker.create("demo.Account")
     *         .field("name").string().withGetter().withSetter().done()
     *         .method("hello").withReturn(String.class).withParam(String.class, "who")
     *             .withBody("return \"hi \" + who + \" from \" + name;")
     *             .done()
     *         .done();
     * Object instance = bean.build();
     * Supplier<String> proxied = bean.buildAs(java.util.function.Supplier.class);
     * }</pre>
     *
     * @param className 全限定类名，允许省略包名
     * @return 链式构建器（门户类型）
     */
    @Override
    public BeanDefinition create(String className) {
        return new ScriptBeanBuilder(this, className);
    }

    /**
     * 直接按字符串源码创建对象（不经监听器 / 不落盘）。
     *
     * <p>动态标记器的典型用法：源码由调用方拼装好（字段 / 方法 / 方法体），
     * 直接编译并实例化，不需要任何脚本文件。</p>
     *
     * @param source 完整 Java 类源码
     * @param args   构造器参数
     * @return 对象实例；源码为空或编译失败返回 null
     */
    @Override
    public synchronized Object createObject(String source, Object... args) {
        return compileAndInstantiate(source, null, args);
    }

    /**
     * 直接按字符串源码编译，返回编译后的类（不实例化）。
     *
     * @param source 完整 Java 类源码
     * @return 编译类；源码为空或编译失败返回 null
     */
    public synchronized Class<?> compile(String source) {
        return compileSource(source, null);
    }

    /**
     * 按指定父类加载器编译源码（不实例化）。
     *
     * <p>{@link BeanDefinition#withClassLoader(ClassLoader)} 落点：
     * 父加载器非空时经编译器 {@link Compiler#doCompile(String, String, ClassLoader)} 通道，
     * 编译器不支持时由实现决定（{@code JdkCompiler}/{@code AsmCompiler} 均支持）。</p>
     *
     * @param source            完整 Java 类源码
     * @param parentClassLoader 父类加载器，允许为 null（回落标记器默认）
     * @return 编译类；源码为空或编译失败返回 null
     */
    public synchronized Class<?> compile(String source, ClassLoader parentClassLoader) {
        return compileSource(source, parentClassLoader);
    }

    /**
     * 编译源码并实例化。
     *
     * @param source      源码
     * @param classLoader 父类加载器，允许为 null
     * @param args        构造器参数
     * @return 对象实例
     */
    private Object compileAndInstantiate(String source, ClassLoader classLoader, Object[] args) {
        Class<?> type = compileSource(source, classLoader);
        if (type == null) {
            return null;
        }
        return instantiate(type, args == null ? new Object[0] : args);
    }

    /**
     * 按源码里的构造器直接实例化。
     *
     * <p>不用 {@code ClassUtils.forObject}：它对 {@link java.util.List} /
     * {@link java.util.Collection} 子类（如继承 {@code ArrayList} 的动态类）直接返回
     * {@code Wraps.list(16)}，构造器与字段全部被吞掉。这里按构造器参数类型
     * 直接反射构造，找不到才回落到 {@code forObject}。</p>
     *
     * @param type 编译类
     * @param args 构造器参数
     * @return 对象实例
     */
    private static Object instantiate(Class<?> type, Object[] args) {
        Class<?>[] paramTypes = new Class<?>[args.length];
        for (int i = 0; i < args.length; i++) {
            paramTypes[i] = args[i] == null ? Object.class : args[i].getClass();
        }
        Constructor<?> constructor = null;
        try {
            constructor = type.getDeclaredConstructor(paramTypes);
        } catch (NoSuchMethodException ignored) {
            // 按兼容类型（基本类型装箱等）找候选构造器
            for (Constructor<?> candidate : type.getDeclaredConstructors()) {
                if (isCompatible(candidate.getParameterTypes(), args)) {
                    constructor = candidate;
                    break;
                }
            }
        }
        if (constructor == null) {
            return ClassUtils.forObject(type, args);
        }
        try {
            com.chua.common.support.reflection.ReflectUtils.setAccessibleAccessible(constructor);
            return constructor.newInstance(args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("动态类构造失败: " + type.getName(), cause);
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException("动态类构造失败: " + type.getName(), e);
        }
    }

    /**
     * 构造器参数是否兼容（基本类型 ↔ 包装类、null、继承关系）。
     *
     * @param types 构造器参数类型
     * @param args  实际参数
     * @return 兼容返回 true
     */
    private static boolean isCompatible(Class<?>[] types, Object[] args) {
        if (types.length != args.length) {
            return false;
        }
        for (int i = 0; i < types.length; i++) {
            Object value = args[i];
            if (value == null) {
                if (types[i].isPrimitive()) {
                    return false;
                }
                continue;
            }
            if (!wrap(types[i]).isAssignableFrom(value.getClass())) {
                return false;
            }
        }
        return true;
    }

    /**
     * 基本类型转包装类。
     *
     * @param type 类型
     * @return 包装类（非基本类型原样返回）
     */
    private static Class<?> wrap(Class<?> type) {
        if (!type.isPrimitive()) {
            return type;
        }
        if (type == boolean.class) {
            return Boolean.class;
        }
        if (type == byte.class) {
            return Byte.class;
        }
        if (type == short.class) {
            return Short.class;
        }
        if (type == int.class) {
            return Integer.class;
        }
        if (type == long.class) {
            return Long.class;
        }
        if (type == float.class) {
            return Float.class;
        }
        if (type == double.class) {
            return Double.class;
        }
        if (type == char.class) {
            return Character.class;
        }
        return Void.class;
    }

    /**
     * 编译源码并记录当前类 / 类加载器。
     *
     * @param source      源码
     * @param classLoader 父类加载器，允许为 null
     * @return 编译类
     */
    private Class<?> compileSource(String source, ClassLoader classLoader) {
        if (StringUtils.isEmpty(source)) {
            return null;
        }
        Compiler compiler = resolveCompiler();
        String className = qualifiedName(compiler, source);
        Class<?> type;
        try {
            if (classLoader != null && compiler.supportsClassLoader()) {
                type = compiler.doCompile(className, source, classLoader);
            } else {
                type = compiler.doCompile(className, source);
            }
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("动态脚本编译失败: " + className
                    + ", cause: " + e.getMessage(), e);
        }
        if (type == null) {
            return null;
        }
        // 旧类不再被标记器持有：清掉反射缓存，避免 ClassLoader 被静态强引用钉住
        ReflectUtils.evict(this.compiledClass);
        this.compiledClass = type;
        this.type = type;
        this.lastClassLoader = type.getClassLoader() != null
                ? type.getClassLoader()
                : (classLoader != null ? classLoader : this.lastClassLoader);
        return type;
    }

    /**
     * 编译源码并创建对象。
     *
     * <p>兼容 {@link ScriptMarker} 契约：源码从监听器取；纯字符串场景请直接用
     * {@link #createObject(String, Object...)}，不需要任何脚本文件。</p>
     *
     * @param listener    源码监听器
     * @param classLoader 父类加载器，允许为 null
     * @param args        构造器参数
     * @return 对象实例；源码为空或编译失败返回 null
     */
    @Override
    public synchronized Object createObject(Listener listener, ClassLoader classLoader, Object[] args) {
        if (listener == null) {
            return null;
        }
        // 先触发变更检测：FileScriptListener.getSource() 只返回缓存内容，不检查 mtime
        listener.isChange();
        return compileAndInstantiate(listener.getSource(), classLoader, args);
    }

    /**
     * 获取最后一次编译生成的类。
     *
     * @return 编译类，未编译时返回 null
     */
    @Override
    public Class<?> getType() {
        return compiledClass;
    }

    /**
     * 获取最后一次编译使用的类加载器。
     *
     * @return 类加载器，未编译时返回 null
     */
    @Override
    public ClassLoader getScriptClassLoader() {
        return lastClassLoader;
    }

    /**
     * 释放编译类与类加载器引用。
     */
    @Override
    public synchronized void close() {
        ReflectUtils.evict(this.compiledClass);
        if (this.lastClassLoader != null) {
            ClassUtils.unregisterClassLoader(this.lastClassLoader);
        }
        this.compiledClass = null;
        this.lastClassLoader = null;
        this.type = null;
    }

    /**
     * 解析编译器：优先 ASM，其次任意注册实现，最后回退 JDK 编译器。
     *
     * @return 编译器实例
     */
    private static Compiler resolveCompiler() {
        try {
            Compiler compiler = ServiceProvider.of(Compiler.class).getExtension("asm");
            if (compiler != null) {
                return compiler;
            }
        } catch (Exception ignored) {
            // 未装配 asm-starter 时回落 JDK 编译器
        }
        return new JdkCompiler();
    }

    /**
     * 从源码解析全限定类名。
     *
     * @param compiler 编译器
     * @param source   源码
     * @return 全限定类名
     */
    private static String qualifiedName(Compiler compiler, String source) {
        String simpleName = compiler.getClassName(source);
        String pkg = compiler.getPkg(source);
        return pkg == null || pkg.isEmpty() ? simpleName : pkg + "." + simpleName;
    }
}
