package com.chua.deeplearning.support.agent.cli;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentDefinition;
import com.chua.common.support.ai.agent.AgentMode;
import com.chua.common.support.ai.agent.AgentResponse;
import com.chua.common.support.ai.agent.AgentRuntimeStateProvider;
import com.chua.common.support.ai.chat.AgentBackedChatClient;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 主从 Agent（主 Agent + 子 Agent）编排的 JUnit 门户测试。
 *
 * <p>主子链路全部走真实执行路径：主回合与子回合都是真子进程（假 CLI 脚本，
 * 只替换外部二进制），子 Agent 通过 {@link AgentBackedChatClient} 以 ChatClient
 * 身份接入编排器，不桩任何编排逻辑。覆盖两类组合：</p>
 *
 * <ul>
 *   <li><b>同一实现</b>：主子都是 {@link RecordingCliAgent}（同一 CLI 适配器）；</li>
 *   <li><b>不同实现</b>：主是 CLI 适配器、子换成 Google Antigravity 适配器
 *       （{@code AntigravityAgent} + 假 {@code agy} 脚本）。</li>
 * </ul>
 *
 * <p>断言落在业务结论：PIPELINE 前序输出真的传给后续子 Agent（回声嵌套）、
 * ROUTER 只调一个子 Agent 且 {@code selectedAgent} 命中委派目标。</p>
 *
 * @author CH
 */
class SubAgentOrchestrationTest {

    /** 解释器系统属性：RecordingCliAgent 的 provider 标识。 */
    private static final String RECORDING_BIN = "deeplearning.cli.session-probe.bin";

    /** 解释器系统属性：Antigravity 适配器的原生二进制。 */
    private static final String AGY_BIN = "deeplearning.cli.antigravity.bin";

    /** 临时工作目录。 */
    @TempDir
    Path temp;

    /** 主子共用的授权工作区。 */
    private Path workspace;

    /** 假 Claude Code 脚本（回声 + 委派标记）。 */
    private Path fakeCli;

    /** 假 Antigravity 脚本（headless NDJSON，回声）。 */
    private Path fakeAgy;

    /** Python 解释器，或 null（跳过）。 */
    private static String interpreter;

    /**
     * 解析解释器并设置两个适配器的二进制属性。
     *
     * @throws IOException 工作区创建失败
     */
    @BeforeEach
    void setUp() throws IOException {
        if (interpreter == null) {
            interpreter = firstWorkingInterpreter();
        }
        assumeTrue(interpreter != null, "python is not installed; the fake CLI binaries cannot run");
        workspace = Files.createDirectories(temp.resolve("ws"));
        fakeCli = Path.of("src", "test", "resources", "agent-cli", "fake-cli.py").toAbsolutePath();
        fakeAgy = Path.of("src", "test", "resources", "agent-cli", "fake-agy.py").toAbsolutePath();
        assertTrue(Files.isRegularFile(fakeCli), "fake-cli.py missing: " + fakeCli);
        assertTrue(Files.isRegularFile(fakeAgy), "fake-agy.py missing: " + fakeAgy);
        System.setProperty(RECORDING_BIN, interpreter);
        System.setProperty(AGY_BIN, interpreter);
        RecordingCliAgent.reset();
    }

    /** 清理系统属性。 */
    @AfterEach
    void tearDown() {
        System.clearProperty(RECORDING_BIN);
        System.clearProperty(AGY_BIN);
    }

    /**
     * FAN_OUT：两个子 Agent 并行，各自收到同一份初始输入（不串联）。
     */
    @Test
    void fanOutRunsSubAgentsWithSameInput() {
        try (Agent main = newRecording(temp.resolve("main-state"))) {
            main.mode(AgentMode.FAN_OUT);
            main.subAgent(definition("first"));
            main.subAgent(definition("second"));
            main.chatClient("first", new AgentBackedChatClient(
                    () -> newRecording(temp.resolve("first-state")), "first"));
            main.chatClient("second", new AgentBackedChatClient(
                    () -> newRecording(temp.resolve("second-state")), "second"));

            java.util.List<com.chua.common.support.ai.agent.AgentStreamEvent> events =
                    main.runStream("FAN-TOKEN").collectList()
                            .block(java.time.Duration.ofSeconds(60));
            assertNotNull(events, "FAN_OUT 必须产出事件");
            java.util.List<String> inputs = new java.util.ArrayList<>();
            java.util.List<String> outputs = new java.util.ArrayList<>();
            for (com.chua.common.support.ai.agent.AgentStreamEvent event : events) {
                if (event.getType() == com.chua.common.support.ai.agent.AgentStreamEvent.Type.TOOL_START) {
                    inputs.add(event.getToolInput() == null ? "" : event.getToolInput());
                } else if (event.getType() == com.chua.common.support.ai.agent.AgentStreamEvent.Type.TOOL_RESULT) {
                    outputs.add(event.getToolOutput() == null ? "" : event.getToolOutput());
                }
            }
            assertEquals(2, inputs.size(), "两个子 Agent 都要收到输入: " + inputs);
            assertEquals(2, outputs.size(), "两个子 Agent 都要产出结果: " + outputs);
            assertEquals("FAN-TOKEN", inputs.get(0).trim(), "并行分支都收到初始输入: " + inputs.get(0));
            assertEquals("FAN-TOKEN", inputs.get(1).trim(), "并行分支不串联: " + inputs.get(1));
            assertEquals(2, RecordingCliAgent.recordedSessions().size(),
                    "两个子 Agent 各执行一轮");
        }
    }

