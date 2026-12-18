package com.chua.shield.support.spi;

import com.chua.common.support.spi.ServiceProvider;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ServiceProvider 桥接：仅在 com.chua.common.support.spi.ServiceProvider 存在于类路径时加载，
 * 让可执行 CLI jar（不含 common-starter）不会触发 NoClassDefFoundError。
 */
final class ShieldServiceProviderBridge {

    private ShieldServiceProviderBridge() {
    }

    static <T> Map<String, T> list(Class<T> type) {
        return new LinkedHashMap<>(ServiceProvider.of(type).list());
    }
}
