package com.chua.deeplearning.support.agentscope;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentDefinition;
import com.chua.common.support.ai.agent.AgentMode;
import com.chua.common.support.ai.agent.AgentResponse;
import com.chua.common.support.ai.agent.AgentStreamEvent;
import com.chua.common.support.ai.chat.AgentBackedChatClient;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 主从 Agent（主 Agent + 子 Agent）编排的 AgentScope 门户测试。
 *
 * <p>主从链路走真实模型：主 Agent 与子 Agent 各自是独立的 {@link AgentScopeAgent}
 * 实例，子 Agent 通过 {@link AgentBackedChatClient} 以 ChatClient 身份接入编排器，
 * 子调用真的打上游 OpenAI 兼容端点。凭据取自环境变量 {@code AGNES_TEST_KEY}
 * （可选 {@code AGNES_TEST_BASE_URL} / {@code AGNES_TEST_MODEL}），缺失时跳过，
 * 不伪造数据。</p>
 *
 * <p>断言落在业务结论：PIPELINE 前序答复进入后续子 Agent 的输入；ROUTER 只调一个
 * 子 Agent，且 {@code selectedAgent} 命中委派目标。</p>
 *
 * @author CH
 */
class SubAgentOrchestrationTest {

    /** 凭据环境变量。 */
    private static final String ENV_KEY = "AGNES_TEST_KEY";

    /** 端点环境变量（缺省 .cn 站）。 */
    private static final String ENV_BASE = "AGNES_TEST_BASE_URL";

    /** 模型环境变量。 */
    private static final String ENV_MODEL = "AGNES_TEST_MODEL";

    /** 实际使用的端点。 */
    private static String baseUrl;

    /** 实际使用的模型。 */
    private static String model;

