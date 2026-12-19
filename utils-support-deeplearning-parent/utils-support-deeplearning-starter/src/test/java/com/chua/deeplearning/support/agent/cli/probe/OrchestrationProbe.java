package com.chua.deeplearning.support.agent.cli.probe;

import com.chua.common.support.ai.AiUsage;
import com.chua.common.support.ai.agent.AgentMode;
import com.chua.common.support.ai.agent.AgentResponse;
import com.chua.common.support.ai.agent.AgentStreamEvent;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import com.chua.common.support.ai.chat.ChatSyncResponse;
import com.chua.deeplearning.support.agent.cli.RecordingCliAgent;
import reactor.core.publisher.Flux;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * CLI 本地编排探针：验证 {@code mode:AUTO / ROUTER / PLAN_AND_EXECUTE} 在适配层
 * 真实兑现（主 CLI 回合路由 → 委派子 ChatClient；规划回合 → 执行回合）。
 *
 * <p>判据全部落在真实执行路径上：主回合是真子进程（假 CLI 输出委派标记），
 * 委派是真调用子 ChatClient，事件序列与聚合用量按 {@code AgentTaskOrchestrator}
 * 同口径断言（TOOL_START / TOOL_RESULT / 单次 COMPLETE / 委派输入是原始用户输入）。</p>
 *
 * @author CH
 */
public final class OrchestrationProbe {

    /** 假子 Agent 的固定答复。 */
    private static final String CHILD_ANSWER = "CHILD-ANSWER";

    /** 假子 Agent 的用量（input 30 / output 20）。 */
    private static final AiUsage CHILD_USAGE = AiUsage.builder()
            .inputTokens(30).outputTokens(20).totalTokens(50).build();

    /** 主回合用量（input 100 / output 50）。 */
    private static final int MAIN_INPUT = 100;
    private static final int MAIN_OUTPUT = 50;

    private static int checks;

    public static void main(String[] args) throws Exception {
        Path python = Path.of(System.getProperty("probe.interpreter"));
        Path script = Path.of(System.getProperty("probe.script"));
        Path workspace = Path.of(System.getProperty("probe.workspace"));
        Path stateBase = Path.of(System.getProperty("probe.state-base", "temp/orchestration-state"));

        routerDelegationResponse(python, script, workspace, stateBase);
        routerDelegationEvents(python, script, workspace, stateBase);
        autoDecidesNoDelegation(python, script, workspace, stateBase);
        planAndExecuteTwoTurns(python, script, workspace, stateBase);
        routerWithoutChildRejected();
        capabilityBitsDeclared();

        System.out.println("==== RESULT checks=" + checks + " ALL_PASS ====");
    }

    /** ROUTER 阻塞路径：委派后响应字段正确（output/selectedAgent/delegated/聚合用量）。 */
    private static void routerDelegationResponse(Path python, Path script, Path workspace,
                                                 Path stateBase) {
        RecordingCliAgent.reset();
        RecordingCliAgent agent = newAgent(python, script, workspace, stateBase);
        StubChatClient child = new StubChatClient();
        try {
            agent.mode(AgentMode.ROUTER).chatClient("researcher", child);
            AgentResponse response = agent.run("分析这份季度报告");
            check(CHILD_ANSWER.equals(response.getOutput()),
                    "ROUTER 委派后 output 为子 Agent 答复（实际：" + response.getOutput() + "）");
            check("researcher".equals(response.getSelectedAgent()),
                    "ROUTER selectedAgent=researcher（实际：" + response.getSelectedAgent() + "）");
            check("ROUTER".equals(response.getMode()),
                    "ROUTER mode=ROUTER（实际：" + response.getMode() + "）");
            check("researcher".equals(response.getMetadata().get("delegated")),
                    "ROUTER metadata.delegated=researcher");
            check(child.prompts().size() == 1
                            && "分析这份季度报告".equals(child.prompts().get(0)),
                    "委派输入是原始用户输入（实际：" + child.prompts() + "）");
            AiUsage usage = response.getUsage();
            check(usage != null && usage.getInputTokens() != null
                            && usage.getInputTokens() == MAIN_INPUT + 30
                            && usage.getOutputTokens() != null
                            && usage.getOutputTokens() == MAIN_OUTPUT + 20,
                    "ROUTER 聚合用量=主回合+子调用（input "
                            + (usage == null ? "null" : usage.getInputTokens())
                            + "/output " + (usage == null ? "null" : usage.getOutputTokens()) + "）");
        } finally {
            agent.close();
        }
    }

