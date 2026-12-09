package com.chua.common.support.datasearch.skill.spi;

import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * {@link SkillOnlineProvider} 单元测试：SPI 注册与名称映射自洽。
 *
 * <p>离线口径：不调用任何 search / searchMarket，不发起网络请求。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class SkillOnlineProviderTest {

    /**
     * SPI 注册：索引中的 7 个在线源全部注册且可解析。
     */
    @Test
    void allProvidersRegistered() {
        Set<String> names = ServiceProvider.of(SkillOnlineProvider.class).getExtensions();

        assertEquals(7, names.size(), "应注册 7 个在线技能源");
        for (String name : names) {
            assertNotNull(ServiceProvider.of(SkillOnlineProvider.class).getExtension(name),
                    "扩展名应可解析: " + name);
        }
    }

    /**
     * 扩展名映射与实例 name() 自洽。
     */
    @Test
    void listMappingAndNameSelfConsistent() {
        ServiceProvider<SkillOnlineProvider> provider = ServiceProvider.of(SkillOnlineProvider.class);
        for (String name : provider.getExtensions()) {
            SkillOnlineProvider instance = provider.getExtension(name);
            assertNotNull(instance, "扩展名应可解析: " + name);
            assertEquals(name.toUpperCase(), instance.name().toUpperCase(),
                    "name() 应与注册名一致: " + name);
        }
    }
}
