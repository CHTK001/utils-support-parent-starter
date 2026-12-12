package com.chua.common.support.ai.agent;

import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import com.chua.common.support.ai.chat.ChatResponse;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link AgentFlow} 的门户测试：只经 {@code run/runStream/transcript/reset} 等公共入口
 * 观测上下文策略与拓扑，不直接构造内部包装器。
 *
 * <p>用确定性假客户端记录每次真实收到的提示词，因此断言与模型措辞无关；真实模型的
 * 链路覆盖见 {@code AgentFlowLiveTest}。</p>
 *
 * @author CH
 */
class AgentFlowTest {

    /**
     * SHARED：主指令、总体目标与已完成步骤都注入到后续成员。
     */
    @Test
    void sharedInjectsMasterContextAndPriorOutputs() {
        RecordingClient first = new RecordingClient("a");
        RecordingClient second = new RecordingClient("b");
        try (AgentFlow flow = AgentFlow.create()
                .master("M-INS")
                .agent(definition("a", "A-INS", first))
                .agent(definition("b", "B-INS", second))) {

            AgentResponse response = flow.run("GOAL");

            assertEquals("b#1", response.getOutput(), "PIPELINE 最终输出应来自第二个成员");
            assertEquals("SHARED", response.getMetadata().get("flow.contextMode"));
            assertEquals(2, flow.transcript().size(), "两段各记录一条");
            assertEquals(List.of("a", "b"),
                    flow.transcript().stream().map(AgentFlow.FlowTurn::agentId).toList());

            String firstPrompt = first.prompts.get(0);
            assertTrue(firstPrompt.contains("[统筹上下文]"), "第一段也要有统筹上下文");
            assertTrue(firstPrompt.contains("M-INS"), "必须注入主 Agent 指令: " + firstPrompt);
            assertTrue(firstPrompt.contains("总体目标: GOAL"), "必须注入总体目标: " + firstPrompt);
            assertTrue(firstPrompt.contains("A-INS"), "必须注入本轮角色: " + firstPrompt);
            assertTrue(firstPrompt.contains("[本轮任务]\nGOAL"), "任务必须是原始输入: " + firstPrompt);

            String secondPrompt = second.prompts.get(0);
            assertTrue(secondPrompt.contains("M-INS"), "后续成员继续看到主指令");
            assertTrue(secondPrompt.contains("1. a: a#1"), "必须携带第一段输出: " + secondPrompt);
            assertTrue(secondPrompt.contains("[本轮任务]\na#1"), "PIPELINE 任务应为前段输出: " + secondPrompt);
        }
    }

    /**
     * ISOLATED：成员只能看到自己的任务与自己的历史，不共享其它成员的目标与输出。
     */
    @Test
    void isolatedKeepsPerAgentHistoryOnly() {
        RecordingClient first = new RecordingClient("a");
        RecordingClient second = new RecordingClient("b");
        try (AgentFlow flow = AgentFlow.create()
                .contextMode(AgentFlow.ContextMode.ISOLATED)
                .master("M-INS")
                .agent(definition("a", "A-INS", first))
                .agent(definition("b", "B-INS", second))
                .mode(AgentMode.FAN_OUT)) {

            flow.run("GOAL");

            for (String prompt : List.of(first.prompts.get(0), second.prompts.get(0))) {
                assertFalse(prompt.contains("统筹上下文"), "独立上下文不得注入统筹块: " + prompt);
                assertFalse(prompt.contains("M-INS"), "独立上下文不得注入主指令: " + prompt);
                assertFalse(prompt.contains("总体目标"), "独立上下文不得注入总体目标: " + prompt);
                assertTrue(prompt.contains("[本轮]\nGOAL"), "只保留本轮任务: " + prompt);
            }

            flow.run("NEXT");
            String firstSecond = first.prompts.get(1);
            String secondSecond = second.prompts.get(1);
            assertTrue(firstSecond.contains("用户: GOAL"), "必须回放自己的历史: " + firstSecond);
            assertTrue(firstSecond.contains("助手: a#1"), "必须回放自己的输出: " + firstSecond);
            assertFalse(firstSecond.contains("b#1"), "不能看到其它成员的输出: " + firstSecond);
            assertTrue(secondSecond.contains("助手: b#1"), "b 只回放自己的输出: " + secondSecond);
            assertFalse(secondSecond.contains("a#1"), "b 不能看到 a 的输出: " + secondSecond);
        }
    }

