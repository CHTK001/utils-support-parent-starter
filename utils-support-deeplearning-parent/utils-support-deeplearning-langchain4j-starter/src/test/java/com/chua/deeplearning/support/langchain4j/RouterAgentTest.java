package com.chua.deeplearning.support.langchain4j;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentDefinition;
import com.chua.common.support.ai.agent.AgentResponse;
import com.chua.common.support.ai.agent.RouterAgent;
import com.chua.common.support.ai.chat.AgentBackedChatClient;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import com.chua.common.support.ai.chat.ChatResponse;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@link RouterAgent}（确定性流水线主从）的多 Agent 门户测试。
 *
 * <p>两类组合，均走真实 Agnes 链路：① 同一实现（两个 langchain4j 子 Agent）；
 * ② 跨实现（langchain4j + AgentScope）；③ 三段链（l4j → agentscope → l4j）。每个
 * 子 Agent 经 {@link AgentBackedChatClient} 暴露成 ChatClient，{@code RouterAgent}
 * 按注册顺序串行执行。</p>
 *
 * <p>断言取**结构口径**而不是模型措辞：记录每个子 Agent 实际收到的输入，断言
 * 「后一段收到的输入 == 前一段产出的输出」——这正是 PIPELINE 串联的业务结论，
 * 与模型返回什么文字无关（模型偶尔返回空也不影响判定）。凭据取自
 * {@code AGNES_TEST_KEY}，缺失时自动跳过。</p>
 *
 * @author CH
 */
class RouterAgentTest {

    /** 凭据环境变量。 */
    private static final String ENV_KEY = "AGNES_TEST_KEY";

    /** 子 Agent 指令（只做回声，便于观察串联）。 */
    private static final String ECHO = "原样返回收到的内容，不要解释";

    /** 端点。 */
    private static String baseUrl;

    /** 模型。 */
    private static String model;

    /** 凭据。 */
    private static String key;

    /** 无法跑真实链路的原因；非空时由 @BeforeEach 逐个跳过用例。 */
    private static String skipReason;

    /**
     * 读取凭据并确认端点可达；失败只记录原因，不在这里中止整类，
     * 否则 JUnit 会把整类报成 0 个用例。
     */
    @BeforeAll
    static void prepareRealLink() {
        key = System.getenv(ENV_KEY);
        if (key == null || key.isBlank()) {
            skipReason = ENV_KEY + " is not set; the RouterAgent real-link test is skipped";
            return;
        }
        baseUrl = env("AGNES_TEST_BASE_URL", "https://api.agnes-ai.cn/v1");
        model = env("AGNES_TEST_MODEL", "agnes-3.0-flash");
        try {
            String probe = new TestChatModel(baseUrl, model, key).chat("只回复 OK");
            if (probe == null || probe.isBlank()) {
                skipReason = "upstream returned no text; skipping";
            }
        } catch (RuntimeException error) {
            skipReason = "upstream unavailable, skipping: " + error.getMessage();
        }
    }

    /**
     * 每个用例前检查上游可用性，保证跳过被计入 skipped 而不是让整类消失。
     */
    @BeforeEach
    void requireUpstream() {
        assumeTrue(skipReason == null, skipReason);
    }

    /**
     * 同实现：两个 langchain4j 子 Agent 串行。
     */
    @Test
    void routerAgentChainsSameImplementation() {
        AtomicInteger first = new AtomicInteger();
        AtomicInteger second = new AtomicInteger();
        List<String> firstInputs = new CopyOnWriteArrayList<>();
        List<String> secondInputs = new CopyOnWriteArrayList<>();
        try (RouterAgent router = RouterAgent.create()
                .agent(definition("first", counting(
                        new AgentBackedChatClient(() -> newL4jAgent("first", ECHO), "first"), first, firstInputs)))
                .agent(definition("second", counting(
                        new AgentBackedChatClient(() -> newL4jAgent("second", ECHO), "second"), second, secondInputs)))) {
            assertChained(router.run("ROUTER-SAME"), first, second, firstInputs, secondInputs);
        }
    }

    /**
     * 跨实现：langchain4j 子 Agent 后接 AgentScope 子 Agent。
     */
    @Test
    void routerAgentChainsMixedImplementations() {
        AtomicInteger first = new AtomicInteger();
        AtomicInteger second = new AtomicInteger();
        List<String> firstInputs = new CopyOnWriteArrayList<>();
        List<String> secondInputs = new CopyOnWriteArrayList<>();
        try (RouterAgent router = RouterAgent.create()
                .agent(definition("first", counting(
                        new AgentBackedChatClient(() -> newL4jAgent("first", ECHO), "first"), first, firstInputs)))
                .agent(definition("second", counting(
                        new AgentBackedChatClient(() -> newAgentScopeAgent("second", ECHO), "second"), second, secondInputs)))) {
            assertChained(router.run("ROUTER-MIXED"), first, second, firstInputs, secondInputs);
        }
    }