    /** ROUTER 流式路径：事件序列 TOOL_START → TOOL_RESULT → 单次 COMPLETE。 */
    private static void routerDelegationEvents(Path python, Path script, Path workspace,
                                               Path stateBase) {
        RecordingCliAgent.reset();
        RecordingCliAgent agent = newAgent(python, script, workspace, stateBase);
        StubChatClient child = new StubChatClient();
        try {
            agent.mode(AgentMode.ROUTER).chatClient("researcher", child);
            List<AgentStreamEvent> events = agent.runStream("分析这份季度报告")
                    .collectList().block(Duration.ofSeconds(30));
            check(events != null && !events.isEmpty(), "ROUTER runStream 有事件产出");
            int start = indexOfType(events, AgentStreamEvent.Type.TOOL_START);
            int result = indexOfType(events, AgentStreamEvent.Type.TOOL_RESULT);
            int complete = indexOfType(events, AgentStreamEvent.Type.COMPLETE);
            check(start >= 0 && events.get(start).getToolName().equals("delegate_researcher"),
                    "ROUTER TOOL_START toolName=delegate_researcher（实际："
                            + (start < 0 ? "无" : events.get(start).getToolName()) + "）");
            check(result > start && CHILD_ANSWER.equals(events.get(result).getToolOutput()),
                    "ROUTER TOOL_RESULT 在 TOOL_START 之后且 output=子答复");
            check(complete > result, "ROUTER COMPLETE 在 TOOL_RESULT 之后");
            check(indexOfType(events, AgentStreamEvent.Type.COMPLETE) > 0
                            && countType(events, AgentStreamEvent.Type.COMPLETE) == 1,
                    "ROUTER 恰好一次 COMPLETE（聚合用量只发一次）");
            AiUsage usage = events.get(complete).getUsage();
            check(usage != null && usage.getInputTokens() != null
                            && usage.getInputTokens() == MAIN_INPUT + 30,
                    "ROUTER COMPLETE usage 含子调用用量（input "
                            + (usage == null ? "null" : usage.getInputTokens()) + "）");
            check(countType(events, AgentStreamEvent.Type.REASONING_DELTA) >= 1,
                    "ROUTER 主回合正文经 REASONING_DELTA 透出");
        } finally {
            agent.close();
        }
    }

    /** AUTO：主 Agent 自主决定不委派，按主答复交付，且不产生工具事件。 */
    private static void autoDecidesNoDelegation(Path python, Path script, Path workspace,
                                                Path stateBase) {
        RecordingCliAgent.reset();
        RecordingCliAgent agent = newAgent(python, script, workspace, stateBase);
        StubChatClient child = new StubChatClient();
        try {
            agent.mode(AgentMode.AUTO).chatClient("researcher", child);
            List<AgentStreamEvent> events = agent.runStream("AUTO-NO-DELEGATE 自主完成")
                    .collectList().block(Duration.ofSeconds(30));
            check(countType(events, AgentStreamEvent.Type.TOOL_START) == 0,
                    "AUTO 不委派时零 TOOL_START");
            check(countType(events, AgentStreamEvent.Type.TOOL_RESULT) == 0,
                    "AUTO 不委派时零 TOOL_RESULT");
            check(countType(events, AgentStreamEvent.Type.COMPLETE) == 1,
                    "AUTO 恰好一次 COMPLETE");
            check(child.prompts().isEmpty(), "AUTO 不委派时子 Agent 零调用");
            AgentResponse response = agent.run("AUTO-NO-DELEGATE 自主完成");
            check("主Agent自主完成，无需委派".equals(response.getOutput()),
                    "AUTO output 为主 Agent 自身答复（实际：" + response.getOutput() + "）");
            check(response.getMetadata() == null || !response.getMetadata().containsKey("delegated"),
                    "AUTO metadata 无 delegated 键");
            AiUsage usage = response.getUsage();
            check(usage != null && usage.getInputTokens() != null
                            && usage.getInputTokens() == MAIN_INPUT,
                    "AUTO 用量只含主回合（input " + (usage == null ? "null" : usage.getInputTokens()) + "）");
        } finally {
            agent.close();
        }
    }

