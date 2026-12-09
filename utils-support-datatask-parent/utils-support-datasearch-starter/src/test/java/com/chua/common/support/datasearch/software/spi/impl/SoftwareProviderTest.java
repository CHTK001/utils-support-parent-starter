package com.chua.common.support.datasearch.software.spi.impl;

import com.chua.common.support.datasearch.software.spi.SoftwareProvider;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SoftwareProvider} SPI 单元测试：注册名集合与索引一致、
 * 每个扩展名可解析且 name() 自洽、接口对空关键词无守卫（离线不调用）。
 *
 * <p>离线口径：不调用任何 search（会拉起子进程），只断言注册与契约。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class SoftwareProviderTest {

    /**
     * 索引中的 12 个注册名（大写）。
     */
    private static final Set<String> EXPECTED = Set.of(
            "PACKAGE-MANAGER", "NPM", "PIP", "CARGO", "GEM", "COMPOSER",
            "NUGET", "GO", "CONDA", "HELM", "VCPKG", "PACMAN");

    /**
     * getExtensions 恰为索引中的 12 个大写注册名。
     */
    @Test
    void allTwelveSpiNamesRegistered() {
        Set<String> names = ServiceProvider.of(SoftwareProvider.class).getExtensions();

        assertEquals(12, names.size(), "应注册 12 个软件源");
        assertEquals(EXPECTED, names, "注册名集合应与索引一致");
    }

    /**
     * 每个扩展名可解析，且实例 name() 与注册名一致（大小写不敏感）。
     */
    @Test
    void eachExtensionResolvableAndNameMatches() {
        for (String name : ServiceProvider.of(SoftwareProvider.class).getExtensions()) {
            SoftwareProvider provider = ServiceProvider.of(SoftwareProvider.class).getExtension(name);
            assertNotNull(provider, "扩展名应可解析: " + name);
            assertEquals(name, provider.name().toUpperCase(),
                    "实例 name() 应与注册名一致: " + name);
        }
    }

    /**
     * 接口对空关键词没有默认守卫（search 为抽象方法），离线验收不得调用。
     */
    @Test
    void blankKeywordHasNoGuardAndIsNotInvokedOffline() throws Exception {
        Method search = SoftwareProvider.class.getMethod("search", String.class);

        assertFalse(search.isDefault(), "接口 search 应为抽象方法，空关键词由实现自行处理");
        assertTrue(java.lang.reflect.Modifier.isAbstract(search.getModifiers()),
                "search 应为抽象方法");
    }
}
