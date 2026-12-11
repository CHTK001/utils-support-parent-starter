package com.chua.common.support.lang.script.marker;

import com.chua.common.support.lang.compile.Compiler;
import com.chua.common.support.lang.compile.JdkCompiler;
import com.chua.common.support.lang.script.marker.listener.Listener;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.ClassUtils;
import com.chua.common.support.utils.ObjectUtils;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.atomic.AtomicReference;
import com.chua.common.support.utils.StringUtils;

/**
 * Java 原生脚本标记器实现。
 *
 * <p>通过 {@link ScriptMarker} SPI 机制注册为 {@code "java"} 脚本引擎，
 * 利用 JDK {@link Compiler}（{@link JdkCompiler}）将 Java 源代码动态编译为 Class 并创建实例。</p>
 *
 * <h3>工作原理</h3>
 * <ol>
 *   <li>从 {@link Listener} 获取 Java 源代码</li>
 *   <li>使用 {@link JdkCompiler} 在内存中编译源码为字节码</li>
 *   <li>通过反射创建对象实例</li>
 *   <li>暴露最后一次使用的 {@link JdkCompiler.DynamicClassLoader}，供 {@link
 *   com.chua.common.support.objects.definition.AbstractScriptDefinition} 管理生命周期</li>
 * </ol>
 *
 * <h3>类加载器生命周期</h3>
 * <ul>
 *   <li>若传入的 classLoader 是 {@link JdkCompiler.DynamicClassLoader} 实例，则复用且不关闭</li>
 *   <li>若为其他 ClassLoader 或 null，则新建 DynamicClassLoader 包装传入的 parent</li>
 *   <li>热重载时由 {@link com.chua.common.support.objects.definition.AbstractScriptDefinition} 负责销毁旧的 ClassLoader</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.42
 * @see ScriptMarker
 * @see Listener
 * @see JdkCompiler
 */
@Spi("java")
@Slf4j
public class JavaScriptMarker extends AbstractScriptMarker {

    /**
     * JDK 动态编译器实例
     */
    private final Compiler compiler = new JdkCompiler();

    /**
     * 最后一次编译生成的 Class 类型
     */
    private Class<?> compiledClass;

    /**
     * 最后一次编译脚本时使用的类加载器
     */
    private volatile ClassLoader lastClassLoader;

    /**
     * 上一代类加载器（热重载后暂存一代，供旧实例安全退出）
     */
    private volatile ClassLoader previousClassLoader;

    /**
     * 上一代编译类（与 previousClassLoader 配对，用于清理反射缓存）
     */
    private volatile Class<?> previousClass;

    /**
     * 创建Object
     */
    @Override
    public synchronized Object createObject(Listener listener, ClassLoader classLoader, Object[] args) {
        if (listener == null) {
            return null;
        }

        String source = listener.getSource();
        if (StringUtils.isEmpty(source)) {
            return null;
        }

        boolean reuseClassLoader = classLoader instanceof JdkCompiler.DynamicClassLoader;
        JdkCompiler.DynamicClassLoader dynamicClassLoader = reuseClassLoader
                ? (JdkCompiler.DynamicClassLoader) classLoader
                : new JdkCompiler.DynamicClassLoader(
                ObjectUtils.defaultIfNull(classLoader, ClassUtils.getDefaultClassLoader()));

        try {
            this.compiledClass = compiler.compiler(source, dynamicClassLoader);
            if (this.lastClassLoader != null && this.lastClassLoader != dynamicClassLoader) {
                // 只保留最近两代；更早的一代在这里断开引用，交给 GC 回收 Metaspace
                cleanupPreviousClassLoader();
                this.previousClassLoader = this.lastClassLoader;
                this.previousClass = this.compiledClass;
            }
            this.lastClassLoader = dynamicClassLoader;
            return ClassUtils.forObject(compiledClass, args);
        } catch (Exception e) {
            log.error("[JavaScriptMarker] Java 脚本编译失败", e);
            return null;
        }
    }

    @Override
    public Class<?> getType() {
        return compiledClass;
    }

    /**
     * 获取ScriptClassLoader
     */
    @Override
    public ClassLoader getScriptClassLoader() {
        return lastClassLoader;
    }

    /**
     * 断开上一代类加载器的引用。
     *
     * <p>{@link JdkCompiler.DynamicClassLoader} 没有 close()，Metaspace 只能靠
     * ClassLoader 不可达后由 GC 回收；因此这里只负责解除引用并从全局注册表移除，
     * 保证热重载后旧一代 Class 不会因为标记器持有而被永久滞留。</p>
     */
    public void cleanupPreviousClassLoader() {
        ClassLoader prev = this.previousClassLoader;
        if (prev != null) {
            ClassUtils.unregisterClassLoader(prev);
            this.previousClassLoader = null;
        }
        // 反射缓存是静态强引用：不清理会把上一代 Class 与 ClassLoader 一直钉住
        ReflectUtils.evict(this.previousClass);
        this.previousClass = null;
    }

    /**
     * 释放标记器保留的上一代类加载器；当前一代由脚本定义销毁时关闭。
     */
    @Override
    public void close() {
        cleanupPreviousClassLoader();
        ReflectUtils.evict(this.compiledClass);
        this.lastClassLoader = null;
        this.compiledClass = null;
    }
}
