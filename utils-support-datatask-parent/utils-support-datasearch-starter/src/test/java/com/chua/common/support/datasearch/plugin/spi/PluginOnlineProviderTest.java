package com.chua.common.support.datasearch.plugin.spi;

import com.chua.common.support.datasearch.plugin.impl.ClawHubPluginOnlineProvider;
import com.chua.common.support.datasearch.plugin.impl.OpenVsxPluginOnlineProvider;
import com.chua.common.support.datasearch.plugin.impl.SkillHubPluginOnlineProvider;
import com.chua.common.support.datasearch.plugin.impl.VscodeMarketplacePluginOnlineProvider;

import com.chua.common.support.datasearch.plugin.spi.PluginOnlineProvider;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PluginOnlineProvider} 单元测试：SPI 注册、市场主页地址、
 * getPlugins 默认空列表契约、空关键词守卫、安装/卸载占位与 name() 自洽。
 *
 * <p>离线口径：不调用会触网的 search（GitHub 源无空关键词守卫），
 * 只验证默认契约与守卫源。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class PluginOnlineProviderTest {

    /**
     * 索引中的 5 个注册名（大写）。
     */
    private static final Set<String> EXPECTED = Set.of(
            "OPEN-VSX", "VSCODE-MARKETPLACE", "GITHUB-PLUGINS",
            "CLAWHUB-PLUGINS", "SKILLHUB-PLUGINS");

    /**
     * 固定市场主页地址。
     */
    @Test
    void marketUrlFixed() {
        assertEquals("https://clawhub.ai/plugins",
                new ClawHubPluginOnlineProvider().url(), "ClawHub 市场主页应固定");
        assertEquals("https://skillhub.cn/plugins",
                new SkillHubPluginOnlineProvider().url(), "SkillHub 市场主页应固定");
    }

    /**
     * SPI 注册：恰为索引中的 5 个大写注册名，且均可解析。
     */
    @Test
    void spiRegistration() {
        Set<String> names = ServiceProvider.of(PluginOnlineProvider.class).getExtensions();

        assertEquals(EXPECTED, names, "注册名集合应与索引一致");
        for (String name : names) {
            assertNotNull(ServiceProvider.of(PluginOnlineProvider.class).getExtension(name),
                    "扩展名应可解析: " + name);
        }
    }

    /**
     * getPlugins 默认返回空列表，各注册源未覆写时查询结果为空。
     */
    @Test
    void getPluginsDefaultReturnsEmptyList() {
        for (String name : ServiceProvider.of(PluginOnlineProvider.class).getExtensions()) {
            PluginOnlineProvider provider =
                    ServiceProvider.of(PluginOnlineProvider.class).getExtension(name);
            assertTrue(provider.getPlugins().isEmpty(),
                    "默认 getPlugins 应返回空列表: " + name);
        }
    }

    /**
     * 空关键词不触网：默认实现与带守卫的市场源均返回空列表。
     *
     * <p>GitHub 源对空关键词无守卫（会真实扫描仓库），离线验收不调用。</p>
     */
    @Test
    void blankKeywordReturnsEmpty() {
        PluginOnlineProvider bare = new PluginOnlineProvider() {
            @Override
            public String name() {
                return "bare";
            }
        };
        assertTrue(bare.search(null).isEmpty(), "默认 search(null) 应返回空列表");
        assertTrue(bare.search("   ").isEmpty(), "默认 search(空白) 应返回空列表");

        assertTrue(new OpenVsxPluginOnlineProvider().search(null).isEmpty(),
                "Open VSX 空关键词应返回空列表");
        assertTrue(new OpenVsxPluginOnlineProvider().search("  ").isEmpty(),
                "Open VSX 空白关键词应返回空列表");
        assertTrue(new VscodeMarketplacePluginOnlineProvider().search(null).isEmpty(),
                "VS Code Marketplace 空关键词应返回空列表");
        assertTrue(new ClawHubPluginOnlineProvider().search(null).isEmpty(),
                "ClawHub 未覆写 search，应返回空列表");
        assertTrue(new SkillHubPluginOnlineProvider().search("").isEmpty(),
                "SkillHub 未覆写 search，应返回空列表");
    }

    /**
     * install / uninstall 为占位实现，不触网直接返回 true。
     */
    @Test
    void installUninstallReturnTrue() {
        for (String name : ServiceProvider.of(PluginOnlineProvider.class).getExtensions()) {
            PluginOnlineProvider provider =
                    ServiceProvider.of(PluginOnlineProvider.class).getExtension(name);
            assertTrue(provider.install("client", "plugin"), "install 应返回 true: " + name);
            assertTrue(provider.uninstall("client", "plugin"), "uninstall 应返回 true: " + name);
        }
    }

    /**
     * 每个实例的 name() 与注册名一致（大小写不敏感）。
     */
    @Test
    void nameMatchesSpiName() {
        for (String name : ServiceProvider.of(PluginOnlineProvider.class).getExtensions()) {
            PluginOnlineProvider provider =
                    ServiceProvider.of(PluginOnlineProvider.class).getExtension(name);
            assertNotNull(provider, "扩展名应可解析: " + name);
            assertEquals(name.toUpperCase(), provider.name().toUpperCase(),
                    "name() 应与注册名一致: " + name);
            assertFalse(provider.name().isBlank(), "name() 不应为空");
        }
    }
}
