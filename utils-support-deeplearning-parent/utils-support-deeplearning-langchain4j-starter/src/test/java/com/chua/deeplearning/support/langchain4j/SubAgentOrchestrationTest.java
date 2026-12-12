package com.chua.deeplearning.support.langchain4j;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentDefinition;
import com.chua.common.support.ai.agent.AgentMode;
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
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 主从 Agent（主 Agent + 子 Agent）编排的 langchain4j 门户测试。
 *
 * <p>覆盖两类组合：① 同一实现（主子都是 langchain4j 适配器，子 Agent 用最小
 * ChatModel 真实打上游）；② 不同实现（主 langchain4j、子 AgentScope，子 Agent 用
 * OpenAI 兼容 ChatClient 真实打上游）。凭据取自 {@code AGNES_TEST_KEY}
 * （可选 {@code AGNES_TEST_BASE_URL} / {@code AGNES_TEST_MODEL}），缺失时跳过。</p>
 *
 * <p>断言取编排结构而非模型措辞：PIPELINE 中第二个子任务的输入必须等于第一个子任务
 * 的输出（TOOL_START.toolInput == TOOL_RESULT.toolOutput），与模型如何回答无关。</p>
 *
 * @author CH
 */
class SubAgentOrchestrationTest {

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
            skipReason = ENV_KEY + " is not set; the real-link orchestration test is skipped";
            return;
        }
        baseUrl = env(ENV_BASE, "https://api.agnes-ai.cn/v1");
        model = env(ENV_MODEL, "agnes-3.0-flash");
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
     * PIPELINE + 同一实现：主子都是 langchain4j 适配器。
     */
    @Test
    void pipelineChainsLangChain4jSubAgents() {
        try (Agent main = newLangChainAgent("leader", "主管")) {
            main.mode(AgentMode.PIPELINE);
            main.subAgent(definition("first", "原样回显输入"));
            main.subAgent(definition("second", "原样回显输入"));
            main.chatClient("first", new AgentBackedChatClient(
                    () -> newLangChainAgent("first", "原样回显输入"), "first"));
            main.chatClient("second", new AgentBackedChatClient(
                    () -> newLangChainAgent("second", "原样回显输入"), "second"));

            List<AgentStreamEvent> events = main.runStream("L4J-TOKEN")
                    .collectList().block(Duration.ofMinutes(3));
            assertPipelined(events, "L4J-TOKEN");
        }
    }

    /**
     * PIPELINE + 不同实现：主 langchain4j、子 AgentScope。
     */
    @Test
    void pipelineChainsAgentScopeSubAgent() {
        try (Agent main = newLangChainAgent("leader", "主管")) {
            main.mode(AgentMode.PIPELINE);
            main.subAgent(definition("first", "原样回显输入"));
            main.subAgent(definition("second", "原样回显输入"));
            main.chatClient("first", new AgentBackedChatClient(
                    () -> newLangChainAgent("first", "原样回显输入"), "first"));
            main.chatClient("second", new AgentBackedChatClient(
                    () -> newAgentScopeAgent("second", "原样回显输入"), "second"));

            List<AgentStreamEvent> events = main.runStream("MIX-TOKEN")
                    .collectList().block(Duration.ofMinutes(3));
            assertPipelined(events, "MIX-TOKEN");
        }
    }

    /**
     * FAN_OUT + 不同实现：主 langchain4j，两个子 Agent（l4j + AgentScope）并行，
     * 各自收到同一份初始输入，不串联。
     */
    @Test
    void fanOutRunsMixedSubAgentsWithSameInput() {
        try (Agent main = newLangChainAgent("leader", "主管")) {
            main.mode(AgentMode.FAN_OUT);
            main.subAgent(definition("first", "原样回显输入"));
            main.subAgent(definition("second", "原样回显输入"));
            main.chatClient("first", new AgentBackedChatClient(
                    () -> newLangChainAgent("first", "原样回显输入"), "first"));
            main.chatClient("second", new AgentBackedChatClient(
                    () -> newAgentScopeAgent("second", "原样回显输入"), "second"));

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

    /**
     * PIPELINE + 不同实现 × 3 段：l4j 主，子链 l4j → agentscope → l4j，
     * 验证共享编排器对 N>2 的连续交接（与 RouterAgent 自身循环相互独立）。
     */
    @Test
    void pipelineChainsThreeMixedSubAgents() {
        try (Agent main = newLangChainAgent("leader", "主管")) {
            main.mode(AgentMode.PIPELINE);
            main.subAgent(definition("first", "原样回显输入"));
            main.subAgent(definition("second", "原样回显输入"));
            main.subAgent(definition("third", "原样回显输入"));
            main.chatClient("first", new AgentBackedChatClient(
                    () -> newLangChainAgent("first", "原样回显输入"), "first"));
            main.chatClient("second", new AgentBackedChatClient(
                    () -> newAgentScopeAgent("second", "原样回显输入"), "second"));
            main.chatClient("third", new AgentBackedChatClient(
                    () -> newLangChainAgent("third", "原样回显输入"), "third"));

            List<AgentStreamEvent> events = main.runStream("CHAIN-TOKEN")
                    .collectList().block(Duration.ofMinutes(4));
            assertNotNull(events, "PIPELINE 必须产出事件");
            List<String> inputs = new ArrayList<>();
            List<String> outputs = new ArrayList<>();
            for (AgentStreamEvent event : events) {
                if (event.getType() == AgentStreamEvent.Type.TOOL_START) {
                    inputs.add(event.getToolInput() == null ? "" : event.getToolInput());
                } else if (event.getType() == AgentStreamEvent.Type.TOOL_RESULT) {
                    outputs.add(event.getToolOutput() == null ? "" : event.getToolOutput());
                }
            }
            assertEquals(3, inputs.size(), "三段都要收到输入: " + inputs);
            assertEquals(3, outputs.size(), "三段都要产出结果: " + outputs);
            assertEquals("CHAIN-TOKEN", inputs.get(0).trim(), "第一段收到初始输入: " + inputs.get(0));
            assertEquals(outputs.get(0), inputs.get(1), "第一段输出必须成为第二段输入: " + outputs);
            assertEquals(outputs.get(1), inputs.get(2), "第二段输出必须成为第三段输入: " + outputs);
        }
    }

    /* ---------------- fixtures ---------------- */
    /**
     * 断言 PIPELINE 结构：两个子结果、初始输入给第一个、第一个输出原样给第二个。
     *
     * @param events       事件
     * @param initialInput 初始输入
     */
    private static void assertPipelined(List<AgentStreamEvent> events, String initialInput) {
        assertNotNull(events, "PIPELINE 必须产出事件");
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
        assertEquals(initialInput, inputs.get(0).trim(), "第一个收到初始输入: " + inputs.get(0));
        assertEquals(outputs.get(0), inputs.get(1),
                "PIPELINE 必须把前序输出原样作为后续输入: out1=" + outputs.get(0)
                        + " in2=" + inputs.get(1));
    }

    /**
     * 新建 langchain4j Agent（PIPELINE 主回合不调模型，模型仍配好以便其它模式）。
     *
     * @param id          标识
     * @param instruction 指令
     * @return Agent
     */
    private static Agent newLangChainAgent(String id, String instruction) {
        LangChain4jAgent agent = (LangChain4jAgent) Agent.create("langchain4j");
        agent.chatModel(new TestChatModel(baseUrl, model, key));
        agent.definition(AgentDefinition.builder()
                .id(id).name(id).description(id).instruction(instruction).build());
        return agent;
    }

    /**
     * 新建 AgentScope 子 Agent（走真实 OpenAI 兼容 ChatClient）。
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
