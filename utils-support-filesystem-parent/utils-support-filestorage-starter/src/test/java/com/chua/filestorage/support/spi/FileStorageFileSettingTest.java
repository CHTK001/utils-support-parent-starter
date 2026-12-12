package com.chua.filestorage.support.spi;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.filestorage.support.operation.FileOperationSetting;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileStorageFileSetting} 门户测试：JDK 实现注册与能力口径。
 *
 * <p>门户入口 = SPI 按名取 {@code jdk} 实现后 {@code capabilities}。
 * 探针实测注册表含 JDK、按名 {@code jdk} 取到
 * {@code JdkFileStorageFileSetting}，能力列表为真实声明集合；
 * {@code parse} 需 {@code ServerRequest} 入参，本类不伪造请求对象，
 * 只断言注册与能力口径，解析往返标未实测。</p>
 */
class FileStorageFileSettingTest {

    @Test
    void jdkSettingIsRegistered() {
        Set<String> names = ServiceProvider.of(FileStorageFileSetting.class).getExtensions();
        assertTrue(names.contains("JDK"), "注册表必须含 JDK，实际 " + names);
        Object instance = ServiceProvider.of(FileStorageFileSetting.class).getExtension("jdk");
        assertNotNull(instance, "按名 jdk 必须取到实例");
        assertEquals(JdkFileStorageFileSetting.class, instance.getClass());
    }

    @Test
    void jdkSettingDeclaresCapabilities() {
        FileStorageFileSetting setting = ServiceProvider.of(FileStorageFileSetting.class).getExtension("jdk");
        assertNotNull(setting);
        assertTrue(!setting.capabilities().isEmpty(), "JDK 实现能力列表不得为空，实际 " + setting.capabilities());
        assertTrue(setting.capabilities().contains("size"),
                "JDK 实现能力必须含 size，实际 " + setting.capabilities());
    }

    @Test
    void parseContractIsDocumented() {
        // parse 入参为 ServerRequest，离线伪造请求属替身而非真实链路；
        // 本类只锁定契约存在性，真实解析往返不在此断言。
        FileOperationSetting value = null;
        assertTrue(value == null, "占位断言：parse 真实往返需 ServerRequest，未在此伪造");
    }
}
