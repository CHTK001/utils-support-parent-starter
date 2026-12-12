package com.chua.deeplearning.support.langchain4j;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentDefinition;
import com.chua.common.support.ai.agent.AgentFlow;
import com.chua.common.support.ai.agent.AgentMode;
import com.chua.common.support.ai.agent.AgentResponse;
import com.chua.common.support.ai.agent.AgentStreamEvent;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@link AgentFlow} 的真实模型链路测试（Agnes OpenAI 兼容端点）。
 *
 * <p>两种上下文策略各一条：SHARED 证明主 Agent 的统筹上下文与前段输出真的进了后段的
 * 请求；ISOLATED 证明成员只回放自己的历史。断言以「真实收到的提示词」为主，模型措辞
 * 与是否为空不参与判定（最终正文只要求非空）。凭据取自 {@code AGNES_TEST_KEY}，
 * 缺失时自动跳过，不伪造数据。</p>
 *
 * @author CH
 */
class AgentFlowLiveTest {

    /** 凭据环境变量。 */
    private static final String ENV_KEY = "AGNES_TEST_KEY";

    /** 端点环境变量。 */
    private static final String ENV_BASE = "AGNES_TEST_BASE_URL";

    /** 模型环境变量。 */
    private static final String ENV_MODEL = "AGNES_TEST_MODEL";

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
            skipReason = ENV_KEY + " is not set; the AgentFlow real-link test is skipped";
            return;
        }
        baseUrl = env(ENV_BASE, "https://api.agnes-ai.cn/v1");
        model = env(ENV_MODEL, "agnes-3.0-flash");
        try {
            String probe = new Recording(real()).chatSync("只回复 OK");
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
     * SHARED：主指令、总体目标与前段输出进入后段真实请求。
     */
    @Test
    void sharedFlowFeedsMasterContextIntoRealRequests() {
        Recording first = new Recording(real());
        Recording second = new Recording(real());
        try (AgentFlow flow = AgentFlow.create()
                .master("保持整体目标与已完成步骤一致")
                .agent(definition("first", "原样转述收到的任务", first))
                .agent(definition("second", "原样转述收到的任务", second))) {

            AgentResponse response = flow.run("AGNES-FLOW");

            assertNotNull(response, "必须返回结果");
            assertNotNull(response.getOutput(), "最终正文不能为 null");
            assertEquals(2, flow.transcript().size(), "两段各记录一条");
            assertEquals("SHARED", response.getMetadata().get("flow.contextMode"));

            String firstPrompt = first.prompts.get(0);
            String secondPrompt = second.prompts.get(0);
            assertTrue(firstPrompt.contains("[统筹上下文]"), "第一段必须有统筹上下文");
            assertTrue(firstPrompt.contains("总体目标: AGNES-FLOW"), "必须注入总体目标: " + firstPrompt);
            assertTrue(firstPrompt.contains("保持整体目标与已完成步骤一致"), "必须注入主指令");
            assertTrue(secondPrompt.contains("1. first:"), "第二段必须看到第一段步骤: " + secondPrompt);
            assertFalse(response.getOutput().isBlank(), "真实模型必须返回非空正文");
        }
    }

    /**
     * ISOLATED：成员不注入主指令与总体目标，跨轮只回放自己的历史。
     */
    @Test
    void isolatedFlowKeepsRealRequestsApart() {
        Recording first = new Recording(real());
        Recording second = new Recording(real());
        try (AgentFlow flow = AgentFlow.create()
                .contextMode(AgentFlow.ContextMode.ISOLATED)
                .master("这条主指令不应出现在独立上下文")
                .agent(definition("first", "只回复收到内容的前三个字符", first))
                .agent(definition("second", "只回复收到内容的前三个字符", second))
                .mode(AgentMode.FAN_OUT)) {

            flow.run("ISO-ONE");
            assertNotNull(first.prompts.get(0), "第一段必须真实调用");
            for (String prompt : List.of(first.prompts.get(0), second.prompts.get(0))) {
                assertFalse(prompt.contains("统筹上下文"), "独立上下文不得注入统筹块: " + prompt);
                assertFalse(prompt.contains("不应出现在独立上下文"), "独立上下文不得注入主指令: " + prompt);
                assertFalse(prompt.contains("总体目标"), "独立上下文不得注入总体目标: " + prompt);
                assertTrue(prompt.contains("ISO-ONE"), "必须收到本轮任务: " + prompt);
            }

            flow.run("ISO-TWO");
            String firstSecond = first.prompts.get(1);
            String secondSecond = second.prompts.get(1);
            assertTrue(firstSecond.contains("[历史对话]"), "必须回放自己的历史: " + firstSecond);
            assertTrue(firstSecond.contains("用户: ISO-ONE"), "必须回放自己的上一轮任务: " + firstSecond);
            assertFalse(firstSecond.contains("[统筹上下文]"), "独立上下文不得注入统筹块: " + firstSecond);
            assertTrue(secondSecond.contains("用户: ISO-ONE"), "第二段同样只回放自己的历史");
        }
    }

    /**
     * 完整 Agent 成员：真实 langchain4j 子 Agent 以 chat 模式接入共享上下文。
     */
    @Test
    void realSubAgentParticipatesInChatMode() {
        Recording second = new Recording(real());
        try (AgentFlow flow = AgentFlow.create()
                .master("保持整体目标一致")
                .agent(definition("worker", "原样转述收到的任务"), AgentFlowLiveTest::newWorker)
                .agent(definition("second", "原样转述收到的任务", second))) {

            AgentResponse response = flow.run("AGENT-LIVE");

            assertNotNull(response, "必须返回结果");
            assertEquals(2, flow.transcript().size(), "Agent 成员也必须记录一条");
            assertEquals("worker", flow.transcript().get(0).agentId());
            String workerOutput = flow.transcript().get(0).output();
            assertNotNull(workerOutput, "Agent 成员输出不能为 null");
            assertTrue(second.prompts.get(0).contains("1. worker:"),
                    "后段必须看到 Agent 成员步骤: " + second.prompts.get(0));
            if (!workerOutput.isBlank()) {
                assertTrue(second.prompts.get(0).contains(workerOutput),
                        "后段必须看到 Agent 成员真实输出: " + second.prompts.get(0));
            }
            assertFalse(response.getOutput().isBlank(), "最终正文不能为空");
        }
    }

    /**
     * 监督者改写真实任务：每次成员调用前多一次模型请求，成员执行改写结果。
     */
    @Test
    void supervisorRewritesRealTasks() {
        Recording worker = new Recording(real());
        Recording supervisor = new Recording(real());
        try (AgentFlow flow = AgentFlow.create()
                .master("保持整体目标一致")
                .supervisor(supervisor)
                .agent(definition("worker", "原样转述收到的任务", worker))) {

            AgentResponse response = flow.run("SUP-GOAL");

            assertNotNull(response, "必须返回结果");
            assertEquals(1, supervisor.prompts.size(), "每个成员调用前改写一次");
            String planPrompt = supervisor.prompts.get(0);
            assertTrue(planPrompt.contains("总体目标: SUP-GOAL"), "改写必须看到总体目标: " + planPrompt);
            assertTrue(planPrompt.contains("当前成员: worker"), "改写必须知道当前成员: " + planPrompt);
            assertEquals(1, flow.transcript().size(), "成员调用仍记录一条");
            assertFalse(response.getOutput().isBlank(), "成员必须返回正文");
        }
    }

    /**
     * 跨实现（langchain4j + AgentScope）的完整 Agent 成员共享整体上下文。
     */
    @Test
    void crossImplementationAgentsShareOverallContext() {
        List<RecordingAgent> workers = new CopyOnWriteArrayList<>();
        List<RecordingAgent> critics = new CopyOnWriteArrayList<>();
        try (AgentFlow flow = AgentFlow.create()
                .master("保持整体目标一致")
                .agent(definition("worker", "原样转述收到的任务"),
                        () -> record(newWorker(), workers))
                .agent(definition("critic", "点评收到的内容"),
                        () -> record(newAgentScopeAgent("critic", "点评收到的内容"), critics))) {

            AgentResponse response = flow.run("CROSS-GOAL");

            assertNotNull(response, "必须返回结果");
            assertEquals(2, flow.transcript().size(), "两个 Agent 成员各记录一条");
            assertEquals(List.of("worker", "critic"),
                    flow.transcript().stream().map(AgentFlow.FlowTurn::agentId).toList());
            assertTrue(workers.get(0).inputs.get(0).contains("总体目标: CROSS-GOAL"),
                    "第一段必须收到整体上下文: " + workers.get(0).inputs.get(0));
            assertTrue(critics.get(0).inputs.get(0).contains("1. worker:"),
                    "第二段（AgentScope）必须看到第一段输出: " + critics.get(0).inputs.get(0));
            assertTrue(critics.get(0).inputs.get(0).contains("保持整体目标一致"),
                    "第二段必须看到主 Agent 指令");
            assertFalse(response.getOutput().isBlank(), "最终正文不能为空");
        }
    }

    /**
     * 同会话第二轮：主 Agent 统筹的上下文把第一轮真实输出带进第二次请求。
     */
    @Test
    void sameFlowSecondRunSeesMasterSession() {
        Recording worker = new Recording(real());
        try (AgentFlow flow = AgentFlow.create()
                .master("保持整体目标一致")
                .agent(definition("worker", "原样转述收到的任务", worker))) {

            flow.run("SESSION-A");
            flow.run("SESSION-B");

            assertEquals(2, worker.prompts.size(), "同一会话两轮各调一次");
            String secondPrompt = worker.prompts.get(1);
            assertTrue(secondPrompt.contains("总体目标: SESSION-B"), "目标属于当前轮: " + secondPrompt);
            assertTrue(secondPrompt.contains("1. worker:"),
                    "第二轮必须看到第一轮的真实步骤: " + secondPrompt);
        }
    }

    /**
     * 不同会话（两个 AgentFlow 实例）复用同一真实客户端，也不得泄漏上下文。
     */
    @Test
    void separateFlowsKeepRealRequestsSeparate() {
        Recording shared = new Recording(real());
        AgentDefinition member = definition("worker", "原样转述收到的任务", shared);
        try (AgentFlow first = AgentFlow.create().master("M-A").agent(member)) {
            first.run("FLOW-A");
        }
        try (AgentFlow second = AgentFlow.create().master("M-B").agent(member)) {
            second.run("FLOW-B");
            assertEquals(1, second.transcript().size(), "新会话必须从零开始");
        }

        assertEquals(2, shared.prompts.size());
        String secondPrompt = shared.prompts.get(1);
        assertTrue(secondPrompt.contains("总体目标: FLOW-B"), "第二个会话看到自己的目标: " + secondPrompt);
        assertFalse(secondPrompt.contains("FLOW-A"), "不同会话不得泄漏上下文: " + secondPrompt);
        assertFalse(secondPrompt.contains("# 已完成步骤"), "新会话不应带历史步骤: " + secondPrompt);
    }

    /* ---------------- fixtures ---------------- */

    /**
     * 记录真实输入并委托真实 Agent 的装饰器。
     *
     * @param delegate 真实 Agent
     * @param sink     收集器
     * @return 装饰后的 Agent
     */
    private static Agent record(Agent delegate, List<RecordingAgent> sink) {
        RecordingAgent agent = new RecordingAgent(delegate);
        sink.add(agent);
        return agent;
    }

    /**
     * 新建 AgentScope 子 Agent。
     *
     * @param id          标识
     * @param instruction 指令
     * @return Agent
     */
    private static Agent newAgentScopeAgent(String id, String instruction) {
        return Agent.create("agentscope")
                .chatClient(real())
                .definition(AgentDefinition.builder()
                        .id(id).name(id).description(id).instruction(instruction).build());
    }

    /**
     * 新建一个真实 langchain4j 子 Agent（每轮新建，避免单活回合冲突）。
     *
     * @return Agent
     */
    private static Agent newWorker() {
        LangChain4jAgent agent = (LangChain4jAgent) Agent.create("langchain4j");
        agent.chatModel(new RetryingChatModel(new TestChatModel(baseUrl, model, key)));
        agent.definition(AgentDefinition.builder()
                .id("worker").name("worker").description("worker")
                .instruction("原样转述收到的任务").build());
        return agent;
    }

    /**
     * 429 限流重试：只重试限流，其它失败原样抛出。
     */
    private static final class RetryingChatModel implements dev.langchain4j.model.chat.ChatModel {
        private final dev.langchain4j.model.chat.ChatModel delegate;

        private RetryingChatModel(dev.langchain4j.model.chat.ChatModel delegate) {
            this.delegate = delegate;
        }

        @Override
        public dev.langchain4j.model.chat.response.ChatResponse doChat(
                dev.langchain4j.model.chat.request.ChatRequest request) {
            return retryQuota(() -> delegate.doChat(request));
        }
    }

    /**
     * 对限流（429）做有界重试；其它异常立即抛出。
     *
     * @param call 调用
     * @param <T>  返回值
     * @return 调用结果
     */
    private static <T> T retryQuota(java.util.function.Supplier<T> call) {
        RuntimeException last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                return call.get();
            } catch (RuntimeException error) {
                last = error;
                if (!rateLimited(error)) {
                    throw error;
                }
                try {
                    Thread.sleep(3000L * (attempt + 1));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw error;
                }
            }
        }
        throw last;
    }

    /**
     * 判断异常链里是否有 429。
     *
     * @param error 异常
     * @return 命中限流时为 true
     */
    private static boolean rateLimited(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current.getMessage() != null && current.getMessage().contains("429")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 真实 OpenAI 兼容客户端。
     *
     * @return ChatClient
     */
    private static ChatClient real() {
        Map<String, String> extra = new LinkedHashMap<>();
        return ChatClient.create(ChatClientSetting.builder()
                .provider("openai").model(model).baseUrl(baseUrl)
                .appKey(key).extraHeaders(extra).build());
    }

    /**
     * 构造成员定义（不含客户端，用于完整 Agent 成员）。
     *
     * @param id          标识
     * @param instruction 指令
     * @return 定义
     */
    private static AgentDefinition definition(String id, String instruction) {
        return AgentDefinition.builder().id(id).name(id).description(id).instruction(instruction).build();
    }

    /**
     * 构造成员定义。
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
     * 记录真实输入并委托真实 Agent 的装饰器：只用于观测，不改变执行语义。
     */
    private static final class RecordingAgent implements Agent {
        private final Agent delegate;
        private final List<String> inputs = new CopyOnWriteArrayList<>();

        private RecordingAgent(Agent delegate) {
            this.delegate = delegate;
        }

        @Override
        public AgentDefinition getDefinition() {
            return delegate.getDefinition();
        }

        @Override
        public Agent mode(AgentMode value) {
            delegate.mode(value);
            return this;
        }

        @Override
        public Set<String> supportedFeatures() {
            return delegate.supportedFeatures();
        }

        @Override
        public AgentResponse run(String input) {
            inputs.add(input == null ? "" : input);
            return delegate.run(input);
        }

        @Override
        public Flux<AgentStreamEvent> runStream(String input) {
            inputs.add(input == null ? "" : input);
            return delegate.runStream(input);
        }

        @Override
        public void close() {
            delegate.close();
        }
    }

    /**
     * 记录真实请求的装饰器；不改变上游行为（流式默认回落同步）。
     */
    private static final class Recording implements ChatClient {
        private final ChatClient delegate;
        private final List<String> prompts = new CopyOnWriteArrayList<>();

        private Recording(ChatClient delegate) {
            this.delegate = delegate;
        }

        @Override
        public String chatSync(String prompt) {
            prompts.add(prompt == null ? "" : prompt);
            return retryQuota(() -> delegate.chatSync(prompt));
        }

        @Override
        public ChatClientSetting getSetting() {
            return delegate.getSetting();
        }

        @Override
        public String getModel() {
            return delegate.getModel();
        }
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
