package com.chua.openai.support.portal;

import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatSyncResponse;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ChatClient} 门户真跑测试（落在 openai-starter 自身 classpath）。
 *
 * <p>只经门户入口验证：SPI 注册表、带参取用形态、未知 provider 显式不可用与
 * baseUrl 兜底、远端不可达必抛异常，以及经本地 HttpServer 桩的真实
 * HTTP 链路（非流式 chat/completions：正文/用量/完成原因收敛）。</p>
 *
 * <p><b>未实测</b>：真实上游（需要有效凭据与外网）、Responses 协议、流式 SSE、
 * 工具调用与图片/视频内嵌方法。</p>
 */
class ChatClientPortalTest {

    /** 桩返回的固定 chat/completions 响应。 */
    private static final String RESPONSE = """
            {
              "id": "chatcmpl-portal",
              "object": "chat.completion",
              "model": "gpt-4o-mini",
              "choices": [{
                "index": 0,
                "message": {"role": "assistant", "content": "门户测试回答"},
                "finish_reason": "stop"
              }],
              "usage": {"prompt_tokens": 11, "completion_tokens": 7, "total_tokens": 18}
            }
            """;

    /**
     * 门户必须注册的 provider 名（运行时装配 openai-starter 后的真实注册表）。
     */
    private static final Set<String> EXPECTED = Set.of(
            "CHATGPT", "CUSTOM", "DOTS", "EAC", "GITHUB", "GITEE", "GROQ", "INCEPTIONLABS",
            "KILO", "MERCURY", "OPENAI", "OPENAI-ACCESS-TOKEN", "OPENAI-RESPONSE",
            "OPENAI-RESPONSES", "OPENCODE", "POLLINATIONS", "PTERO", "QIANFAN",
            "SENSETIME", "SENSENOVA", "SILICONFLOW");

    /**
     * 注册表必须完整包含本模块 21 个别名、名称非空，且每个名字都映射到实现类
     * （common-starter 自带 memory/transfer 等实现，注册表总数大于别名数属预期）。
     */
    @Test
    void spiCatalogRegistersEveryChatProvider() {
        ServiceProvider<ChatClient> provider = ServiceProvider.of(ChatClient.class);
        Set<String> names = provider.getExtensions();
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
     * 本模块实现都依赖 {@code ChatClientSetting}：{@code getExtension} 恒为 null 是设计，
     * 正确入口是 {@code getNewExtension(name, setting)}；common 自带实现
     * （memory 无参、transfer 需双参等）只须断言「至少一种形态可取」，不强制其构造形态。
     */
    @Test
    void everyProviderIsInstantiableThroughConstructorArgs() {
        ServiceProvider<ChatClient> provider = ServiceProvider.of(ChatClient.class);
        for (String name : provider.getExtensions()) {
            if (EXPECTED.contains(name)) {
                assertNull(provider.getExtension(name), "带参实现不得用无参 getExtension: " + name);
                ChatClient client = provider.getNewExtension(name,
                        com.chua.common.support.ai.chat.ChatClientSetting.builder()
                                .provider(name.toLowerCase()).appKey("portal-test-key").build());
                assertNotNull(client, "getNewExtension 必须能创建: " + name);
            } else {
                // common 自带实现构造形态不一（memory 无参、transfer 需双参等），
                // 只断言其在注册表中且能映射到实现类，不强制本模块的取用形态。
                assertNotNull(provider.listType().get(name), "缺少实现类映射: " + name);
            }
        }
    }

    /**
     * 未知 provider 必须显式返回 null；给了 baseUrl 才按 OpenAI 兼容协议兜底。
     */
    @Test
    void unknownProviderIsExplicitlyUnavailableUnlessBaseUrlGiven() {
        ServiceProvider<ChatClient> provider = ServiceProvider.of(ChatClient.class);
        assertNull(provider.getNewExtension("__no_such_provider__",
                com.chua.common.support.ai.chat.ChatClientSetting.builder()
                        .provider("__no_such_provider__").appKey("k").build()));
        assertNull(ChatClient.create("__no_such_provider__", "k"), "没给 baseUrl 不得回落");
        ChatClient fallback = ChatClient.create("__no_such_provider__", "k", "http://127.0.0.1:1");
        assertNotNull(fallback, "给了 baseUrl 必须按 OpenAI 兼容协议兜底");
        assertEquals("com.chua.openai.support.OpenAiChatClient", fallback.getClass().getName());
    }

    /**
     * 远端不可达必须抛异常，绝不能返回空回答冒充成功。
     */
    @Test
    void unreachableEndpointFailsExplicitly() {
        ChatClient client = ChatClient.create("openai", "k", "http://127.0.0.1:1");
        assertNotNull(client);
        assertThrows(RuntimeException.class, () -> client.chatSync("你好"));
    }

    /**
     * 真实 HTTP 链路：本地桩断言路径/请求体/认证头，正文与用量必须收敛为统一结论。
     */
    @Test
    void chatSyncOverStubServerConvergesContentAndUsage() throws Exception {
        try (OpenAiPortalStubServer stub = new OpenAiPortalStubServer()
                .on("/v1/chat/completions", RESPONSE)) {
            String baseUrl = stub.start();
            ChatClient client = ChatClient.create(
                    com.chua.common.support.ai.chat.ChatClientSetting.builder()
                            .provider("openai").appKey("portal-test-key").baseUrl(baseUrl).build());
            assertNotNull(client);
            ChatSyncResponse response = client.chatSyncWithResponse("你好，门户测试");
            assertEquals("/v1/chat/completions", stub.firstPath());
            assertEquals("Bearer portal-test-key", stub.firstAuth());
            assertTrue(stub.allBodies().contains("\"messages\""), "请求体必须含 messages: " + stub.allBodies());
            assertEquals("门户测试回答", response.text(), "正文必须收敛");
            assertEquals(18, response.usage().getTotalTokens(), "usage 总 tokens");
            assertEquals("stop", response.usage().getFinishReason(), "完成原因");
        }
    }
}
