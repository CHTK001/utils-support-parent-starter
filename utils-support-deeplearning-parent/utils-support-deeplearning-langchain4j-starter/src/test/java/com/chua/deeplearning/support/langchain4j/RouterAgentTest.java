package com.chua.deeplearning.support.langchain4j;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentDefinition;
import com.chua.common.support.ai.agent.AgentResponse;
import com.chua.common.support.ai.agent.RouterAgent;
import com.chua.common.support.ai.chat.AgentBackedChatClient;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@link RouterAgent}（确定性流水线主从）的多 Agent 门户测试。
 *
 * <p>两类组合，均走真实 Agnes 链路：① 同一实现（两个 langchain4j 子 Agent）；
 * ② 跨实现（langchain4j + AgentScope 各一个）。每个子 Agent 经
 * {@link AgentBackedChatClient} 暴露成 ChatClient，{@code RouterAgent} 按注册顺序
 * 串行执行、前一段输出作为后一段输入。凭据取自 {@code AGNES_TEST_KEY}，缺失跳过。</p>
 *
 * <p>断言取编排结构：两个子 Agent 各执行一次、聚合元信息里两段输出非空且不同
 * （证明前段真的传给了后段），不断言模型措辞。</p>
 *
 * @author CH
 */
class RouterAgentTest {

    /** 凭据环境变量。 */
    private static final String ENV_KEY = "AGNES_TEST_KEY";

    /** 端点。 */
    private static String baseUrl;

    /** 模型。 */
    private static String model;

    /** 凭据。 */
    private static String key;

    /**
     * 读取真实链路凭据并确认端点可达。
     */
    @BeforeAll
    static void prepareRealLink() {
        key = System.getenv(ENV_KEY);
        assumeTrue(key != null && !key.isBlank(),
                ENV_KEY + " is not set; the RouterAgent real-link test is skipped");
        baseUrl = env("AGNES_TEST_BASE_URL", "https://api.agnes-ai.cn/v1");
        model = env("AGNES_TEST_MODEL", "agnes-3.0-flash");
        String probe = new TestChatModel(baseUrl, model, key).chat("只回复 OK");
        assumeTrue(probe != null && !probe.isBlank(), "upstream returned no text; skipping");
    }

    /**
     * 同实现：两个 langchain4j 子 Agent 串行。
     */
    @Test
    void routerAgentChainsSameImplementation() {
        AtomicInteger first = new AtomicInteger();
        AtomicInteger second = new AtomicInteger();
        try (RouterAgent router = RouterAgent.create()
                .agent(definition("first", "原样转述收到的内容",
                        counting(new AgentBackedChatClient(() -> newL4jAgent("first", "原样转述收到的内容"), "first"), first)))
                .agent(definition("second", "原样转述收到的内容",
                        counting(new AgentBackedChatClient(() -> newL4jAgent("second", "原样转述收到的内容"), "second"), second)))) {
            assertChained(router.run("ROUTER-SAME"), first, second);
        }
    }

    /**
     * 跨实现：langchain4j 子 Agent 后接 AgentScope 子 Agent。
     */
    @Test
    void routerAgentChainsMixedImplementations() {
        AtomicInteger first = new AtomicInteger();
        AtomicInteger second = new AtomicInteger();
        try (RouterAgent router = RouterAgent.create()
                .agent(definition("first", "原样转述收到的内容",
                        counting(new AgentBackedChatClient(() -> newL4jAgent("first", "原样转述收到的内容"), "first"), first)))
                .agent(definition("second", "原样转述收到的内容",
                        counting(new AgentBackedChatClient(() -> newAgentScopeAgent("second", "原样转述收到的内容"), "second"), second)))) {
            assertChained(router.run("ROUTER-MIXED"), first, second);
        }
    }

    /* ---------------- assertions ---------------- */

