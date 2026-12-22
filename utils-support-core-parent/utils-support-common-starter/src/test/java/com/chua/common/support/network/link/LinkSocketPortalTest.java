package com.chua.common.support.network.link;

import com.chua.common.support.nativeapi.NativeServices;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LinkSocket 门户测试：选项校验、网卡枚举与「无 native 实现」时的明确降级语义。
 *
 * <p>本模块只有契约与门户；原生实现由 {@code utils-support-native-link} 提供。
 * 因此 common 自身测试类路径下门户必须报告不可用，且 open 抛出可读 IOException，
 * 不能伪造成功或泄漏内部实现类型。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class LinkSocketPortalTest {

    @Test
    void optionsDefaultsAndValidation() {
        LinkSocketOptions defaults = LinkSocketOptions.defaults("eth0");
        assertEquals("eth0", defaults.deviceName());
        assertEquals(LinkEtherType.ALL, defaults.etherType());
        assertFalse(defaults.promiscuous());
        assertEquals(0, defaults.readTimeoutMillis());

        LinkSocketOptions built = LinkSocketOptions.builder()
                .deviceName(" eth0 ")
                .etherType(LinkEtherType.ARP)
                .promiscuous(true)
                .readTimeoutMillis(500)
                .build();
        assertEquals("eth0", built.deviceName());
        assertEquals(LinkEtherType.ARP, built.etherType());
        assertTrue(built.promiscuous());
        assertEquals(500, built.readTimeoutMillis());

        assertThrows(IllegalArgumentException.class, () -> new LinkSocketOptions(" ", 0x0800, false, 0));
        assertThrows(IllegalArgumentException.class, () -> new LinkSocketOptions("eth0", -1, false, 0));
        assertThrows(IllegalArgumentException.class, () -> new LinkSocketOptions("eth0", 0x0800, false, -1));
    }

    @Test
    void devicesCanBeListedAndLookedUp() {
        List<LinkDevice> devices = LinkDevice.list();
        assertNotNull(devices);
        for (LinkDevice device : devices) {
            assertNotNull(device.name());
            assertFalse(device.name().isBlank());
            assertTrue(device.index() >= 0);
            if (device.macAddress() != null) {
                assertNotNull(device.requireMacAddress());
            }
        }
        assertNull(LinkDevice.find("definitely-not-a-real-nic-0"));
        if (!devices.isEmpty()) {
            LinkDevice first = devices.get(0);
            LinkDevice found = LinkDevice.find(first.name());
            assertNotNull(found);
            assertEquals(first.name(), found.name());
            assertEquals(first.index(), found.index());
        }
    }

    @Test
    void unavailableWithoutNativeImplementation() {
        assertNull(NativeServices.get(LinkSocketProvider.class),
                "common 模块测试类路径不应包含 native-link 实现");
        assertFalse(LinkSocket.isAvailable());
        IOException error = assertThrows(IOException.class,
                () -> LinkSocket.open(LinkSocketOptions.defaults("eth0")));
        assertNotNull(error.getMessage());
        assertFalse(error.getMessage().isBlank());
        assertTrue(error.getMessage().contains("不支持") || error.getMessage().contains("原生库"),
                error.getMessage());
    }

    @Test
    void openRejectsNullOptions() {
        assertThrows(NullPointerException.class, () -> LinkSocket.open(null));
    }
}