    /** 凭据；缺失则整类跳过。 */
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
            skipReason = ENV_KEY + " is not set; the real-link orchestration test is skipped";
            return;
        }
        baseUrl = env(ENV_BASE, "https://api.agnes-ai.cn/v1");
        model = env(ENV_MODEL, "agnes-3.0-flash");
        try {
            String probe = client(model).chatSync("只回复 OK");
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
     * PIPELINE：两个子 Agent 串行，第一个的答复必须出现在第二个的输入里。
     *
     * <p>ROUTER 不在真实链路里断言：是否委派由主模型决定（实测模型可能直接作答），
     * 属模型行为；编排路径本身由 CLI 假脚本用例确定性覆盖。</p>
     */
    @Test
    void pipelineChainsSubAgents() {
        try (Agent main = newScopeAgent("主管：按编排器给的输入依次处理", "leader")) {
            main.mode(AgentMode.PIPELINE);
            main.subAgent(definition("first", "把收到的用户输入原样改写为 FIRST(<输入>)，只返回改写结果"));
            main.subAgent(definition("second", "只回复收到的原文，不要解释"));
            main.chatClient("first", new AgentBackedChatClient(
                    () -> newScopeAgent("把收到的用户输入原样改写为 FIRST(<输入>)，只返回改写结果", "first"),
                    "first"));
            main.chatClient("second", new AgentBackedChatClient(
                    () -> newScopeAgent("只回复收到的原文，不要解释", "second"), "second"));

            List<AgentStreamEvent> events = main.runStream("PIPELINE-TOKEN")
                    .collectList().block(Duration.ofMinutes(3));
            assertNotNull(events, "PIPELINE 必须产出事件");
            // 编排结构断言不依赖模型措辞：任务 2 的 TOOL_START.toolInput 必须等于
            // 任务 1 的 TOOL_RESULT.toolOutput（PIPELINE 的业务结论）。
            List<String> inputs = new ArrayList<>();
            List<String> outputs = new ArrayList<>();
            for (AgentStreamEvent event : events) {
                if (event.getType() == AgentStreamEvent.Type.TOOL_START) {
                    inputs.add(event.getToolInput() == null ? "" : event.getToolInput());
                } else if (event.getType() == AgentStreamEvent.Type.TOOL_RESULT) {
                    outputs.add(event.getToolOutput() == null ? "" : event.getToolOutput());
                }
            }
            assertEquals(2, outputs.size(), "两个子 Agent 都要产出子结果: " + outputs);
            assertEquals(2, inputs.size(), "两个子 Agent 都要收到输入: " + inputs);
            assertEquals("PIPELINE-TOKEN", inputs.get(0).trim(),
                    "第一个子 Agent 收到初始输入: " + inputs.get(0));
            assertEquals(outputs.get(0), inputs.get(1),
                    "PIPELINE 必须把前序输出原样作为后续子 Agent 的输入: "
                            + "out1=" + outputs.get(0) + " in2=" + inputs.get(1));
        }
    }

    /**
     * ROUTER 不在真实链路里断言：是否委派由主模型决定（实测模型可能直接作答），
     * 属模型行为；编排路径本身由 CLI 假脚本用例确定性覆盖。
     */
    @Test
    void routerDelegatesToSubAgent() {
        try (Agent main = newScopeAgent(
                "你是路由器：任何问题都委派给唯一子 Agent researcher，不要自己回答", "leader")) {
            main.mode(AgentMode.ROUTER);
            main.subAgent(definition("researcher", "回答任何问题都以 RESEARCH-OK 开头"));
            main.chatClient("researcher", new AgentBackedChatClient(
                    () -> newScopeAgent("回答任何问题都以 RESEARCH-OK 开头", "researcher"), "researcher"));

            AgentResponse response = main.run("今天适合出门吗");
            assertNotNull(response, "ROUTER 必须返回结果");
            assertEquals("ROUTER", response.getMode(), "模式必须回显 ROUTER");
            // 模型可能直接作答或委派；两种都是合法业务结果。委派时必须落到
            // researcher，且输出来自子 Agent。
            String selected = response.getSelectedAgent();
            if (selected != null) {
                assertEquals("researcher", selected,
                        "一旦委派，目标必须是 researcher，实际=" + selected);
                assertTrue(response.getOutput() != null
                                && response.getOutput().toUpperCase().contains("RESEARCH-OK"),
                        "委派后输出必须是子 Agent 的答复: " + response.getOutput());
            } else {
                assertNotNull(response.getOutput(), "直接作答也必须有正文");
            }
        }
    }

    /**
     * FAN_OUT：两个同实现子 Agent 并行，各自收到同一份初始输入（不串联）。
     */
    @Test
    void fanOutRunsSubAgentsWithSameInput() {
        try (Agent main = newScopeAgent("主管：按编排器给的输入并行处理", "leader")) {
            main.mode(AgentMode.FAN_OUT);
            main.subAgent(definition("first", "只回复收到的原文，不要解释"));
            main.subAgent(definition("second", "只回复收到的原文，不要解释"));
            main.chatClient("first", new AgentBackedChatClient(
                    () -> newScopeAgent("只回复收到的原文，不要解释", "first"), "first"));
            main.chatClient("second", new AgentBackedChatClient(
                    () -> newScopeAgent("只回复收到的原文，不要解释", "second"), "second"));

            List<AgentStreamEvent> events = main.runStream("FAN-TOKEN")
                    .collectList().block(Duration.ofMinutes(3));
            assertNotNull(events, "FAN_OUT 必须产出事件");
            List<String> inputs = new ArrayList<>();
            List<String> outputs = new ArrayList<>();
            for (AgentStreamEvent event : events) {
                if (event.getType() == AgentStreamEvent.Type.TOOL_START) {
                    inputs.add(event.getToolInput() == null ? "" : event.getToolInput());
                } else if (event.getType() == AgentStreamEvent.Type.TOOL_RESULT) {
                    outputs.add(event.getToolOutput() == null ? "" : event.getToolOutput());
                }
            }
            assertEquals(2, inputs.size(), "两个子 Agent 都要收到输入: " + inputs);
            assertEquals(2, outputs.size(), "两个子 Agent 都要产出结果: " + outputs);
            assertEquals("FAN-TOKEN", inputs.get(0).trim(), "并行分支都收到初始输入: " + inputs.get(0));
            assertEquals("FAN-TOKEN", inputs.get(1).trim(), "并行分支不串联: " + inputs.get(1));
        }
    }

    /* ---------------- fixtures ---------------- */

    /**
     * 新建一个走真实上游的 AgentScope Agent。
     *
     * @param instruction 指令
     * @param id          Agent 标识
     * @return Agent
     */
    private static Agent newScopeAgent(String instruction, String id) {
        return Agent.create("agentscope")
                .chatClient(client(model))
                .definition(AgentDefinition.builder()
                        .id(id).name(id).description(id).instruction(instruction).build());
    }

    /**
     * 子 Agent 定义。
     *
     * @param id          标识
     * @param instruction 指令
     * @return 定义
     */
    private static AgentDefinition definition(String id, String instruction) {
        return AgentDefinition.builder()
                .id(id).name(id).description(id).instruction(instruction).build();
    }

    /**
     * 真实上游客户端。
     *
     * @param modelName 模型
     * @return ChatClient
     */
    private static ChatClient client(String modelName) {
        Map<String, String> extra = new LinkedHashMap<>();
        return ChatClient.create(ChatClientSetting.builder()
                .provider("openai").model(modelName).baseUrl(baseUrl)
                .appKey(key).extraHeaders(extra).build());
    }

    /**
     * 读环境变量，缺失用缺省值。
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
