package com.chua.osgi.support.publish;

import com.chua.osgi.support.FelixOsgiLauncher;
import lombok.extern.slf4j.Slf4j;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;

import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 框架内服务发布门面（纯 Java，无 Spring 依赖）。
 *
 * <p>直接委托 {@link FelixOsgiLauncher} 已启动框架的 {@link BundleContext}
 * 完成服务注册，并跟踪注册句柄以支持按实例注销。框架未运行时所有发布操作
 * 为 no-op 返回 {@code false}，与 Spring 侧门面同口径；本类不做 {@code @Spi}
 * 约束校验——{@code @Spi} 门槛由发布方（Spring Bean 发布器）把关，
 * 本门面只负责翻译为 OSGi 注册。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Slf4j
public class FelixServicePublisher {

    /**
     * Felix 启动器（延迟解析其当前框架上下文，框架未启动时为空操作）。
     */
    private volatile FelixOsgiLauncher launcher;

    /**
     * 服务实例 → 其在 OSGi 注册表中的注册句柄（用于按实例注销）。
     */
    private final Map<Object, List<ServiceRegistration<?>>> registrations = new ConcurrentHashMap<>();

    /**
     * 构造发布门面（启动器可稍后绑定）。
     */
    public FelixServicePublisher() {
    }

    /**
     * 构造发布门面并绑定启动器。
     *
     * @param launcher Felix 启动器，可为 {@code null}（稍后 {@link #bind}）
     */
    public FelixServicePublisher(FelixOsgiLauncher launcher) {
        this.launcher = launcher;
    }

    /**
     * 绑定（或更换）Felix 启动器。
     *
     * @param launcher Felix 启动器
     */
    public void bind(FelixOsgiLauncher launcher) {
        this.launcher = launcher;
    }

    /**
     * 框架是否正在运行（可发布服务）。
     */
    public boolean isActive() {
        FelixOsgiLauncher current = launcher;
        return current != null && current.isActive();
    }

    /**
     * 发布服务到 OSGi 注册表。
     *
     * @param type    服务接口类型
     * @param service 服务实例
     * @param <T>     服务类型
     * @return 发布成功返回 {@code true}；框架未运行或参数为空返回 {@code false}
     */
    public <T> boolean publish(Class<T> type, T service) {
        return publish(type, service, null);
    }

    /**
     * 发布带属性的服务到 OSGi 注册表。
     *
     * @param type       服务接口类型
     * @param service    服务实例
     * @param properties 服务属性，可为 {@code null}
     * @param <T>        服务类型
     * @return 发布成功返回 {@code true}
     */
    public <T> boolean publish(Class<T> type, T service, Map<String, Object> properties) {
        if (type == null || service == null || !isActive()) {
            if (type != null && service != null) {
                log.debug("[osgi] Felix 框架未运行，跳过服务发布: {}", type.getName());
            }
            return false;
        }
        try {
            BundleContext bundleContext = launcher.getFrameworkBundleContext();
            ServiceRegistration<T> registration = bundleContext.registerService(type, service,
                    properties == null ? null : new Hashtable<>(properties));
            registrations.computeIfAbsent(service, key -> new CopyOnWriteArrayList<>()).add(registration);
            log.debug("[osgi] 服务已发布: {}（实例 {}）", type.getName(), service.getClass().getName());
            return true;
        } catch (Exception e) {
            log.warn("[osgi] 服务发布失败: {} - {}", type.getName(), e.getMessage());
            return false;
        }
    }

    /**
     * 注销服务：按实例注销其全部注册句柄。
     *
     * @param service 服务实例
     * @return 至少注销一个注册返回 {@code true}
     */
    public boolean unpublish(Object service) {
        List<ServiceRegistration<?>> list = registrations.remove(service);
        if (list == null || list.isEmpty()) {
            return false;
        }
        for (ServiceRegistration<?> registration : list) {
            try {
                registration.unregister();
            } catch (Exception e) {
                log.debug("[osgi] 服务注销跳过（注册可能已失效）: {}", e.getMessage());
            }
        }
        return true;
    }

    /**
     * 注销本门面发布的全部服务（宿主关闭时调用）。
     */
    public void destroy() {
        for (Object service : registrations.keySet()) {
            unpublish(service);
        }
    }
}
