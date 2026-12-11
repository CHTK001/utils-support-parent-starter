package com.chua.groovy.support.script;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.task.script.AbstractScriptProvider;
import com.chua.common.support.task.script.ScriptHost;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.utils.ClassUtils;
import groovy.lang.Binding;
import groovy.lang.GroovyClassLoader;
import groovy.lang.GroovySystem;
import groovy.lang.Script;
import org.codehaus.groovy.control.CompilerConfiguration;
import org.codehaus.groovy.reflection.ClassInfo;
import org.codehaus.groovy.runtime.InvokerHelper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

/**
 * Groovy 脚本执行提供器，基于每个脚本独立的 {@link GroovyClassLoader} 加载并执行。
 *
 * <p>SPI 类型：{@code groovy}。context 中的 Map 条目会逐个暴露为 Groovy 绑定变量。</p>
 *
 * <ul>
 *   <li>每个脚本使用自己的 ClassLoader，热重载或卸载时关闭它，避免共享 Shell 的
 *   缓存把旧 Class 永久钉在 Metaspace；</li>
 *   <li>源码监听、热重载与卸载由 {@link AbstractScriptProvider} 统一处理：修改脚本文件后
 *   下一次执行自动重新编译；</li>
 *   <li>每次执行新建 {@link Script} 实例，避免复用带执行期状态的实例带来的并发问题。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi("groovy")
public class GroovyScriptProvider extends AbstractScriptProvider {

    /**
     * 上下文中脚本宿主的键（与 {@code JavaScriptProvider} 同名，两个引擎共用一套上下文约定）
     */
    private static final String SCRIPT_HOST_KEY = "scriptHost";

    /**
     * 每个脚本独立的编译配置（UTF-8 源码）
     */
    private static final CompilerConfiguration CONFIGURATION = new CompilerConfiguration();

    static {
        CONFIGURATION.setSourceEncoding("UTF-8");
    }

    /**
     * 获取引擎名称。
     *
     * @return 引擎名称 {@code groovy}
     */
    @Override
    public String engineName() {
        return "groovy";
    }

    /**
     * 编译 Groovy 脚本：每个脚本一个独立 ClassLoader。
     *
     * @param scriptPath 脚本路径
     * @param source     脚本源码
     * @return 编译产物（ClassLoader + 脚本类）
     */
    @Override
    protected Object compile(Path scriptPath, String source) {
        GroovyClassLoader loader = new GroovyClassLoader(ClassUtils.getDefaultClassLoader(), CONFIGURATION);
        try {
            return new Compiled(loader, loader.parseClass(source));
        } catch (RuntimeException e) {
            // Groovy 的 CompilationFailedException 等运行时异常原样透出
            closeQuietly(loader);
            throw e;
        } catch (Exception e) {
            closeQuietly(loader);
            throw new IllegalStateException("Groovy 脚本编译失败: " + scriptPath
                    + ", cause: " + e.getMessage(), e);
        }
    }

    /**
     * 执行脚本：context 中的 Map 条目会逐个暴露为 Groovy 绑定变量（{@code context} 也作为变量注入）。
     *
     * <p>宿主装配：上下文里带 {@link ScriptHost} 时，脚本实例创建后立即做一次字段装配，
     * 使脚本类上声明的 {@code @Autowired} 生效（与 {@code JavaScriptProvider} 的行为对齐）。
     * 脚本内部 {@code new} 出来的对象不会自动装配，需要在脚本里显式调用
     * {@code scriptHost.inject(对象)} 或直接用 {@code objectContext.getBean(...)} 取 Bean。</p>
     *
     * @param compiled 编译产物
     * @param context  绑定上下文（可为 Map 或其他对象）
     * @return 脚本求值结果
     */
    @Override
    protected Object doExecute(Object compiled, Object context) {
        Compiled script = (Compiled) compiled;
        Binding binding = new Binding();
        binding.setVariable("context", context);
        if (context instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() instanceof String key) {
                    binding.setVariable(key, entry.getValue());
                }
            }
        }
        Script instance = InvokerHelper.createScript(script.type(), binding);
        injectHost(instance, context);
        return instance.run();
    }

    /**
     * 释放脚本类加载器：清缓存并关闭，帮助 Metaspace 回收。
     *
     * @param compiled 编译产物
     */
    @Override
    protected void release(Object compiled) {
        if (compiled instanceof Compiled script) {
            ReflectUtils.evict(script.type());
            removeMetaClass(script.type());
            closeQuietly(script.loader());
        }
    }

    /**
     * 移除 Groovy 全局元类注册表里的脚本类，避免 MetaClass 反向钉住 ClassLoader。
     *
     * @param type 脚本类，允许为 null
     */
    private static void removeMetaClass(Class<?> type) {
        if (type == null) {
            return;
        }
        try {
            GroovySystem.getMetaClassRegistry().removeMetaClass(type);
            ClassInfo.remove(type);
        } catch (Exception ignored) {
            // 元类 / ClassInfo 清理失败不阻断卸载
        }
    }

    /**
     * 若上下文携带脚本宿主，则对脚本实例做一次字段装配。
     *
     * <p>装配失败不抛出：宿主能力是增强项，不该把脚本执行带崩。</p>
     *
     * @param instance 脚本实例
     * @param context  执行上下文
     */
    private static void injectHost(Object instance, Object context) {
        if (!(context instanceof Map)) {
            return;
        }
        Object host = ((Map<?, ?>) context).get(SCRIPT_HOST_KEY);
        if (host instanceof ScriptHost) {
            ((ScriptHost) host).inject(instance);
        }
    }

    /**
     * 静默关闭 GroovyClassLoader，忽略异常。
     *
     * @param loader 待关闭的类加载器
     */
    private static void closeQuietly(GroovyClassLoader loader) {
        if (loader == null) {
            return;
        }
        try {
            loader.clearCache();
            loader.close();
        } catch (IOException ignored) {
            // 关闭失败不影响脚本卸载
        } catch (Exception ignored) {
            // 清理失败不影响脚本卸载
        }
    }

    /**
     * 编译产物：脚本类加载器与脚本类。
     *
     * @param loader 脚本类加载器
     * @param type   编译后的脚本类
     */
    private record Compiled(GroovyClassLoader loader, Class<?> type) {
    }
}