    /** PLAN_AND_EXECUTE：规划回合 → 计划透出 → 执行回合；两次真实 CLI 调用。 */
    private static void planAndExecuteTwoTurns(Path python, Path script, Path workspace,
                                               Path stateBase) {
        RecordingCliAgent.reset();
        RecordingCliAgent agent = newAgent(python, script, workspace, stateBase);
        try {
            agent.mode(AgentMode.PLAN_AND_EXECUTE);
            List<AgentStreamEvent> events = agent.runStream("汇总季度数据")
                    .collectList().block(Duration.ofSeconds(30));
            check(events != null && events.stream().anyMatch(event ->
                            event.getType() == AgentStreamEvent.Type.REASONING_DELTA
                                    && "plan".equals(event.getAgentId())
                                    && event.getDelta() != null
                                    && event.getDelta().contains("1. 拆解需求")
                                    && event.getDelta().contains("3. 汇总成稿")),
                    "PLAN 计划经 REASONING_DELTA(agentId=plan) 透出");
            check(countType(events, AgentStreamEvent.Type.COMPLETE) == 1,
                    "PLAN 恰好一次 COMPLETE");
            check(RecordingCliAgent.recordedSessions().size() == 2,
                    "PLAN 两个真实 CLI 回合（实际调用 "
                            + RecordingCliAgent.recordedSessions().size() + " 次）");
            AgentResponse response = agent.run("汇总季度数据");
            check("EXEC-ANSWER 按计划完成".equals(response.getOutput()),
                    "PLAN output 为执行回合答复（实际：" + response.getOutput() + "）");
            check("PLAN_AND_EXECUTE".equals(response.getMode()),
                    "PLAN mode=PLAN_AND_EXECUTE（实际：" + response.getMode() + "）");
            check(response.getMetadata() != null
                            && "1. 拆解需求\n2. 检索资料\n3. 汇总成稿"
                                    .equals(response.getMetadata().get("plan")),
                    "PLAN metadata.plan=规划回合全文");
            AiUsage usage = response.getUsage();
            check(usage != null && usage.getInputTokens() != null
                            && usage.getInputTokens() == MAIN_INPUT * 2,
                    "PLAN 聚合用量=两回合之和（input "
                            + (usage == null ? "null" : usage.getInputTokens()) + "）");
        } finally {
            agent.close();
        }
    }

    /** ROUTER 未绑定子 Agent：前置拒绝，不进执行。 */
    private static void routerWithoutChildRejected() {
        RecordingCliAgent agent = new RecordingCliAgent(
                Path.of("python"), Path.of("fake-cli.py"));
        try {
            agent.mode(AgentMode.ROUTER);
            agent.run("无人可委派");
            check(false, "ROUTER 无子 Agent 应当被拒绝");
        } catch (IllegalStateException e) {
            check(e.getMessage() != null
                            && e.getMessage().contains("requires at least one bound sub-agent"),
                    "ROUTER 无子 Agent 前置拒绝（实际：" + e.getMessage() + "）");
        } finally {
            agent.close();
        }
    }