    /**
     * AUTO：主回合输出委派标记时，转交子 Agent 执行。
     */
    @Test
    void autoDelegatesWhenMainEmitsMarker() {
        try (Agent main = newRecording(temp.resolve("main-state"))) {
            main.mode(AgentMode.AUTO);
            main.subAgent(definition("researcher"));
            main.chatClient("researcher", new AgentBackedChatClient(
                    () -> newRecording(temp.resolve("sub-state")), "researcher"));

            AgentResponse response = main.run("分析这份季度报告");
            assertEquals("researcher", response.getSelectedAgent(),
                    "AUTO 命中委派标记时必须交给 researcher: " + response.getOutput());
            assertTrue(response.getOutput() != null && response.getOutput().contains("PROMPT<<"),
                    "输出必须是子 Agent 的答复: " + response.getOutput());
            assertTrue(response.getOutput().contains("分析这份季度报告"),
                    "委派输入是原始用户输入: " + response.getOutput());
        }
    }

    /**
     * PLAN_AND_EXECUTE：主回合只出计划，第二回合按计划执行，最终答复来自执行回合。
     */
    @Test
    void planAndExecuteRunsTwoTurns() {
        try (Agent main = newRecording(temp.resolve("main-state"))) {
            main.mode(AgentMode.PLAN_AND_EXECUTE);

            AgentResponse response = main.run("请先规划再执行");
            assertTrue(response.getOutput() != null && response.getOutput().contains("EXEC-ANSWER"),
                    "最终答复必须来自执行回合: " + response.getOutput());
            assertEquals(2, RecordingCliAgent.recordedSessions().size(),
                    "规划与执行各起一轮子进程");
        }
    }

    /**
     * PIPELINE + 同一实现：两个子 Agent 都是同一 CLI 适配器，前序输出串进后续输入。
     */
    @Test
    void pipelineChainsSubAgentsOfSameImplementation() {
        try (Agent main = newRecording(temp.resolve("main-state"))) {
            main.mode(AgentMode.PIPELINE);
            main.subAgent(definition("first"));
            main.subAgent(definition("second"));
            main.chatClient("first", new AgentBackedChatClient(
                    () -> newRecording(temp.resolve("first-state")), "first"));
            main.chatClient("second", new AgentBackedChatClient(
                    () -> newRecording(temp.resolve("second-state")), "second"));

            java.util.List<com.chua.common.support.ai.agent.AgentStreamEvent> events =
                    main.runStream("START-CHAIN").collectList()
                            .block(java.time.Duration.ofSeconds(60));
            assertNotNull(events, "PIPELINE 必须产出事件");
            java.util.List<String> results = new java.util.ArrayList<>();
            for (com.chua.common.support.ai.agent.AgentStreamEvent event : events) {
                if (event.getType() == com.chua.common.support.ai.agent.AgentStreamEvent.Type.TOOL_RESULT) {
                    results.add(event.getToolOutput() == null ? "" : event.getToolOutput());
                }
            }
            assertEquals(2, results.size(), "两个子 Agent 都要产出子结果: " + results);
            assertTrue(results.get(0).contains("START-CHAIN"),
                    "第一个子 Agent 收到初始输入: " + results.get(0));
            assertTrue(results.get(1).contains(results.get(0)),
                    "PIPELINE 必须把前序输出串给后续子 Agent: " + results.get(1));
            assertEquals(2, RecordingCliAgent.recordedSessions().size(),
                    "两个子 Agent 各执行一轮");
        }
    }

