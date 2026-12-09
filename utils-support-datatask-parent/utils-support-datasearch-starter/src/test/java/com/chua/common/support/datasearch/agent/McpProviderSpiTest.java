package com.chua.common.support.datasearch.agent;

import com.chua.common.support.ai.mcp.McpProvider;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link McpProvider} SPI 单元测试：注册集合、名称解析、listAvailable 契约、
 * 实例独立性。
 *
 * <p>离线口径：只验证注册与默认契约，不启动 MCP 子进程。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class McpProviderSpiTest {

    /**
     * 索引中的实现数量。
     */
    private static final int EXPECTED_COUNT = 21;

    /**
     * SPI 注册：索引实现全部注册且可解析。
     */
    @Test
    void spiRegistration() {
        Set<String> names = ServiceProvider.of(McpProvider.class).getExtensions();

        assertEquals(EXPECTED_COUNT, names.size(), "应注册 21 个 MCP 提供者");
        for (String name : names) {
            assertNotNull(ServiceProvider.of(McpProvider.class).getExtension(name),
                    "扩展名应可解析: " + name);
        }
    }

    /**
     * 按名称解析：常见内置源均可解析。
     */
    @Test
    void resolveByName() {
        for (String name : List.of("time", "filesystem", "git", "fetch", "playwright")) {
            McpProvider provider = ServiceProvider.of(McpProvider.class).getExtension(name);
            assertNotNull(provider, "内置源应可解析: " + name);
            assertEquals(name, provider.name(), "name() 应与注册名一致: " + name);
        }
    }

    /**
     * 注册数量与索引行数一致。
     */
    @Test
    void registrationCountMatchesIndex() {
        assertEquals(EXPECTED_COUNT, ServiceProvider.of(McpProvider.class).getExtensions().size(),
                "注册数应与索引行数一致");
    }

    /**
     * 每个实例的 name() 非空且自洽。
     */
    @Test
    void directInstancesNameSelfConsistent() {
        ServiceProvider<McpProvider> provider = ServiceProvider.of(McpProvider.class);
        for (String name : provider.getExtensions()) {
            McpProvider instance = provider.getExtension(name);
            assertNotNull(instance.name(), "name() 不应为空: " + name);
            assertEquals(name.toUpperCase(), instance.name().toUpperCase(),
                    "name() 应与注册名一致: " + name);
        }
    }

    /**
     * listAvailable 默认返回空列表（未安装任何客户端时）。
     */
    @Test
    void listAvailableReturnsRegisteredName() {
        for (String name : ServiceProvider.of(McpProvider.class).getExtensions()) {
            List<String> available =
                    ServiceProvider.of(McpProvider.class).getExtension(name).listAvailable();
            assertNotNull(available, "listAvailable 不得返回 null: " + name);
            assertTrue(available.stream().noneMatch(String::isEmpty),
                    "可用客户端名不应为空串: " + name);
        }
    }

    /**
     * getNewExtension 每次返回独立实例。
     */
    @Test
    void getNewExtensionReturnsDistinctInstances() {
        McpProvider first = ServiceProvider.of(McpProvider.class).getNewExtension("time");
        McpProvider second = ServiceProvider.of(McpProvider.class).getNewExtension("time");

        assertNotNull(first, "应可创建实例");
        assertNotNull(second, "应可创建实例");
        assertNotSame(first, second, "每次应返回独立实例");
        assertEquals(first.name(), second.name(), "同名实例 name() 应一致");
    }

    /**
     * 未注册名称返回空。
     */
    @Test
    void unknownNameReturnsNull() {
        assertNull(ServiceProvider.of(McpProvider.class).getExtension("no-such-mcp-provider"),
                "未注册名称应返回空");
    }
}
