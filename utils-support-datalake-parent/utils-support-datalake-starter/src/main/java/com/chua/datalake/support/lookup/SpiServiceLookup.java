package com.chua.datalake.support.lookup;

import com.chua.common.support.spi.ServiceProvider;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 基于 {@code META-INF/extensions} 的 SPI 查找。
 *
 * <p>只适用于无参构造的实现；需要构造参数的采集器（如 Debezium 的连接配置）
 * 应由 OSGi / ObjectContext / Spring 提供已构造实例，或由宿主直接创建。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class SpiServiceLookup implements ServiceLookup {

    @Override
    public <T> List<T> getServices(Class<T> type) {
        ServiceProvider<T> provider = ServiceProvider.of(type);
        List<T> result = new ArrayList<>();
        for (String name : provider.getExtensions()) {
            try {
                T instance = provider.getNewExtension(name);
                if (instance != null) {
                    result.add(instance);
                }
            } catch (Throwable ignored) {
                // 需要构造参数的实现不能走无参 SPI，交给其它查找来源
            }
        }
        return result.isEmpty() ? Collections.emptyList() : List.copyOf(result);
    }
}