    /**
     * PIPELINE + 不同实现：主是 CLI 适配器，第二个子 Agent 换成 Antigravity 适配器；
     * 前序（CLI）输出必须作为第二个子 Agent 的输入。
     */
    @Test
    void pipelineChainsSubAgentsOfDifferentImplementations() {
        AtomicInteger agyCalls = new AtomicInteger();
        try (Agent main = newRecording(temp.resolve("main-state"))) {
            main.mode(AgentMode.PIPELINE);
            main.subAgent(definition("first"));
            main.subAgent(definition("second"));
            main.chatClient("first", new AgentBackedChatClient(
                    () -> newRecording(temp.resolve("first-state")), "first"));
            main.chatClient("second", new AgentBackedChatClient(
                    () -> newScriptedAntigravity(temp.resolve("agy-state"), agyCalls), "second"));

            java.util.List<com.chua.common.support.ai.agent.AgentStreamEvent> events =
                    main.runStream("START-MIXED").collectList()
                            .block(java.time.Duration.ofSeconds(60));
            assertNotNull(events, "PIPELINE 必须产出事件");
            java.util.List<String> results = new java.util.ArrayList<>();
            for (com.chua.common.support.ai.agent.AgentStreamEvent event : events) {
                if (event.getType() == com.chua.common.support.ai.agent.AgentStreamEvent.Type.TOOL_RESULT) {
                    results.add(event.getToolOutput() == null ? "" : event.getToolOutput());
                }
            }
            assertEquals(2, results.size(), "两个子 Agent 都要产出子结果: " + results);
            assertEquals(1, agyCalls.get(), "Antigravity 子 Agent 必须真实执行一轮");
            assertTrue(results.get(1).contains("ECHO<<"),
                    "第二个子 Agent 答复来自 Antigravity 适配器: " + results.get(1));
            assertTrue(results.get(1).contains(results.get(0)),
                    "前序 CLI 子 Agent 的输出必须作为 Antigravity 的输入: " + results.get(1));
        }
    }

    /**
     * ROUTER + 同一实现：主回合委派给同一实现的子 Agent，只调一个子 Agent。
     */
    @Test
    void routerDelegatesToSubAgentOfSameImplementation() {
        try (Agent main = newRecording(temp.resolve("main-state"))) {
            main.mode(AgentMode.ROUTER);
            main.subAgent(definition("researcher"));
            main.chatClient("researcher", new AgentBackedChatClient(
                    () -> newRecording(temp.resolve("sub-state")), "researcher"));

            AgentResponse response = main.run("分析这份季度报告");
            String output = response.getOutput() == null ? "" : response.getOutput();
            assertEquals("researcher", response.getSelectedAgent(),
                    "委派目标必须是 researcher");
            assertEquals("ROUTER", response.getMode());
            assertTrue(output.contains("PROMPT<<"), "子 Agent 答复必须返回: " + output);
            assertTrue(output.contains("分析这份季度报告"),
                    "委派输入是原始用户输入: " + output);
            // 主回合一次 + 委派的子回合一次。
            assertEquals(2, RecordingCliAgent.recordedSessions().size(),
                    "ROUTER 只调用一个子 Agent（主回合 + 子回合共两次进程）");
        }
    }

    /**
     * ROUTER + 不同实现：子 Agent 换成 Antigravity 适配器，仍按委派目标执行。
     */
    @Test
    void routerDelegatesToSubAgentOfDifferentImplementation() {
        AtomicInteger agyCalls = new AtomicInteger();
        try (Agent main = newRecording(temp.resolve("main-state"))) {
            main.mode(AgentMode.ROUTER);
            main.subAgent(definition("researcher"));
            main.chatClient("researcher", new AgentBackedChatClient(
                    () -> newScriptedAntigravity(temp.resolve("agy-state"), agyCalls), "researcher"));

            AgentResponse response = main.run("分析这份季度报告");
            String output = response.getOutput() == null ? "" : response.getOutput();
            assertEquals("researcher", response.getSelectedAgent());
            assertEquals(1, agyCalls.get(), "Antigravity 子 Agent 必须真实执行一轮");
            assertTrue(output.contains("ECHO<<"), "子 Agent 答复必须返回: " + output);
            assertTrue(output.contains("分析这份季度报告"),
                    "委派输入是原始用户输入: " + output);
        }
    }

    /* ---------------- fixtures ---------------- */

    /**
     * 构造一个子 Agent 定义。
     *
     * @param id 子 Agent 标识
     * @return 定义
     */
    private static AgentDefinition definition(String id) {
        return AgentDefinition.builder()
                .id(id).name(id).description(id + " sub agent")
                .build();
    }

