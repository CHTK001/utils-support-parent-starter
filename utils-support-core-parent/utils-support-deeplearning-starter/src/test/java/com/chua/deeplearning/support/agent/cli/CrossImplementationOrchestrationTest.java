package com.chua.deeplearning.support.agent.cli;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentDefinition;
import com.chua.common.support.ai.agent.AgentMode;
import com.chua.common.support.ai.agent.AgentStreamEvent;
import com.chua.common.support.ai.chat.AgentBackedChatClient;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 主从跨实现编排：主 Agent 用 CLI 适配器（假脚本，确定性），子 Agent 用
 * opencode-server（真实引擎，仅在已安装 opencode 二进制时运行）。
 *
 * <p>覆盖两种子 Agent 角色：① 同实现（CLI 主子），用于对照；② 跨实现
 * （CLI 主 + opencode-server 子），断言 PIPELINE 结构与子进程真实执行。
 * opencode 未安装时整组跳过，不伪造结果。</p>
 *
 * @author CH
 */
class CrossImplementationOrchestrationTest {

    /** CLI 适配器的二进制系统属性。 */
    private static final String CLI_BIN = "deeplearning.cli.session-probe.bin";

    /** opencode 二进制目录的系统属性（目录 + 可执行文件名）。 */
    private static final String OPENCODE_DIR = "deeplearning.cli.opencode.dir";

    /** 临时工作目录。 */
    @TempDir
    Path temp;

    /** 工作区。 */
    private Path workspace;

    /** 假 CLI 脚本。 */
    private Path fakeCli;

    /** Python 解释器。 */
    private static String interpreter;

    /**
     * 准备解释器、工作区与假脚本。
     *
     * @throws IOException 工作区创建失败
     */
    @BeforeEach
    void setUp() throws IOException {
        if (interpreter == null) {
            interpreter = firstWorkingInterpreter();
        }
        assumeTrue(interpreter != null, "python is not installed; the fake CLI cannot run");
        workspace = Files.createDirectories(temp.resolve("ws"));
        fakeCli = Path.of("src", "test", "resources", "agent-cli", "fake-cli.py").toAbsolutePath();
        assertTrue(Files.isRegularFile(fakeCli), "fake-cli.py missing: " + fakeCli);
        System.setProperty(CLI_BIN, interpreter);
        RecordingCliAgent.reset();
    }

    /** 清理系统属性。 */
    @AfterEach
    void tearDown() {
        System.clearProperty(CLI_BIN);
    }

    /**
     * PIPELINE：CLI 主子（对照）。
     */
    @Test
    void pipelineWithCliSubAgents() {
        try (Agent main = newCliAgent(temp.resolve("main-state"))) {
            main.mode(AgentMode.PIPELINE);
            main.subAgent(definition("first"));
            main.subAgent(definition("second"));
            main.chatClient("first", new AgentBackedChatClient(
                    () -> newCliAgent(temp.resolve("first-state")), "first"));
            main.chatClient("second", new AgentBackedChatClient(
                    () -> newCliAgent(temp.resolve("second-state")), "second"));

            List<AgentStreamEvent> events = main.runStream("CLI-CHAIN")
                    .collectList().block(java.time.Duration.ofMinutes(2));
            assertPipelined(events, "CLI-CHAIN");
        }
    }

    /**
     * PIPELINE：CLI 主 + opencode-server 子（跨实现）。
     */
    @Test
    void pipelineWithOpenCodeSubAgent() {
        Agent probe = Agent.create("opencode-server");
        assumeTrue(probe.available(),
                "opencode binary is not installed; the cross-implementation case is skipped");
        probe.close();

        try (Agent main = newCliAgent(temp.resolve("main-state"))) {
            main.mode(AgentMode.PIPELINE);
            main.subAgent(definition("first"));
            main.subAgent(definition("second"));
            main.chatClient("first", new AgentBackedChatClient(
                    () -> newCliAgent(temp.resolve("first-state")), "first"));
            main.chatClient("second", new AgentBackedChatClient(
                    () -> newOpenCodeAgent(temp.resolve("opencode-state")), "second"));

            List<AgentStreamEvent> events = main.runStream("MIXED-CHAIN")
                    .collectList().block(java.time.Duration.ofMinutes(5));
            assertPipelined(events, "MIXED-CHAIN");
        }
    }

    /* ---------------- fixtures ---------------- */

    /**
     * 断言 PIPELINE 结构：第 2 个子任务输入 == 第 1 个子任务输出。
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
     * CLI 适配器（假脚本）。
     *
     * @param stateBase 状态根
     * @return Agent
     */
    private RecordingCliAgent newCliAgent(Path stateBase) {
        RecordingCliAgent agent = new RecordingCliAgent(Path.of(interpreter), fakeCli);
        agent.workspace(workspace.toString());
        agent.runtimeStateProvider(provider(stateBase));
        agent.chatClient(stubClient("stub-model"));
        return agent;
    }

    /**
     * opencode-server 适配器（真实引擎）。
     *
     * @param stateBase 状态根
     * @return Agent
     */
    private Agent newOpenCodeAgent(Path stateBase) {
        Agent agent = Agent.create("opencode-server");
        agent.workspace(workspace.toString());
        agent.runtimeStateProvider(provider(stateBase));
        agent.chatClient(stubClient("agnes-3.0-flash"));
        return agent;
    }

    /**
     * 子 Agent 定义。
     *
     * @param id 标识
     * @return 定义
     */
    private static AgentDefinition definition(String id) {
        return AgentDefinition.builder().id(id).name(id).description(id).build();
    }

    /**
     * 只承载渠道配置的 ChatClient。
     *
     * @param model 模型
     * @return ChatClient
     */
    private static ChatClient stubClient(String model) {
        return new ChatClient() {
            private final ChatClientSetting setting = ChatClientSetting.builder()
                    .provider("openai").model(model).appKey("stub-key").build();

            @Override
            public String chatSync(String prompt) {
                throw new UnsupportedOperationException("the native runtime performs the request");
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
     * 进程内状态 provider。
     *
     * @param base 状态根
     * @return provider
     */
    private static com.chua.common.support.ai.agent.AgentRuntimeStateProvider provider(Path base) {
        Map<String, String> sessions = new java.util.HashMap<>();
        return namespace -> {
            try {
                Path dir = Files.createDirectories(base.resolve(namespace));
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
                        sessions.put(namespace, sessionId);
                    }
                };
            } catch (IOException failure) {
                throw new IllegalStateException(failure);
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
                String text = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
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
}