    /**
     * 断言流水线结构：两段各执行一次、两段输出非空且不同。
     *
     * @param response 聚合结果
     * @param first    第一段计数
     * @param second   第二段计数
     */
    @SuppressWarnings("unchecked")
    private static void assertChained(AgentResponse response, AtomicInteger first, AtomicInteger second) {
        assertNotNull(response, "RouterAgent 必须返回结果");
        assertEquals(1, first.get(), "第一段子 Agent 必须执行一次");
        assertEquals(1, second.get(), "第二段子 Agent 必须执行一次");
        Object outputs = response.getMetadata() == null ? null
                : response.getMetadata().get("orchestration.outputs");
        assertTrue(outputs instanceof List<?>, "必须带聚合子输出: " + response.getMetadata());
        List<Object> list = (List<Object>) outputs;
        assertEquals(2, list.size(), "两段都要有输出: " + list);
        for (Object value : list) {
            assertTrue(value != null && !String.valueOf(value).isBlank(),
                    "子输出不能为空: " + list);
        }
        assertTrue(!String.valueOf(list.get(0)).equals(String.valueOf(list.get(1))),
                "两段输出应不同（证明前段输出真的作为后段输入）: " + list);
        assertTrue(response.getOutput() != null && !response.getOutput().isBlank(),
                "最终正文不能为空");
    }

    /* ---------------- fixtures ---------------- */

    /**
     * 子 Agent 定义（携带专属客户端）。
     *
     * @param id          标识
     * @param instruction 指令
     * @param client      客户端
     * @return 定义
     */
    private static AgentDefinition definition(String id, String instruction, ChatClient client) {
        return AgentDefinition.builder()
                .id(id).name(id).description(id).instruction(instruction).chatClient(client).build();
    }

    /**
     * 新建 langchain4j 子 Agent（真实模型）。
     *
     * @param id          标识
     * @param instruction 指令
     * @return Agent
     */
    private static Agent newL4jAgent(String id, String instruction) {
        LangChain4jAgent agent = (LangChain4jAgent) Agent.create("langchain4j");
        agent.chatModel(new TestChatModel(baseUrl, model, key));
        agent.definition(AgentDefinition.builder()
                .id(id).name(id).description(id).instruction(instruction).build());
        return agent;
    }

    /**
     * 新建 AgentScope 子 Agent（真实模型）。
     *
     * @param id          标识
     * @param instruction 指令
     * @return Agent
     */
    private static Agent newAgentScopeAgent(String id, String instruction) {
        return Agent.create("agentscope")
                .chatClient(realClient())
                .definition(AgentDefinition.builder()
                        .id(id).name(id).description(id).instruction(instruction).build());
    }

    /**
     * 真实 OpenAI 兼容客户端。
     *
     * @return ChatClient
     */
    private static ChatClient realClient() {
        Map<String, String> extra = new LinkedHashMap<>();
        return ChatClient.create(ChatClientSetting.builder()
                .provider("openai").model(model).baseUrl(baseUrl)
                .appKey(key).extraHeaders(extra).build());
    }

    /**
     * 计数装饰器：记录子 Agent 被调用的次数。
     *
     * @param delegate 被装饰客户端
     * @param counter  计数
     * @return 装饰后的客户端
     */
    private static ChatClient counting(ChatClient delegate, AtomicInteger counter) {
        return new ChatClient() {
            @Override
            public String chatSync(String prompt) {
                counter.incrementAndGet();
                return delegate.chatSync(prompt);
            }

            @Override
            public void chat(String prompt, java.util.function.Consumer<com.chua.common.support.ai.chat.ChatResponse> consumer,
                             Runnable onComplete, java.util.function.Consumer<Throwable> onError) {
                counter.incrementAndGet();
                delegate.chat(prompt, consumer, onComplete, onError);
            }

            @Override
            public ChatClientSetting getSetting() {
                return delegate.getSetting();
            }

            @Override
            public String getModel() {
                return delegate.getModel();
            }
        };
    }

    /**
     * 读环境变量。
     *
     * @param name         变量名
     * @param defaultValue 缺省值
     * @return 值
     */
    private static String env(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }
}