    /**
     * SHARED 上下文跨轮保留：第二次运行的第一段能看到上一轮的步骤。
     */
    @Test
    void sharedCarriesContextAcrossRuns() {
        RecordingClient first = new RecordingClient("a");
        RecordingClient second = new RecordingClient("b");
        try (AgentFlow flow = AgentFlow.create()
                .master("M-INS")
                .agent(definition("a", "A-INS", first))
                .agent(definition("b", "B-INS", second))) {

            flow.run("ONE");
            flow.run("TWO");

            String secondRunFirst = first.prompts.get(1);
            assertTrue(secondRunFirst.contains("总体目标: TWO"), "总体目标属于当前轮: " + secondRunFirst);
            assertTrue(secondRunFirst.contains("a: a#1"), "必须看到上一轮自己的输出: " + secondRunFirst);
            assertTrue(secondRunFirst.contains("b: b#1"), "必须看到上一轮整体步骤: " + secondRunFirst);

            String secondRunSecond = second.prompts.get(1);
            assertTrue(secondRunSecond.contains("a: a#2"), "必须看到本轮前一段输出: " + secondRunSecond);
            assertEquals(4, flow.transcript().size(), "两轮共四条记录");
        }
    }

    /**
     * 不同会话（两个 AgentFlow 实例）即使复用同一个客户端，也不得共享主会话上下文。
     */
    @Test
    void separateFlowsDoNotShareSharedSessionContext() {
        RecordingClient shared = new RecordingClient("a");
        AgentDefinition member = definition("a", "A-INS", shared);
        try (AgentFlow first = AgentFlow.create().master("M-ONE").agent(member)) {
            first.run("SESSION-ONE");
            assertEquals(1, first.transcript().size());
        }
        try (AgentFlow second = AgentFlow.create().master("M-TWO").agent(member)) {
            second.run("SESSION-TWO");
            assertEquals(1, second.transcript().size(), "新会话必须从零开始");
        }

        assertEquals(2, shared.prompts.size(), "同一客户端各被两个会话调用一次");
        String firstPrompt = shared.prompts.get(0);
        String secondPrompt = shared.prompts.get(1);
        assertTrue(firstPrompt.contains("总体目标: SESSION-ONE"), "第一个会话看到自己的目标");
        assertTrue(secondPrompt.contains("总体目标: SESSION-TWO"), "第二个会话看到自己的目标");
        assertFalse(secondPrompt.contains("SESSION-ONE"), "不同会话不得泄漏上下文: " + secondPrompt);
        assertFalse(secondPrompt.contains("# 已完成步骤"), "新会话不应带历史步骤: " + secondPrompt);
    }

    /**
     * 不同会话的从 Agent 独立上下文也不得互相回放历史。
     */
    @Test
    void separateFlowsDoNotShareSubChatHistory() {
        RecordingClient shared = new RecordingClient("a");
        AgentDefinition member = definition("a", "A-INS", shared);
        try (AgentFlow first = AgentFlow.create()
                .contextMode(AgentFlow.ContextMode.ISOLATED).agent(member)) {
            first.run("ISO-ONE");
        }
        try (AgentFlow second = AgentFlow.create()
                .contextMode(AgentFlow.ContextMode.ISOLATED).agent(member)) {
            second.run("ISO-TWO");
            String prompt = shared.prompts.get(1);
            assertFalse(prompt.contains("[历史对话]"),
                    "不同会话不得回放别人的历史: " + prompt);
            assertTrue(prompt.contains("[本轮]\nISO-TWO"), "只应收到本会话任务: " + prompt);
        }
    }

