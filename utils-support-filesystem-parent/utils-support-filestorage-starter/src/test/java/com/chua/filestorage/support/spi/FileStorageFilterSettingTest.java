package com.chua.filestorage.support.spi;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileStorageFilterSetting} 门户测试：JDK 实现注册与能力口径。
 *
 * <p>门户入口 = SPI 按名取 {@code jdk} 实现后 {@code capabilities} /
 * {@code getFilterChain}。JDK 实现默认无全局滤镜链（探针实测
 * {@code getFilterChain()=[]}）、不排除任何扩展名，能力列表为真实声明
 * 集合（size/resize/grayscale/blur/...）。</p>
 */
class FileStorageFilterSettingTest {

    @Test
    void jdkSettingIsRegistered() {
        Set<String> names = ServiceProvider.of(FileStorageFilterSetting.class).getExtensions();
        assertTrue(names.contains("JDK"), "注册表必须含 JDK，实际 " + names);
        Object instance = ServiceProvider.of(FileStorageFilterSetting.class).getExtension("jdk");
        assertNotNull(instance, "按名 jdk 必须取到实例");
        assertEquals(JdkFileStorageFilterSetting.class, instance.getClass());
    }

    @Test
    void jdkSettingDeclaresCapabilitiesAndEmptyChain() {
        FileStorageFilterSetting setting = ServiceProvider.of(FileStorageFilterSetting.class).getExtension("jdk");
        assertNotNull(setting);
        assertTrue(setting.capabilities().contains("grayscale"),
                "JDK 实现能力必须含 grayscale，实际 " + setting.capabilities());
        assertTrue(setting.capabilities().contains("blur"),
                "JDK 实现能力必须含 blur，实际 " + setting.capabilities());
        assertEquals(0, setting.getFilterChain().size(),
                "JDK 默认全局滤镜链必须为空，实际 " + setting.getFilterChain());
        assertFalse(setting.isExcluded("a.png", "png"), "JDK 默认不得排除 png");
        assertFalse(setting.isExcluded("a.txt", "txt"), "JDK 默认不得排除 txt");
    }
}
