package com.chua.common.support.ai.portal;

import com.chua.common.support.ai.bot.BotClient;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
 * 本测试只覆盖工厂产物配置回读与未知平台的显式失败。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class BotClientFactoryPortalTest {

    /**
     * 工厂构建器必须把配置写进客户端状态：baseUrl 可从 getConfig 读回，未启动前非运行中。
     */
    @Test
    void factoryBuilderCarriesBaseUrlIntoClientConfig() {
        ServiceProvider<BotClient.Factory> provider = ServiceProvider.of(BotClient.Factory.class);
        Set<String> names = provider.getExtensions();
        assumeTrue(!names.isEmpty(),
                "需要 BotClient.Factory 实现模块在运行时 classpath 上");
        String url = "https://probe.example/api";
        for (String name : names) {
            BotClient.Factory factory = provider.getExtension(name);
            BotClient client = factory.builder()
                    .token("probe-token-123")
                    .secret("probe-secret-456")
                    .baseUrl(url)
                    .build();
            Map<String, Object> config = client.getConfig();
            assertTrue(config.values().stream().anyMatch(v -> url.equals(String.valueOf(v))),
                    name + " builder 必须把 baseUrl 写入客户端配置，实际 " + config);
            assertFalse(client.isRunning(), name + " 未 start 前不应处于运行中");
            client.stop();
            assertFalse(client.isRunning(), name + " stop 后必须保持非运行中");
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
     * 未知平台的 builder 入口同样必须显式 IllegalStateException 并带上平台名。
     */
    @Test
    void unknownPlatformBuilderFailsExplicitly() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> BotClient.builder("__no_such_platform__"));
        assertTrue(error.getMessage().contains("__no_such_platform__"), "错误信息必须包含平台名");
    }
}