    /**
     * 绑定真实主 Agent 时原样委托；与流程内成员互斥。
     */
    @Test
    void masterAgentDelegatesAndRejectsMixedMembers() {
        FakeMaster master = new FakeMaster();
        try (AgentFlow flow = AgentFlow.create().master(master)) {
            assertEquals("MASTER:X", flow.run("X").getOutput(), "必须委托给主 Agent");
            assertNotNull(flow.runStream("Y"), "流式入口也必须委托");
            assertEquals(master.supportedFeatures(), flow.supportedFeatures(),
                    "能力位应来自主 Agent");
        }

        AgentFlow mixed = AgentFlow.create()
                .master(new FakeMaster())
                .agent(definition("a", "A", new RecordingClient("a")));
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> mixed.run("X"), "主 Agent 与流程内成员必须互斥");
        assertTrue(error.getMessage().contains("二选一"), "错误信息要说明互斥: " + error.getMessage());
    }

    /**
     * 非法配置在构造或运行时明确拒绝，不静默降级。
     */
    @Test
    void invalidConfigurationIsRejected() {
        assertThrows(UnsupportedOperationException.class,
                () -> AgentFlow.create().mode(AgentMode.ROUTER),
                "AgentFlow 只支持 PIPELINE / FAN_OUT");

        assertThrows(IllegalArgumentException.class,
                () -> AgentFlow.create().agent(AgentDefinition.builder().id("dup")
                        .chatClient(new RecordingClient("x")).build()).agent(AgentDefinition.builder()
                        .id("dup").chatClient(new RecordingClient("y")).build()),
                "成员标识必须唯一");

        assertThrows(IllegalArgumentException.class,
                () -> AgentFlow.create().agent(AgentDefinition.builder().build()),
                "成员必须设置 id");

        assertThrows(IllegalArgumentException.class,
                () -> AgentFlow.create().agent(AgentDefinition.builder().id("no-client").build()),
                "成员必须绑定客户端");

        assertThrows(IllegalStateException.class,
                () -> AgentFlow.create().run("X"),
                "没有成员时必须拒绝执行");
    }

    /**
     * reset() 清空整体上下文与独立历史。
     */
    @Test
    void resetClearsSharedAndIsolatedHistory() {
        RecordingClient first = new RecordingClient("a");
        try (AgentFlow flow = AgentFlow.create()
                .contextMode(AgentFlow.ContextMode.ISOLATED)
                .agent(definition("a", "A", first))) {

            flow.run("ONE");
            assertEquals(1, flow.transcript().size());
            flow.reset();
            assertEquals(0, flow.transcript().size(), "reset 必须清空整体上下文");

            flow.run("TWO");
            String prompt = first.prompts.get(1);
            assertFalse(prompt.contains("[历史对话]"), "reset 后不得回放旧历史: " + prompt);
            assertTrue(prompt.contains("[本轮]\nTWO"), "仍应收到本轮任务: " + prompt);
        }
    }

    /**
     * 流式入口走同一上下文策略，并保留增量正文。
     */
    @Test
    void runStreamUsesSameContextPolicy() {
        RecordingClient first = new RecordingClient("a");
        RecordingClient second = new RecordingClient("b");
        try (AgentFlow flow = AgentFlow.create()
                .master("M-INS")
                .agent(definition("a", "A-INS", first))
                .agent(definition("b", "B-INS", second))) {

            List<AgentStreamEvent> events = flow.runStream("STREAM")
                    .collectList().block(java.time.Duration.ofSeconds(10));
            assertNotNull(events, "流式必须产出事件");
            assertTrue(second.prompts.get(0).contains("1. a: a#1"),
                    "流式路径同样注入前段输出: " + second.prompts.get(0));
            assertEquals(2, flow.transcript().size(), "流式路径也要记录整体上下文");
        }
    }

    /**
     * 完整 Agent 成员按 chat 模式接入：共享上下文照常注入，且每轮可新建实例。
     */
    @Test
    void agentMemberParticipatesInChatMode() {
        RecordingClient second = new RecordingClient("b");
        AgentFlow flow = AgentFlow.create()
                .master("M-INS")
                .agent(definition("worker", "W-INS"), () -> new FakeAgent("worker"))
                .agent(definition("b", "B-INS", second));
        try (flow) {
            AgentResponse response = flow.run("AGENT-GOAL");

            assertEquals("b#1", response.getOutput(), "最终输出应来自第二个成员");
            assertEquals(2, flow.transcript().size(), "Agent 成员同样记录一条");
            assertEquals("worker", flow.transcript().get(0).agentId());
            assertEquals("worker#1", flow.transcript().get(0).output(),
                    "Agent 成员的真实输出必须进入整体上下文");
            assertTrue(second.prompts.get(0).contains("1. worker: worker#1"),
                    "后段必须看到 Agent 成员的输出: " + second.prompts.get(0));
        }
    }

    /**
     * 固定 Agent 实例的便捷入口。
     */
    @Test
    void fixedAgentMemberConvenience() {
        try (AgentFlow flow = AgentFlow.create().agent(new FakeAgent("solo"))) {
            assertEquals("solo#1", flow.run("SOLO").getOutput());
            assertEquals(1, flow.transcript().size());
        }
    }

    /**
     * 监督者按整体上下文改写任务：成员实际执行的是改写结果，不是原始任务。
     */
    @Test
    void supervisorRewritesTaskUsingOverallContext() {
        RecordingClient worker = new RecordingClient("a");
        RecordingClient supervisor = new RecordingClient("PLAN");
        try (AgentFlow flow = AgentFlow.create()
                .master("M-INS")
                .supervisor(supervisor)
                .agent(definition("a", "A-INS", worker))) {

            flow.run("GOAL");

            assertEquals(1, supervisor.prompts.size(), "每个成员调用前改写一次");
            String planPrompt = supervisor.prompts.get(0);
            assertTrue(planPrompt.contains("总体目标: GOAL"), "改写必须看到总体目标: " + planPrompt);
            assertTrue(planPrompt.contains("当前成员: a"), "改写必须知道当前成员: " + planPrompt);
            assertTrue(planPrompt.contains("A-INS"), "改写必须看到成员指令: " + planPrompt);
            assertTrue(worker.prompts.get(0).contains("[本轮任务]\nPLAN#1"),
                    "成员必须执行改写后的任务: " + worker.prompts.get(0));
            assertFalse(worker.prompts.get(0).contains("[本轮任务]\nGOAL"),
                    "原始任务不应原样下发");
            assertTrue(flow.supervised(), "启用了监督者");
        }
    }

    /**
     * 监督者返回空文本时回退原文，不把编排变成空任务。
     */
    @Test
    void supervisorBlankPlanFallsBackToTask() {
        RecordingClient worker = new RecordingClient("a");
        ChatClient supervisor = new BlankClient();
        try (AgentFlow flow = AgentFlow.create()
                .supervisor(supervisor)
                .agent(definition("a", "A-INS", worker))) {

            flow.run("GOAL");

            assertTrue(worker.prompts.get(0).contains("[本轮任务]\nGOAL"),
                    "空改写必须回退原始任务: " + worker.prompts.get(0));
        }
    }

    /* ---------------- fixtures ---------------- */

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
     * 确定性假客户端：记录收到的提示词，按「标识#序号」回复，并模拟流式帧。
     */
    private static final class RecordingClient implements ChatClient {
        private final String id;
        private final AtomicInteger calls = new AtomicInteger();
        private final List<String> prompts = new CopyOnWriteArrayList<>();

        private RecordingClient(String id) {
            this.id = id;
        }

        @Override
        public String chatSync(String prompt) {
            prompts.add(prompt == null ? "" : prompt);
            return id + "#" + calls.incrementAndGet();
        }

        @Override
        public void chat(String prompt, Consumer<ChatResponse> consumer,
                         Runnable onComplete, Consumer<Throwable> onError) {
            String text = chatSync(prompt);
            consumer.accept(ChatResponse.builder()
                    .state(ChatResponse.State.STREAMING).content(text).build());
            consumer.accept(ChatResponse.builder()
                    .state(ChatResponse.State.STOP).build());
            onComplete.run();
        }

        @Override
        public ChatClientSetting getSetting() {
            return null;
        }

        @Override
        public String getModel() {
            return id;
        }
    }

    /**
     * 恒返回空文本的监督者：证明空改写会回退原始任务。
     */
    private static final class BlankClient implements ChatClient {
        @Override
        public String chatSync(String prompt) {
            return "";
        }

        @Override
        public ChatClientSetting getSetting() {
            return null;
        }

        @Override
        public String getModel() {
            return "blank";
        }
    }

    /**
     * 假 Agent：证明「完整 Agent 可作为 chat 模式成员」，输出带调用序号。
     */
    private static final class FakeAgent implements Agent {
        private final String id;
        private final AtomicInteger calls = new AtomicInteger();

        private FakeAgent(String id) {
            this.id = id;
        }

        @Override
        public AgentDefinition getDefinition() {
            return AgentDefinition.builder()
                    .id(id).name(id).description(id).instruction(id + "-INS").build();
        }

        @Override
        public Agent mode(AgentMode value) {
            return this;
        }

        @Override
        public Set<String> supportedFeatures() {
            return Set.of("mode:SINGLE");
        }

        @Override
        public AgentResponse run(String input) {
            return AgentResponse.builder()
                    .output(id + "#" + calls.incrementAndGet()).mode("SINGLE").build();
        }

        @Override
        public Flux<AgentStreamEvent> runStream(String input) {
            return Flux.just(AgentStreamEvent.builder()
                    .type(AgentStreamEvent.Type.COMPLETE)
                    .agentId(id).toolOutput(run(input).getOutput()).build());
        }
    }

    /**
     * 假主 Agent：只证明委托关系，不参与上下文构造。
     */
    private static final class FakeMaster implements Agent {
        @Override
        public Agent mode(AgentMode value) {
            return this;
        }

        @Override
        public Set<String> supportedFeatures() {
            return Set.of("mode:SINGLE");
        }

        @Override
        public AgentResponse run(String input) {
            return AgentResponse.builder().output("MASTER:" + input).mode("SINGLE").build();
        }

        @Override
        public Flux<AgentStreamEvent> runStream(String input) {
            return Flux.just(AgentStreamEvent.builder()
                    .type(AgentStreamEvent.Type.COMPLETE)
                    .agentId("master").toolOutput("MASTER:" + input).build());
        }
    }
}