    /**
     * 构造一个走假 CLI 的 CLI 适配器（同一实现的子 Agent 用它）。
     *
     * @param stateBase 状态根目录
     * @return Agent
     */
    private RecordingCliAgent newRecording(Path stateBase) {
        RecordingCliAgent agent = new RecordingCliAgent(
                Path.of(interpreter), fakeCli);
        agent.workspace(workspace.toString());
        agent.runtimeStateProvider(provider(stateBase));
        agent.chatClient(stubClient("stub-model"));
        return agent;
    }

    /**
     * 构造一个走假 agy 的 Antigravity 适配器（不同实现的子 Agent 用它）。
     *
     * @param stateBase 状态根目录
     * @param calls     调用计数
     * @return Agent
     */
    private ScriptedAntigravity newScriptedAntigravity(Path stateBase, AtomicInteger calls) {
        ScriptedAntigravity agent = new ScriptedAntigravity(Path.of(interpreter), fakeAgy, calls);
        agent.workspace(workspace.toString());
        agent.runtimeStateProvider(provider(stateBase));
        agent.chatClient(stubClient("gemini-3.1-pro-high"));
        return agent;
    }

    /**
     * 只提供渠道配置的 ChatClient（原生子进程自己发请求，本客户端不会被调用）。
     *
     * @param model 模型名
     * @return ChatClient
     */
    private static ChatClient stubClient(String model) {
        // 只承载渠道配置（模型 / 凭据）；原生子进程自己发请求，chatSync 不会被调用。
        return new ChatClient() {
            private final ChatClientSetting setting = ChatClientSetting.builder()
                    .provider("openai").model(model).appKey("stub-key").build();

            @Override
            public String chatSync(String prompt) {
                throw new UnsupportedOperationException("the native CLI performs the request");
            }

            @Override
            public ChatClientSetting getSetting() {
                return setting;
            }

            @Override
            public String getModel() {
                return model;
            }
        };
    }

    /**
     * 进程内状态 provider（同一 stateBase 下按命名空间隔离）。
     *
     * @param base 状态根目录
     * @return provider
     */
    private static AgentRuntimeStateProvider provider(Path base) {
        Map<String, String> sessions = new java.util.HashMap<>();
        return new AgentRuntimeStateProvider() {
            @Override
            public State open(String namespace) {
                try {
                    Path dir = Files.createDirectories(base.resolve(namespace));
                    String saved = sessions.get(namespace);
                    return new State() {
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
                            sessions.put(namespace, sessionId);
                        }
                    };
                } catch (IOException failure) {
                    throw new IllegalStateException(failure);
                }
            }
        };
    }

    /**
     * 返回第一个可用解释器。
     *
     * @return 绝对路径；没有返回 null
     */
    private static String firstWorkingInterpreter() {
        for (String candidate : List.of("python", "python3", "py")) {
            try {
                Process process = new ProcessBuilder(candidate, "-c", "import sys;print(sys.executable)")
                        .redirectErrorStream(true).start();
                String text = new String(process.getInputStream().readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8).trim();
                if (process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0 && !text.isEmpty()) {
                    Path path = Path.of(text);
                    if (Files.isRegularFile(path)) {
                        return path.toAbsolutePath().toString();
                    }
                }
            } catch (IOException | InterruptedException ignored) {
                // try the next candidate
            }
        }
        return null;
    }

    /**
     * 统计子串出现次数。
     *
     * @param text   文本
     * @param needle 子串
     * @return 次数
     */
    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    /**
     * 走假 agy 脚本的 Antigravity 适配器（生产 argv 之外的二进制替换）。
     */
    private static final class ScriptedAntigravity extends AntigravityAgent {

        /** 解释器。 */
        private final Path interpreter;

        /** 假 agy 脚本。 */
        private final Path script;

        /** 调用计数。 */
        private final AtomicInteger calls;

        /**
         * 构造。
         *
         * @param interpreter 解释器
         * @param script      脚本
         * @param calls       调用计数
         */
        private ScriptedAntigravity(Path interpreter, Path script, AtomicInteger calls) {
            this.interpreter = interpreter;
            this.script = script;
            this.calls = calls;
        }

        @Override
        protected List<String> command(Path binary, Channel channel, String nativeSession, Path stateDirectory) {
            calls.incrementAndGet();
            return List.of(interpreter.toString(), script.toString());
        }

        @Override
        protected Map<String, String> environment(Channel channel, Path stateDirectory) {
            // 让假脚本按 UTF-8 读写 stdin/stdout（Windows 默认代码页会把中文提示词弄乱）。
            return Map.of("PYTHONIOENCODING", "utf-8", "PYTHONUTF8", "1");
        }
    }
}
