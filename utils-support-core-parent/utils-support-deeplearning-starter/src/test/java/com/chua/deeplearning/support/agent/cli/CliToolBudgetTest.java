package com.chua.deeplearning.support.agent.cli;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentBudget;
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
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * CLI 预算的门户回归测试：工具调用必须按原生事件里的 {@code tool_use} 块计数。
 *
 * <p>回归背景：Claude 的 stream-json 事件类型是 {@code assistant}，工具调用在
 * {@code message.content[].type=tool_use} 块里；只按事件类型统计会让
 * {@code maxToolCalls} 恒为 0、预算永不熔断（实测连调 3 次未停）。本用例用假 CLI
 * 吐两个 {@code tool_use} 块，断言 {@code maxToolCalls=1} 时本轮被中止。</p>
 *
 * @author CH
 */
class CliToolBudgetTest {

    /** 解释器系统属性（RecordingCliAgent 的 provider 标识）。 */
    private static final String BIN = "deeplearning.cli.session-probe.bin";

    /** 临时目录。 */
    @TempDir
    Path temp;

    /** 工作区。 */
    private Path workspace;

    /** 假 CLI 脚本。 */
    private Path script;

    /** Python 解释器。 */
    private static String interpreter;

    /**
     * 准备解释器、工作区与脚本。
     *
     * @throws IOException 目录创建失败
     */
    @BeforeEach
    void setUp() throws IOException {
        if (interpreter == null) {
            interpreter = firstWorkingInterpreter();
        }
        assumeTrue(interpreter != null, "python is not installed; the fake CLI cannot run");
        workspace = Files.createDirectories(temp.resolve("ws"));
        script = Path.of("src", "test", "resources", "agent-cli", "fake-cli.py").toAbsolutePath();
        assertTrue(Files.isRegularFile(script), "fake-cli.py missing: " + script);
        System.setProperty(BIN, interpreter);
        RecordingCliAgent.reset();
    }

    /** 清理系统属性。 */
    @AfterEach
    void tearDown() {
        System.clearProperty(BIN);
    }

    /**
     * 无预算时同一脚本正常完成（对照，证明计数不改变正常回合）。
     */
    @Test
    void toolUseBlocksRunNormallyWithoutBudget() {
        try (Agent agent = newAgent()) {
            String output = agent.run("MODE=tool-blocks").getOutput();
            assertNotNull(output, "无预算时必须有答复");
            assertTrue(output.contains("TOOL_BLOCKS_DONE"),
                    "脚本应正常完成: " + output);
        }
    }

    /**
     * maxToolCalls=1 但原生事件里有两个 tool_use 块 → 本轮必须熔断。
     */
    @Test
    void fusesWhenToolUseBlocksExceedMaxToolCalls() {
        try (Agent agent = newAgent()) {
            agent.budget(new AgentBudget(0, 0, 0, 1, 0, 0));
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> agent.run("MODE=tool-blocks"),
                    "两个 tool_use 块超过 maxToolCalls=1，必须中止本轮");
            String message = String.valueOf(failure.getMessage());
            assertTrue(message.contains("上限") || message.toLowerCase().contains("budget"),
                    "熔断原因必须可读: " + message);
        }
    }

    /* ---------------- fixtures ---------------- */

    /**
     * 新建走假脚本的 CLI 适配器。
     *
     * @return Agent
     */
    private Agent newAgent() {
        RecordingCliAgent agent = new RecordingCliAgent(Path.of(interpreter), script);
        agent.workspace(workspace.toString());
        agent.chatClient(stubClient());
        return agent;
    }

    /**
     * 只承载渠道配置的 ChatClient。
     *
     * @return ChatClient
     */
    private static ChatClient stubClient() {
        return new ChatClient() {
            private final ChatClientSetting setting = ChatClientSetting.builder()
                    .provider("openai").model("stub-model").appKey("stub-key").build();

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
                return "stub-model";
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
                        StandardCharsets.UTF_8).trim();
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