    /**
     * 多 Agent：三段链（l4j → agentscope → l4j），连续交接两跳。
     */
    @Test
    void routerAgentChainsThreeMixedAgents() {
        AtomicInteger first = new AtomicInteger();
        AtomicInteger second = new AtomicInteger();
        AtomicInteger third = new AtomicInteger();
        List<String> firstInputs = new CopyOnWriteArrayList<>();
        List<String> secondInputs = new CopyOnWriteArrayList<>();
        List<String> thirdInputs = new CopyOnWriteArrayList<>();
        try (RouterAgent router = RouterAgent.create()
                .agent(definition("first", counting(
                        new AgentBackedChatClient(() -> newL4jAgent("first", ECHO), "first"), first, firstInputs)))
                .agent(definition("second", counting(
                        new AgentBackedChatClient(() -> newAgentScopeAgent("second", ECHO), "second"), second, secondInputs)))
                .agent(definition("third", counting(
                        new AgentBackedChatClient(() -> newL4jAgent("third", ECHO), "third"), third, thirdInputs)))) {
            AgentResponse response = router.run("ROUTER-THREE");
            assertNotNull(response, "三段链必须返回结果");
            assertEquals(1, first.get(), "第一段必须执行一次");
            assertEquals(1, second.get(), "第二段必须执行一次");
            assertEquals(1, third.get(), "第三段必须执行一次");
            List<Object> outputs = outputsOf(response);
            assertEquals(3, outputs.size(), "三段都要有输出位: " + outputs);
            assertEquals(String.valueOf(outputs.get(0)), secondInputs.get(0),
                    "第二段输入必须等于第一段输出: " + outputs);
            assertEquals(String.valueOf(outputs.get(1)), thirdInputs.get(0),
                    "第三段输入必须等于第二段输出: " + outputs);
        }
    }

    /* ---------------- assertions ---------------- */

    /**
     * 断言两段流水线：各执行一次，后段输入等于前段输出。
     *
     * @param response     聚合结果
     * @param first        第一段计数
     * @param second       第二段计数
     * @param firstInputs  第一段收到的输入
     * @param secondInputs 第二段收到的输入
     */
    private static void assertChained(AgentResponse response, AtomicInteger first, AtomicInteger second,
                                      List<String> firstInputs, List<String> secondInputs) {
        assertNotNull(response, "RouterAgent 必须返回结果");
        assertEquals(1, first.get(), "第一段子 Agent 必须执行一次");
        assertEquals(1, second.get(), "第二段子 Agent 必须执行一次");
        assertEquals(1, firstInputs.size(), "第一段只应收到一次输入: " + firstInputs);
        assertEquals(1, secondInputs.size(), "第二段只应收到一次输入: " + secondInputs);
        List<Object> outputs = outputsOf(response);
        assertEquals(2, outputs.size(), "两段都要有输出位: " + outputs);
        assertEquals(String.valueOf(outputs.get(0)), secondInputs.get(0),
                "PIPELINE 必须把第一段输出原样作为第二段输入: " + outputs);
    }

    /**
     * 取聚合元信息里的子输出。
     *
     * @param response 聚合结果
     * @return 子输出列表
     */
    @SuppressWarnings("unchecked")
    private static List<Object> outputsOf(AgentResponse response) {
        Object outputs = response.getMetadata() == null ? null
                : response.getMetadata().get("orchestration.outputs");
        assertTrue(outputs instanceof List<?>, "必须带聚合子输出: " + response.getMetadata());
        return (List<Object>) outputs;
    }

    /* ---------------- fixtures ---------------- */

    /**
     * 子 Agent 定义（携带专属客户端）。
     *
     * @param id    标识
     * @param client 客户端
     * @return 定义
     */
    private static AgentDefinition definition(String id, ChatClient client) {
        return AgentDefinition.builder()
                .id(id).name(id).description(id).instruction(ECHO).chatClient(client).build();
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
     * 计数 + 记录输入的装饰器。
     *
     * @param delegate 被装饰客户端
     * @param counter  调用计数
     * @param inputs   收到的输入
     * @return 装饰后的客户端
     */
    private static ChatClient counting(ChatClient delegate, AtomicInteger counter, List<String> inputs) {
        return new ChatClient() {
            @Override
            public String chatSync(String prompt) {
                counter.incrementAndGet();
                inputs.add(prompt == null ? "" : prompt);
                return delegate.chatSync(prompt);
            }

            @Override
            public void chat(String prompt, Consumer<ChatResponse> consumer,
                             Runnable onComplete, Consumer<Throwable> onError) {
                counter.incrementAndGet();
                inputs.add(prompt == null ? "" : prompt);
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
