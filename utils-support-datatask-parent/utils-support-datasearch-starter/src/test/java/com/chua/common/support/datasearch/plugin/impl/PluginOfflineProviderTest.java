package com.chua.common.support.datasearch.plugin.impl;

import com.chua.common.support.datasearch.plugin.model.PluginDefinition;
import com.chua.common.support.datasearch.plugin.spi.PluginOfflineProvider;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PluginOfflineProvider} 单元测试：SPI 注册、默认契约、
 * isInstalled 默认值与实例 name() 自洽。
 *
 * <p>离线口径：只扫描本机目录，不发起任何网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class PluginOfflineProviderTest {

    /**
     * 索引中的 12 个注册名（大写）。
     */
    private static final Set<String> EXPECTED = Set.of(
            "CLAUDE", "TRAE-CN", "TRAE", "VSCODE", "CURSOR", "WINDSURF",
            "CLINE", "ROO-CODE", "KILO-CODE", "COPILOT", "ZED", "OPENCLAW");

    /**
     * SPI 注册：恰为索引中的 12 个大写注册名，且均可解析。
     */
    @Test
    void spiRegistration() {
        Set<String> names = ServiceProvider.of(PluginOfflineProvider.class).getExtensions();

        assertEquals(EXPECTED, names, "注册名集合应与索引一致");
        for (String name : names) {
            assertNotNull(ServiceProvider.of(PluginOfflineProvider.class).getExtension(name),
                    "扩展名应可解析: " + name);
        }
    }

    /**
     * 默认契约：未覆写时返回空列表，且所有实现返回非空列表对象。
     */
    @Test
    void listPluginsContract() {
        PluginOfflineProvider bare = new PluginOfflineProvider() {
            @Override
            public String name() {
                return "bare";
            }
        };
        assertTrue(bare.listPlugins().isEmpty(), "默认 listPlugins 应返回空列表");

        for (String name : ServiceProvider.of(PluginOfflineProvider.class).getExtensions()) {
            List<PluginDefinition> plugins =
                    ServiceProvider.of(PluginOfflineProvider.class).getExtension(name).listPlugins();
            assertNotNull(plugins, "listPlugins 不得返回 null: " + name);
        }
    }

    /**
     * 默认契约：未覆写时 isInstalled 返回 false。
     */
    @Test
    void isInstalledContract() {
        PluginOfflineProvider bare = new PluginOfflineProvider() {
            @Override
            public String name() {
                return "bare";
            }
        };
        assertFalse(bare.isInstalled(), "默认 isInstalled 应返回 false");
    }

    /**
     * 每个实例的 name() 与注册名一致（大小写不敏感）。
     */
    @Test
    void nameMatchesSpiName() {
        for (String name : ServiceProvider.of(PluginOfflineProvider.class).getExtensions()) {
            PluginOfflineProvider provider =
                    ServiceProvider.of(PluginOfflineProvider.class).getExtension(name);
            assertNotNull(provider, "扩展名应可解析: " + name);
            assertEquals(name.toUpperCase(), provider.name().toUpperCase(),
                    "name() 应与注册名一致: " + name);
        }
    }
}
