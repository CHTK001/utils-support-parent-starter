package com.chua.common.support.datasearch.pricing.spi;

import com.chua.common.support.ai.chat.ModelDefinition;
import com.chua.common.support.ai.chat.pricing.ModelPricingProvider;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ModelPricingProvider} 门户测试：datasearch 真实价目查询。
 *
 * <p>门户入口 = SPI 按名取 {@code datasearch} 实现后
 * {@code getModelPricing(provider, model)}。价目来自 datasearch 的真实
 * 目录数据（本地资源，非外网）：openai/gpt-4o 与 deepseek/deepseek-chat
 * 必须命中且名字/提供方与查询一致，未注册厂商回 {@code null}。
 * 具体单价数值随目录更新变化，不硬编码价格，只断言命中与归属。</p>
 */
class ModelPricingProviderTest {

    @Test
    void datasearchProviderIsRegistered() {
        Set<String> names = ServiceProvider.of(ModelPricingProvider.class).getExtensions();
        assertTrue(names.contains("DATASEARCH"), "注册表必须含 DATASEARCH，实际 " + names);
        ModelPricingProvider provider = ServiceProvider.of(ModelPricingProvider.class).getExtension("datasearch");
        assertNotNull(provider);
        assertEquals(DataSearchModelPricingProvider.class, provider.getClass());
    }

    @Test
    void knownModelsResolveWithRealNames() {
        ModelPricingProvider provider = ServiceProvider.of(ModelPricingProvider.class).getExtension("datasearch");
        assertNotNull(provider);

        ModelDefinition gpt4o = provider.getModelPricing("openai", "gpt-4o");
        assertNotNull(gpt4o, "openai/gpt-4o 必须命中真实价目");
        assertEquals("GPT-4o", gpt4o.getName());
        assertEquals("openai", gpt4o.getProvider());

        ModelDefinition deepseek = provider.getModelPricing("deepseek", "deepseek-chat");
        assertNotNull(deepseek, "deepseek/deepseek-chat 必须命中真实价目");
        assertEquals("deepseek", deepseek.getProvider());
        assertTrue(deepseek.getName().contains("DeepSeek"),
                "命中模型名必须是真实目录名，实际 " + deepseek.getName());
    }

    @Test
    void unknownProviderReturnsNull() {
        ModelPricingProvider provider = ServiceProvider.of(ModelPricingProvider.class).getExtension("datasearch");
        assertNotNull(provider);
        assertNull(provider.getModelPricing("no-such-provider-xyz", "x"),
                "未注册厂商必须回 null（契约口径），不得伪造价目");
    }
}
