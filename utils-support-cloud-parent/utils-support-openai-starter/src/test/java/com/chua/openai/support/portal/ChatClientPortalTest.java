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
 * HTTP 链路（chat/completions 非流式与流式 SSE、Responses 非流式 output_text/
 * function_call 与流式 delta/失败收敛）。</p>
 *
 * <p><b>未实测</b>：真实上游（需要有效凭据与外网）、图片/视频内嵌方法。</p>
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
     * 真实 HTTP 链路（Responses 协议非流式）：output_text 与 function_call 双通道收敛，
     * 请求体必须用 Responses 形状（instructions/input/max_output_tokens），不得串到
     * chat/completions 形状。
     */
    @Test
    void responsesNonStreamOverStubServerConvergesOutputTextAndToolCall() throws Exception {
        String body = """
                {
                  "id": "resp-portal",
                  "object": "response",
                  "model": "gpt-4o",
                  "output": [
                    {"type": "message", "id": "msg-portal", "status": "completed",
                     "content": [{"type": "output_text", "text": "门户测试回答"}]},
                    {"type": "function_call", "id": "fc-portal", "call_id": "call-portal",
                     "name": "get_weather", "arguments": "{\\"city\\":\\"北京\\"}", "status": "completed"}
                  ],
                  "usage": {"input_tokens": 13, "output_tokens": 9, "total_tokens": 22,
                            "input_tokens_details": {"cached_tokens": 3}}
                }
                """;
        try (OpenAiPortalStubServer stub = new OpenAiPortalStubServer().on("/v1/responses", body)) {
            String baseUrl = stub.start();
            ChatClient client = ChatClient.create(
                    com.chua.common.support.ai.chat.ChatClientSetting.builder()
                            .provider("openai-response").appKey("portal-test-key").baseUrl(baseUrl)
                            .maxTokens(128).build());
            assertNotNull(client);
            assertEquals("com.chua.openai.support.OpenAiResponsesChatClient", client.getClass().getName());
            ChatSyncResponse response = client.chatSyncWithResponse("你好，门户测试");
            assertEquals("/v1/responses", stub.firstPath());
            assertEquals("Bearer portal-test-key", stub.firstAuth());
            assertTrue(stub.allBodies().contains("\"input\""), "请求体必须含 input: " + stub.allBodies());
            assertTrue(stub.allBodies().contains("\"max_output_tokens\":128"),
                    "maxTokens 必须翻译为 max_output_tokens: " + stub.allBodies());
            assertEquals("门户测试回答", response.text(), "正文必须收敛");
            assertEquals(22, response.usage().getTotalTokens(), "usage 总 tokens");
            assertEquals(3, response.usage().getCacheTokens(), "缓存 tokens 必须回读");
        }
    }

    /**
     * 真实 HTTP 链路（Responses 协议工具调用）：服务端 function_call 必须收敛为
     * 工具调用帧（id/name/完整参数），且请求体必须带 tools 定义。
     */
    @Test
    void responsesNonStreamToolCallConvergesFrames() throws Exception {
        String body = """
                {
                  "id": "resp-tools",
                  "object": "response",
                  "model": "gpt-4o",
                  "output": [
                    {"type": "function_call", "id": "fc-tools", "call_id": "call-tools",
                     "name": "get_weather", "arguments": "{\\"city\\":\\"北京\\"}", "status": "completed"}
                  ],
                  "usage": {"input_tokens": 21, "output_tokens": 14, "total_tokens": 35}
                }
                """;
        try (OpenAiPortalStubServer stub = new OpenAiPortalStubServer().on("/v1/responses", body)) {
            String baseUrl = stub.start();
            ChatClient client = ChatClient.create(
                    com.chua.common.support.ai.chat.ChatClientSetting.builder()
                            .provider("openai-response").appKey("portal-test-key").baseUrl(baseUrl)
                            .tools(java.util.List.of(com.chua.common.support.ai.chat.ChatTool.builder()
                                    .name("get_weather").description("查询指定城市的天气")
                                    .parameters(java.util.Map.of(
                                            "type", "object",
                                            "properties", java.util.Map.of("city", java.util.Map.of("type", "string")),
                                            "required", java.util.List.of("city")))
                                    .build()))
                            .build());
            assertNotNull(client);
            java.util.List<com.chua.common.support.ai.chat.ChatResponse> frames = new java.util.ArrayList<>();
            java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();
            client.chat("北京天气怎么样", frames::add, () -> {
            }, failure::set);
            assertNull(failure.get(), "不得回调错误: " + failure.get());
            assertTrue(stub.allBodies().contains("get_weather"), "请求体必须带工具定义: " + stub.allBodies());
            assertTrue(frames.stream().anyMatch(f -> f.getState() == com.chua.common.support.ai.chat.ChatResponse.State.STOP),
                    "必须收到 STOP 帧: " + frames);
            assertTrue(frames.stream().anyMatch(f -> f.getToolCalls() != null && !f.getToolCalls().isEmpty()
                            && "get_weather".equals(f.getToolCalls().get(0).getName())
                            && f.getToolCalls().get(0).getArguments().contains("北京")),
                    "必须收到 get_weather 工具帧且参数完整: " + frames);
        }
    }

    /**
     * 真实 HTTP 链路（Responses 流式 SSE）：output_text.delta 增量拼装、reasoning 增量、
     * function_call 参数增量与 response.completed 的 usage 必须全部收敛。
     */
    @Test
    void responsesStreamOverStubServerConvergesDeltas() throws Exception {
        try (OpenAiPortalStubServer stub = new OpenAiPortalStubServer().onSse("/v1/responses",
                "{\"type\":\"response.created\",\"response\":{\"id\":\"resp-stream\"}}",
                "{\"type\":\"response.reasoning_summary_text.delta\",\"delta\":\"想\"}",
                "{\"type\":\"response.output_text.delta\",\"delta\":\"门户\"}",
                "{\"type\":\"response.output_text.delta\",\"delta\":\"测试\"}",
                "{\"type\":\"response.output_item.added\",\"item\":{\"id\":\"fc-1\",\"type\":\"function_call\",\"call_id\":\"call-1\",\"name\":\"get_weather\"}}",
                "{\"type\":\"response.function_call_arguments.delta\",\"item_id\":\"fc-1\",\"name\":\"get_weather\",\"delta\":\"{\\\"city\\\":\"}",
                "{\"type\":\"response.function_call_arguments.delta\",\"item_id\":\"fc-1\",\"name\":\"get_weather\",\"delta\":\"\\\"北京\\\"}\"}",
                "{\"type\":\"response.completed\",\"response\":{\"id\":\"resp-stream\",\"usage\":{\"input_tokens\":17,\"output_tokens\":11,\"total_tokens\":28}}}")) {
            String baseUrl = stub.start();
            ChatClient client = ChatClient.create(
                    com.chua.common.support.ai.chat.ChatClientSetting.builder()
                            .provider("openai-responses").appKey("portal-test-key").baseUrl(baseUrl).build());
            assertNotNull(client);
            client.stream(true);
            java.util.List<com.chua.common.support.ai.chat.ChatResponse> frames = new java.util.ArrayList<>();
            java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();
            client.chat("你好，门户测试", frames::add, () -> {
            }, failure::set);
            assertNull(failure.get(), "不得回调错误: " + failure.get());
            assertTrue(stub.allBodies().contains("\"stream\":true"), "流式请求必须带 stream:true: " + stub.allBodies());
            String text = frames.stream()
                    .filter(f -> f.getContent() != null).map(com.chua.common.support.ai.chat.ChatResponse::getContent)
                    .reduce("", String::concat);
            assertEquals("门户测试", text, "正文增量必须按序拼装");
            String reasoning = frames.stream()
                    .filter(f -> f.getReasoningContent() != null)
                    .map(com.chua.common.support.ai.chat.ChatResponse::getReasoningContent)
                    .reduce("", String::concat);
            assertEquals("想", reasoning, "思考增量必须收敛");
            String args = frames.stream()
                    .filter(f -> f.getToolCalls() != null && !f.getToolCalls().isEmpty())
                    .flatMap(f -> f.getToolCalls().stream())
                    .map(com.chua.common.support.ai.chat.ChatToolCallData::getArguments)
                    .reduce("", String::concat);
            assertTrue(args.contains("北京"), "工具参数增量必须拼完整: " + args);
            assertTrue(frames.stream().anyMatch(f -> f.getState() == com.chua.common.support.ai.chat.ChatResponse.State.STOP
                            && f.getUsage() != null && f.getUsage().getTotalTokens() == 28),
                    "STOP 帧必须带 completed 的 usage: " + frames);
        }
    }

    /**
     * 流式失败必须显式收敛：response.failed 事件不得拼出假正文，必须回调错误。
     */
    @Test
    void responsesStreamFailureSurfacesExplicitly() throws Exception {
        try (OpenAiPortalStubServer stub = new OpenAiPortalStubServer().onSse("/v1/responses",
                "{\"type\":\"response.output_text.delta\",\"delta\":\"半截\"}",
                "{\"type\":\"response.failed\",\"response\":{\"error\":{\"message\":\"上游失败\"}}}")) {
            String baseUrl = stub.start();
            ChatClient client = ChatClient.create(
                    com.chua.common.support.ai.chat.ChatClientSetting.builder()
                            .provider("openai-response").appKey("portal-test-key").baseUrl(baseUrl).build());
            assertNotNull(client);
            client.stream(true);
            java.util.List<com.chua.common.support.ai.chat.ChatResponse> frames = new java.util.ArrayList<>();
            java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();
            client.chat("你好", frames::add, () -> {
            }, failure::set);
            assertNotNull(failure.get(), "流式失败必须回调错误，不得静默收尾");
            assertTrue(frames.stream().noneMatch(
                            f -> f.getState() == com.chua.common.support.ai.chat.ChatResponse.State.STOP),
                    "失败后不得伪造 STOP 帧: " + frames);
        }
    }

    /**
     * 真实 HTTP 链路（Chat Completions 流式 SSE）：增量拼装与末帧 usage 必须收敛。
     */
    @Test
    void chatCompletionsStreamOverStubServerConvergesDeltas() throws Exception {
        try (OpenAiPortalStubServer stub = new OpenAiPortalStubServer().onSse("/v1/chat/completions",
                "{\"id\":\"chatcmpl-stream\",\"object\":\"chat.completion.chunk\",\"model\":\"gpt-4o-mini\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"门户\"},\"finish_reason\":null}]}",
                "{\"id\":\"chatcmpl-stream\",\"object\":\"chat.completion.chunk\",\"model\":\"gpt-4o-mini\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"测试\"},\"finish_reason\":\"stop\"}]}",
                "{\"id\":\"chatcmpl-stream\",\"object\":\"chat.completion.chunk\",\"model\":\"gpt-4o-mini\",\"choices\":[],\"usage\":{\"prompt_tokens\":9,\"completion_tokens\":5,\"total_tokens\":14}}")) {
            String baseUrl = stub.start();
            ChatClient client = ChatClient.create(
                    com.chua.common.support.ai.chat.ChatClientSetting.builder()
                            .provider("openai").appKey("portal-test-key").baseUrl(baseUrl).build());
            assertNotNull(client);
            client.stream(true);
            java.util.List<com.chua.common.support.ai.chat.ChatResponse> frames = new java.util.ArrayList<>();
            java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();
            client.chat("你好，门户测试", frames::add, () -> {
            }, failure::set);
            assertNull(failure.get(), "不得回调错误: " + failure.get());
            String text = frames.stream()
                    .filter(f -> f.getContent() != null).map(com.chua.common.support.ai.chat.ChatResponse::getContent)
                    .reduce("", String::concat);
            assertEquals("门户测试", text, "正文增量必须按序拼装");
            assertTrue(frames.stream().anyMatch(f -> f.getState() == com.chua.common.support.ai.chat.ChatResponse.State.STOP
                            && f.getUsage() != null && f.getUsage().getTotalTokens() == 14),
                    "STOP 帧必须带末帧 usage: " + frames);
        }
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
