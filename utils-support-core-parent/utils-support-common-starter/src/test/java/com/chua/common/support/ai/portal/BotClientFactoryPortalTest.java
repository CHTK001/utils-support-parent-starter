package com.chua.common.support.ai.portal;

import com.chua.common.support.ai.bot.BotClient;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static com.chua.common.support.ai.portal.AiPortalTestSupport.assertContainsAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BotClient.Factory} 门户测试。
 *
 * <p>Bot 门户的入口类型是 {@code BotClient.Factory}（SPI），调用方经
 * {@link BotClient#auto(String)} / {@link BotClient#builder(String)} 使用。
 * 工厂都有无参构造，走形态① {@code getExtension(name)}。</p>
 *
 * <p><b>未实测</b>：真实平台连接、收发消息、群组与用户接口（需要真实平台凭据），
 * 本测试只覆盖工厂注册表、工厂产物与未知平台的显式失败。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class BotClientFactoryPortalTest {

    /**
     * 运行时真实注册的平台名。
     */
    private static final Set<String> EXPECTED = Set.of(
            "DINGTALK", "FEISHU", "ILINK", "QQ", "WECHAT-PERSONAL", "WHATSAPP");

    @BeforeEach
    void requireModule() {
        AiPortalTestSupport.requireImplementation(BotClient.Factory.class, "DINGTALK",
                "utils-support-dingding-starter");
    }

    /**
     * 工厂注册表完整、名称非空、实现类映射齐全。
     */
    @Test
    void spiCatalogRegistersEveryBotFactory() {
        ServiceProvider<BotClient.Factory> provider = ServiceProvider.of(BotClient.Factory.class);
        Set<String> names = provider.getExtensions();
        assertEquals(6, names.size(), "Bot 平台注册数: " + names);
        assertContainsAll(EXPECTED, names);
        for (String name : names) {
            assertNotNull(name);
            assertTrue(!name.isBlank(), "注册名不得为空白");
            assertNotNull(provider.listType().get(name), "缺少实现类映射: " + name);
        }
    }

    /**
     * 形态①：工厂有无参构造，{@code getExtension(name)} 必须能取到实例。
     */
    @Test
    void everyFactoryIsResolvableWithoutArguments() {
        ServiceProvider<BotClient.Factory> provider = ServiceProvider.of(BotClient.Factory.class);
        for (String name : provider.getExtensions()) {
            BotClient.Factory factory = provider.getExtension(name);
            assertNotNull(factory, "工厂必须能通过 getExtension 取到: " + name);
            assertTrue(factory.getClass().getSimpleName().endsWith("BotClientFactory"),
                    "工厂实现类命名不符合约定: " + factory.getClass().getName());
        }
    }

    /**
     * 工厂产物：{@code create()} 与 {@code builder()} 都必须给出真实对象（尚未连接平台）。
     */
    @Test
    void factoryBuildsClientAndBuilder() {
        ServiceProvider<BotClient.Factory> provider = ServiceProvider.of(BotClient.Factory.class);
        for (String name : provider.getExtensions()) {
            BotClient.Factory factory = provider.getExtension(name);
            assertNotNull(factory);
            BotClient client = factory.create();
            assertNotNull(client, "create() 不得返回 null: " + name);
            assertNotNull(factory.builder(), "builder() 不得返回 null: " + name);
        }
    }

    /**
     * 未知平台：自动创建必须显式 IllegalStateException，不得 NPE 或返回哑客户端。
     */
    @Test
    void unknownPlatformAutoFailsExplicitly() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> BotClient.auto("__no_such_platform__"));
        assertTrue(error.getMessage().contains("__no_such_platform__"), "错误信息必须包含平台名");
    }

    /**
     * 未知平台的 builder 入口同样必须显式 IllegalStateException。
     */
    @Test
    void unknownPlatformBuilderFailsExplicitly() {
        assertThrows(IllegalStateException.class, () -> BotClient.builder("__no_such_platform__"));
    }

    /**
     * 已知平台必须能通过门户静态入口创建（不启动连接）。
     */
    @Test
    void knownPlatformsBuildThroughPortalEntry() {
        for (String platform : new String[]{"dingtalk", "feishu", "qq", "whatsapp", "ilink", "wechat-personal"}) {
            BotClient client = BotClient.auto(platform);
            assertNotNull(client, "已知平台必须可创建: " + platform);
            assertNotNull(BotClient.builder(platform), "已知平台必须有 builder: " + platform);
        }
    }

    /**
     * 未注册的完整平台名（大小写不匹配）也必须显式失败，避免静默落到默认实现。
     */
    @Test
    void noSilentDefaultBotClientExists() {
        ServiceProvider<BotClient.Factory> provider = ServiceProvider.of(BotClient.Factory.class);
        assertNull(provider.getExtension("__no_such_platform__"));
    }
}
