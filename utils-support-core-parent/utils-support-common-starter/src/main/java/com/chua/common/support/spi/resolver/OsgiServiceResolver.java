package com.chua.common.support.spi.resolver;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.osgi.OsgiLauncher;
import com.chua.common.support.osgi.OsgiLauncherHolder;
import com.chua.common.support.spi.definition.ServiceDefinition;
import com.chua.common.support.spi.definition.ServiceDefinitionUtils;
import lombok.extern.slf4j.Slf4j;
import java.util.Collections;
import java.util.List;

/**
 * OSGI 服务解析器，从已激活的 OSGI 框架实例中获取 SPI 服务实现。
 * <p>
 * OSGI 支持按 id 多实例，但 {@code ServiceProvider} 的动态视图<b>默认只集成
 * {@code default} 实例</b>：无参构造取默认实例，非默认 id 的实例不进 SPI 动态解析，
 * 避免多套框架的同类服务在全局 SPI 表里互相覆盖。需要集成非默认实例的宿主
 * 应显式构造 {@link #OsgiServiceResolver(String)} 并自行装配。
 * </p>
 * <p>
 * 通过 {@link OsgiLauncherHolder} 获取已激活的 OSGI 启动器，
 * 再调用 {@link OsgiLauncher#getServices(Class)} 查找与指定类型匹配的服务。
 * </p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
public class OsgiServiceResolver implements ServiceResolver {

    /**
     * 本解析器集成的框架实例 id。框架 {@code ServiceProvider} 装配使用无参构造，
     * 恒为默认实例 {@link OsgiLauncher#DEFAULT_ID}。
     */
    private final String id;

    /**
     * 创建默认解析器，只集成 {@code default} 实例。
     */
    public OsgiServiceResolver() {
        this(OsgiLauncher.DEFAULT_ID);
    }

    /**
     * 创建指定实例的解析器（供显式装配非默认框架的宿主使用；
     * 空 id 回落默认实例）。
     *
     * @param id 框架实例 id
     */
    public OsgiServiceResolver(String id) {
        this.id = OsgiLauncher.normalizeId(id);
    }

    /**
     * 本解析器集成的框架实例 id。
     *
     * @return 实例 id，恒不为 {@code null}
     */
    public String getId() {
        return id;
    }

    /**
     * 解析
     */
    @Override
    public List<ServiceDefinition> resolve(Class<?> type, ClassLoader classLoader) {
        OsgiLauncher launcher = OsgiLauncherHolder.get(id);
        if (launcher == null || !launcher.isActive()) {
            return Collections.emptyList();
        }

        List<?> services = launcher.getServices(type);
        if (services.isEmpty()) {
            return Collections.emptyList();
        }

        List<ServiceDefinition> result = Wraps.list();
        for (Object service : services) {
            try {
                // 命名与静态索引同口径：@Spi 多别名全部展开、order 保留，
                // 无 @Spi 时回落简单类名（旧行为）；类 FQN 名恒登记一份兜底按全名查找。
                // 这样 bundle 按 @Spi 声明的业务名（getExtension("hello")）直接命中，
                // 无需宿主或 bundle 再做映射。
                for (ServiceDefinition definition : buildDefinitions(type, service)) {
                    definition.setLoaded(true);
                    definition.setLoadTime(System.currentTimeMillis());
                    result.add(definition);
                }
            } catch (Exception e) {
                log.debug("Failed to create ServiceDefinition from OSGI service: {}", e.getMessage());
            }
        }
        return result;
    }

    /**
     * 是否Dynamic
     */
    @Override
    public boolean isDynamic() {
        return true;
    }

    /**
     * 按实现类 {@code @Spi} 注解展开定义：全部别名各一份，恒附一份类全限定名定义；
     * 无注解时回落简单类名（旧口径）。order 与 {@code @SpiDefault} 标记原样保留，
     * 与静态索引登记的定义同语义。
     *
     * @param type    服务接口类型
     * @param service 服务实例
     * @return 定义列表
     */
    private List<ServiceDefinition> buildDefinitions(Class<?> type, Object service) {
        Class<?> implClass = service.getClass();
        List<String> names = Wraps.list();
        int order = 0;
        com.chua.common.support.spi.annotations.Spi spi =
                implClass.getAnnotation(com.chua.common.support.spi.annotations.Spi.class);
        if (spi != null) {
            order = spi.order();
            if (spi.value() != null) {
                for (String value : spi.value()) {
                    if (value != null && !value.isBlank() && !names.contains(value.trim())) {
                        names.add(value.trim());
                    }
                }
            }
        }
        if (names.isEmpty()) {
            // 无 @Spi 的旧口径：只登记简单类名一份（不附加全名，避免重复定义）
            names.add(implClass.getSimpleName());
        } else {
            // 有 @Spi 时另附类全限定名一份，兜底按全名查找
            String fqn = implClass.getName();
            if (!names.contains(fqn)) {
                names.add(fqn);
            }
        }
        List<ServiceDefinition> definitions = Wraps.list();
        for (String name : names) {
            ServiceDefinition definition = ServiceDefinitionUtils.buildDefinitionAlias(type,
                    OsgiServiceResolver.class, service, implClass, null, name, order);
            if (implClass.isAnnotationPresent(
                    com.chua.common.support.spi.annotations.SpiDefault.class)) {
                definition.setDefault(true);
            }
            definitions.add(definition);
        }
        return definitions;
    }
}