    /** 能力位：基类声明三个 mode 位（claude/codex 继承）。 */
    private static void capabilityBitsDeclared() {
        RecordingCliAgent agent = new RecordingCliAgent(
                Path.of("python"), Path.of("fake-cli.py"));
        try {
            java.util.Set<String> features = agent.supportedFeatures();
            check(features.contains("mode:AUTO"), "能力位含 mode:AUTO");
            check(features.contains("mode:ROUTER"), "能力位含 mode:ROUTER");
            check(features.contains("mode:PLAN_AND_EXECUTE"),
                    "能力位含 mode:PLAN_AND_EXECUTE");
        } finally {
            agent.close();
        }
    }

    /**
     * 构造一个已配好渠道的假 CLI Agent。
     *
     * @param interpreter 解释器
     * @param script      脚本
     * @param workspace   工作区
     * @param stateBase   状态根目录
     * @return 未设模式的 Agent
     */
    private static RecordingCliAgent newAgent(Path interpreter, Path script, Path workspace,
                                              Path stateBase) {
        RecordingCliAgent agent = new RecordingCliAgent(interpreter, script);
        agent.workspace(workspace.toString());
        agent.runtimeStateProvider(provider(stateBase));
        agent.chatClient(ChatClient.create(ChatClientSetting.builder()
                .provider("openai").model("stub-model")
                .baseUrl("http://127.0.0.1:1/v1").appKey("stub-key").build()));
        return agent;
    }

    /**
     * 探针自带的进程内状态 provider。
     *
     * @param base 状态根目录
     * @return 共享 provider
     */
    private static com.chua.common.support.ai.agent.AgentRuntimeStateProvider provider(Path base) {
        Map<String, String> sessions = new java.util.HashMap<>();
        return new com.chua.common.support.ai.agent.AgentRuntimeStateProvider() {
            @Override
            public com.chua.common.support.ai.agent.AgentRuntimeStateProvider.State open(String namespace) {
                try {
                    Path dir = base.resolve(namespace);
                    Files.createDirectories(dir);
                    String saved = sessions.get(namespace);
                    return new com.chua.common.support.ai.agent.AgentRuntimeStateProvider.State() {
                        @Override
                        public Path directory() {
                            return dir;
                        }

                        @Override
                        public String loadSessionId() {
                            return saved;
                        }

                        @Override
                        public void saveSessionId(String sessionId) {
                            sessions.put(namespace, com.chua.common.support.ai.agent.AgentRuntimeStateProvider.requireSessionId(sessionId));
                        }
                    };
                } catch (Exception e) {
                    throw new IllegalStateException("探针状态目录不可用", e);
                }
            }
        };
    }

    /** @return 指定类型事件的首个下标，不存在返回 -1 */
    private static int indexOfType(List<AgentStreamEvent> events, AgentStreamEvent.Type type) {
        for (int index = 0; index < events.size(); index++) {
            if (events.get(index).getType() == type) {
                return index;
            }
        }
        return -1;
    }

    /** @return 指定类型事件的条数 */
    private static int countType(List<AgentStreamEvent> events, AgentStreamEvent.Type type) {
        int count = 0;
        for (AgentStreamEvent event : events) {
            if (event.getType() == type) {
                count++;
            }
        }
        return count;
    }

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
        checks++;
        System.out.println("PASS " + label);
    }

    /** 记录收到的提示词并返回固定答复/用量的假 ChatClient。 */
    private static final class StubChatClient implements ChatClient {
        private final List<String> prompts = new CopyOnWriteArrayList<>();

        @Override
        public String chatSync(String prompt) {
            return CHILD_ANSWER;
        }

        @Override
        public ChatSyncResponse chatSyncWithResponse(String prompt) {
            prompts.add(prompt);
            return ChatSyncResponse.builder().text(CHILD_ANSWER).usage(CHILD_USAGE).build();
        }

        /** @return 收到的提示词（委派输入证据） */
        List<String> prompts() {
            return new ArrayList<>(prompts);
        }
    }
}
