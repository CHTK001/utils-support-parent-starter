package com.chua.openai.support.portal;

import com.chua.common.support.ai.chat.AuthHeaders;
import com.chua.common.support.ai.translate.TranslateClient;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TranslateClient} 门户真跑测试（落在 openai-starter 自身 classpath）。
 *
 * <p>只经门户入口验证：SPI 注册表（仅 openai-starter 的 7 个兼容别名）、
 * 带参取用形态、未知 provider 显式不可用、认证头三态、远端不可达必抛异常，
 * 以及经本地 HttpServer 桩的真实 HTTP 链路（chat/completions 译文收敛）。</p>
 *
 * <p><b>未实测</b>：真实翻译结果（需要有效凭据与外网）；bilibili 等他模块实现。</p>
 */
class TranslateClientPortalTest {

    /** 桩返回的固定翻译响应。 */
    private static final String RESPONSE = """
            {
              "id": "chatcmpl-portal",
              "object": "chat.completion",
              "model": "gpt-4o-mini",
              "choices": [{
                "index": 0,
                "message": {"role": "assistant", "content": "门户测试译文"},
                "finish_reason": "stop"
              }],
              "usage": {"prompt_tokens": 9, "completion_tokens": 4, "total_tokens": 13}
            }
            """;

    /**
     * 门户必须注册的 provider 名（openai-starter 的实现族）。
     */
    private static final Set<String> EXPECTED = Set.of(
            "CUSTOM", "DOTS", "GITEE", "GITHUB", "OPENAI", "SENSETIME", "SILICONFLOW");

    private static com.chua.common.support.ai.translate.TranslateClientSetting setting(String baseUrl) {
        return com.chua.common.support.ai.translate.TranslateClientSetting.builder()
                .provider("openai").appKey("portal-test-key").baseUrl(baseUrl).build();
    }

    /**
     * 注册表完整、名称非空、实现类映射齐全。
     */
    @Test
    void spiCatalogRegistersEveryTranslateProvider() {
        ServiceProvider<TranslateClient> provider = ServiceProvider.of(TranslateClient.class);
        Set<String> names = provider.getExtensions();
        assertEquals(7, names.size(), "翻译 provider 注册数: " + names);
        Set<String> missing = new java.util.HashSet<>(EXPECTED);
        missing.removeAll(names);
        assertTrue(missing.isEmpty(), "缺少注册名: " + missing + "，实际: " + names);
        for (String name : names) {
            assertNotNull(name);
            assertTrue(!name.isBlank(), "注册名不得为空白");
            assertNotNull(provider.listType().get(name), "缺少实现类映射: " + name);
        }
    }

    /**
     * 形态②：全部实现需要构造参数，{@code getExtension} 恒 null，{@code getNewExtension} 可取。
     */
    @Test
    void everyProviderIsInstantiableThroughConstructorArgs() {
        ServiceProvider<TranslateClient> provider = ServiceProvider.of(TranslateClient.class);
        for (String name : provider.getExtensions()) {
            assertNull(provider.getExtension(name), "带参实现不得用无参 getExtension: " + name);
            TranslateClient client = provider.getNewExtension(name,
                    com.chua.common.support.ai.translate.TranslateClientSetting.builder()
                            .provider(name.toLowerCase()).appKey("portal-test-key").build());
            assertNotNull(client, "getNewExtension 必须能创建: " + name);
        }
    }

    /**
     * 未知 provider 必须显式返回 null。
     */
    @Test
    void unknownProviderIsExplicitlyUnavailable() {
        ServiceProvider<TranslateClient> provider = ServiceProvider.of(TranslateClient.class);
        assertNull(provider.getNewExtension("__no_such_provider__",
                com.chua.common.support.ai.translate.TranslateClientSetting.builder()
                        .provider("__no_such_provider__").appKey("k").build()));
        assertNull(TranslateClient.create("__no_such_provider__", "k"));
    }

    /**
     * 认证头：无 key 返回 null；有 key 时标准 Bearer；authScheme=none 显式不发头。
     */
    @Test
    void authHeaderFollowsKeyAndScheme() {
        assertNull(TranslateClient.create("openai", "").resolveAuthHeader(), "无 key 不得发送认证头");

        Map.Entry<String, String> auth = TranslateClient.create("openai", "sk-test").resolveAuthHeader();
        assertNotNull(auth, "有 key 必须有认证头");
        assertEquals(AuthHeaders.DEFAULT_HEADER, auth.getKey());
        assertEquals("Bearer sk-test", auth.getValue());

        TranslateClient none = TranslateClient.create(
                com.chua.common.support.ai.translate.TranslateClientSetting.builder()
                        .provider("openai").appKey("sk-test").authScheme("none").build());
        assertNull(none.resolveAuthHeader(), "authScheme=none 必须显式不发认证头");
    }

    /**
     * 远端不可达必须抛异常，绝不能返回空译文冒充成功。
     */
    @Test
    void unreachableEndpointFailsExplicitly() {
        TranslateClient client = TranslateClient.create("openai", "k", "http://127.0.0.1:1");
        assertNotNull(client);
        assertThrows(RuntimeException.class, () -> client.translateSync("hello"));
    }

    /**
     * 真实 HTTP 链路：本地桩断言路径/请求体/认证头，译文必须收敛为业务结论。
     */
    @Test
    void translateOverStubServerConvergesTranslation() throws Exception {
        try (OpenAiPortalStubServer stub = new OpenAiPortalStubServer()
                .on("/v1/chat/completions", RESPONSE)) {
            String baseUrl = stub.start();
            TranslateClient client = TranslateClient.create(setting(baseUrl));
            assertNotNull(client);
            String translated = client.translateSync("hello");
            assertEquals("/v1/chat/completions", stub.firstPath());
            assertEquals("Bearer portal-test-key", stub.firstAuth());
            assertTrue(stub.allBodies().contains("hello"), "请求体必须含原文: " + stub.allBodies());
            assertEquals("门户测试译文", translated, "译文必须收敛");
        }
    }
}
