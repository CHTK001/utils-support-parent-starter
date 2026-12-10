package com.chua.datalake.support.lookup;

import java.util.List;

/**
 * 服务查找抽象：让数据中台从不同容器获取采集器实例。
 *
 * <p>三个来源共用同一契约，避免把 OSGi / ObjectContext / Spring 的类型带进核心装配：</p>
 * <ul>
 *   <li>{@code SpiServiceLookup}：{@code META-INF/extensions} 的 SPI 实现（无参构造）；</li>
 *   <li>{@code OsgiServiceLookup}：OSGi 服务注册表，支持运行时安装/卸载后重新查找；</li>
 *   <li>{@code ObjectContextServiceLookup}：轻量 IoC 容器的 Bean；</li>
 *   <li>Spring 宿主实现放在 spring-support-datalake-starter，用 ListableBeanFactory 取 Bean。</li>
 * </ul>
 *
 * <p>实现必须每次调用都返回当前视图，不得永久缓存 miss；运行期卸载的实例由
 * {@code CollectorManager} 负责 {@code stop()} 与摘除。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface ServiceLookup {

    /**
     * 按类型获取当前所有实例。
     *
     * @param type 类型
     * @param <T>  泛型
     * @return 实例列表；没有时返回空列表，不返回 null
     */
    <T> List<T> getServices(Class<T> type);
}
