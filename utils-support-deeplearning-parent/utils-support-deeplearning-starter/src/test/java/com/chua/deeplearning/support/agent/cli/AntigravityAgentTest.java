package com.chua.deeplearning.support.agent.cli;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentResponse;
import com.chua.common.support.ai.agent.AgentStreamEvent;
import com.chua.common.support.ai.agent.AgentTool;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonNode;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Antigravity CLI ({@code agy}) adapter test through the {@link Agent} portal.
 *
 * <p>Only the external binary is substituted: a Python script that speaks the
 * documented headless stream-json protocol (one {@code user} event on stdin,
 * NDJSON {@code init}/{@code step_update}/{@code result} on stdout). Everything
 * under test is the production adapter: argv construction, stdin payload,
 * protocol parsing, usage accounting and workspace MCP injection/restore.</p>
 *
 * @author CH
 */
class AntigravityAgentTest {

    /** System property the adapter reads for an explicit binary path. */
    private static final String BIN_PROPERTY = "deeplearning.cli.antigravity.bin";

    /** Marker the fake CLI echoes back for the injected system prompt. */
    private static final String SYSTEM_MARKER = "SYSTEM_MARKER_AGY";

    /** Conversation UUID printed by the fake CLI. */
    private static final String SESSION = "0b6f3c4e-1111-4222-8333-944455556666";

    /** Isolated workspace for one test. */
    @TempDir
    Path workspace;

    /** Python interpreter, or null when the machine has none. */
    private static String interpreter;

    /** True when the fake CLI can be executed on this machine. */
    private boolean executable;

    /** Resolves the interpreter once per JVM. */
    @BeforeEach
    void prepareInterpreter() {
        if (interpreter == null) {
            interpreter = firstWorkingInterpreter();
        }
        executable = interpreter != null;
        assumeTrue(executable, "python is not installed; the fake agy binary cannot run");
        System.setProperty(BIN_PROPERTY, interpreter);
    }

    /** Removes the explicit binary override so other tests keep PATH discovery. */
    @AfterEach
    void clearBinaryOverride() {
        System.clearProperty(BIN_PROPERTY);
        System.clearProperty("deeplearning.cli.antigravity.skip-permissions");
    }

    /**
     * Host-side compression rebuilds the prompt from its own transcript: once the
     * threshold is reached the older turn becomes a summary block and the native
     * conversation is not resumed.
     */
    @Test
    void compressesHostHistoryAcrossTurns() {
        ScriptedAntigravityAgent agent = newAgent();
        try {
            agent.compressionConfig(com.chua.common.support.ai.agent.AgentCompressionConfig.builder()
                    .enabled(true)
                    .contextCompressionThreshold(2)
                    .retainMessages(1)
                    .build());
            agent.sessionId("business-compress");
            String first = agent.run("TURN_ONE").getOutput();
            assertTrue(first.contains("TURN_ONE"), "first turn prompt: " + first);
            assertFalse(first.contains("【早期对话摘要】"), "no summary before threshold: " + first);

            String second = agent.run("TURN_TWO").getOutput();
            assertTrue(second.contains("TURN_TWO"), "second turn prompt: " + second);

            String third = agent.run("TURN_THREE").getOutput();
            assertTrue(third.contains("【早期对话摘要】"), "third turn must compress: " + third);
            assertTrue(third.contains("TURN_THREE"), "current turn stays in prompt: " + third);
            assertFalse(agent.lastArgv().contains("--conversation"),
                    "compressed mode must not resume the native conversation: " + agent.lastArgv());
        } finally {
            agent.close();
        }
    }

    /**
     * The adapter declares exactly the capabilities it implements: decision tools
     * are bridged, while shell control and read-only sandboxing are not claimed.
     */
    @Test
    void declaresDecisionCapabilitiesWithoutShellControl() {
        ScriptedAntigravityAgent agent = newAgent();
        try {
            java.util.Set<String> features = agent.supportedFeatures();
            assertTrue(features.contains("decision-tool"), "decision-tool: " + features);
            assertTrue(features.contains("decision-risk"), "decision-risk: " + features);
            assertFalse(features.contains("shell-control"), "shell-control must not be claimed: " + features);
            assertFalse(features.contains("native-read-only"), "native-read-only must not be claimed: " + features);
        } finally {
            agent.close();
        }
    }

    /**
     * Documented headless argv: stream-json on both directions, the pinned model
     * slug, and no skip-permissions unless explicitly enabled.
     */
    @Test
    void buildsDocumentedHeadlessArguments() throws IOException {
        ScriptedAntigravityAgent agent = newAgent();
        try {
            agent.run("只回复 OK");
            List<String> argv = agent.lastArgv();
            assertTrue(containsPair(argv, "--input-format", "stream-json"), "input-format: " + argv);
            assertTrue(containsPair(argv, "--output-format", "stream-json"), "output-format: " + argv);
            assertTrue(containsPair(argv, "--model", "gemini-3.1-pro-high"), "model: " + argv);
            assertFalse(argv.contains("--dangerously-skip-permissions"),
                    "permissions must stay with the user settings by default");

            System.setProperty("deeplearning.cli.antigravity.skip-permissions", "true");
            agent.run("只回复 OK");
            assertTrue(agent.lastArgv().contains("--dangerously-skip-permissions"),
                    "explicit opt-in must reach argv: " + agent.lastArgv());
        } finally {
            agent.close();
        }
    }

    /**
     * The prompt travels as a JSON {@code user} event on stdin, and the channel
     * system prompt is part of that single content field.
     */
    @Test
    void sendsUserEventOnStdinWithSystemPrompt() {
        ScriptedAntigravityAgent agent = newAgent();
        try {
            String answer = agent.run("PING-42").getOutput();
            assertTrue(answer.contains("ECHO<<"), "fake CLI must echo the stdin content: " + answer);
            assertTrue(answer.contains("PING-42"), "prompt must reach stdin: " + answer);
            assertTrue(answer.contains(SYSTEM_MARKER), "system prompt must reach stdin: " + answer);
            assertFalse(answer.contains("\"event\":\"user\""),
                    "the stdin envelope must not leak into the answer: " + answer);
        } finally {
            agent.close();
        }
    }

    /**
     * Streaming deltas are concatenated in order and the terminal result carries
     * the documented token counters.
     */
    @Test
    void streamsDeltasAndReportsUsage() {
        ScriptedAntigravityAgent agent = newAgent();
        try {
            List<AgentStreamEvent> events = agent.runStream("PING-42").collectList().block();
            assertNotNull(events, "stream must complete");
            StringBuilder text = new StringBuilder();
            boolean complete = false;
            for (AgentStreamEvent event : events) {
                if (event.getType() == AgentStreamEvent.Type.REASONING_DELTA && event.getDelta() != null) {
                    text.append(event.getDelta());
                }
                if (event.getType() == AgentStreamEvent.Type.COMPLETE) {
                    complete = true;
                }
            }
            assertTrue(complete, "COMPLETE event is required");
            assertTrue(text.toString().contains("PING-42"), "deltas: " + text);
            assertTrue(text.toString().contains(SYSTEM_MARKER), "deltas must carry system prompt: " + text);

            AgentResponse response = agent.run("MODE=tool PING-42");
            assertNotNull(response.getUsage(), "usage must be reported");
            assertEquals(100, response.getUsage().getInputTokens());
            assertEquals(50, response.getUsage().getOutputTokens());
            assertEquals(3, response.getUsage().getCacheTokens());
            assertTrue(response.getOutput().contains("PING-42"), "tool turn output: " + response.getOutput());
        } finally {
            agent.close();
        }
    }

    /**
     * A terminal ERROR result fails the turn with the native reason instead of an
     * empty successful answer.
     */
    @Test
    void failsTurnOnTerminalErrorResult() {
        ScriptedAntigravityAgent agent = newAgent();
        try {
            IllegalStateException failure = org.junit.jupiter.api.Assertions.assertThrows(
                    IllegalStateException.class, () -> agent.run("MODE=fail PING-42"));
            assertTrue(String.valueOf(failure.getMessage()).contains("not signed in"),
                    "native reason must be surfaced: " + failure.getMessage());
        } finally {
            agent.close();
        }
    }

    /**
     * A saved conversation UUID is resumed with {@code --conversation} on the next
     * turn of the same business session.
     */
    @Test
    void resumesConversationByNativeId() {
        ScriptedAntigravityAgent agent = newAgent();
        try {
            agent.sessionId("business-1");
            agent.run("first");
            assertFalse(agent.lastArgv().contains("--conversation"), "first turn must not resume");
            agent.run("second");
            assertTrue(containsPair(agent.lastArgv(), "--conversation", SESSION),
                    "second turn must resume the native conversation: " + agent.lastArgv());
        } finally {
            agent.close();
        }
    }

    /**
     * Host tools are injected into the workspace {@code .agents/mcp_config.json}
     * as eager remote tools, and the file is restored after the turn.
     */
    @Test
    void injectsAndRestoresWorkspaceMcpConfig() throws IOException {
        Path file = workspace.resolve(".agents").resolve("mcp_config.json");
        Files.createDirectories(file.getParent());
        String original = "{\"mcpServers\":{\"user-server\":{\"command\":\"node\",\"args\":[\"x.js\"]}}}";
        Files.writeString(file, original, StandardCharsets.UTF_8);

        ScriptedAntigravityAgent agent = newAgent();
        try {
            agent.tool(AgentTool.builder()
                    .name("probe_ping")
                    .description("returns PONG")
                    .executor(args -> "PONG")
                    .build());
            String answer = agent.run("PING-42").getOutput();
            int start = answer.indexOf("MCP<<");
            int end = answer.indexOf(">>", start);
            assertTrue(start >= 0 && end > start, "fake CLI must echo the workspace config: " + answer);
            JsonNode injected = Json.parse(answer.substring(start + 5, end));
            JsonNode entry = injected.get("mcpServers").get("chua_decision");
            assertNotNull(entry, "bridge entry must be injected: " + injected);
            assertEquals("true", String.valueOf(entry.get("tools").get("probe_ping").get("eager").toStringValue()));
            assertTrue(entry.get("serverUrl").toStringValue().startsWith("http://127.0.0.1:"),
                    "remote MCP must use serverUrl: " + entry);

            JsonNode restored = Json.parse(Files.readString(file, StandardCharsets.UTF_8));
            assertNotNull(restored.get("mcpServers").get("user-server"), "user entry must survive");
            assertTrue(restored.get("mcpServers").get("chua_decision") == null
                            || restored.get("mcpServers").get("chua_decision").isMissingValue(),
                    "the bridge entry must be removed after the turn");
        } finally {
            agent.close();
        }
    }

    /* ---------------- helpers ---------------- */

    /** Creates the scripted adapter bound to the fake agy script. */
    private ScriptedAntigravityAgent newAgent() {
        Path script = Path.of("src", "test", "resources", "agent-cli", "fake-agy.py")
                .toAbsolutePath().normalize();
        assertTrue(Files.isRegularFile(script), "fake agy script missing: " + script);
        ScriptedAntigravityAgent agent = new ScriptedAntigravityAgent(interpreter, script);
        agent.chatClient(configOnlyClient());
        agent.workspace(workspace.toString());
        return agent;
    }

    /**
     * Configuration-only client: the native CLI performs the request, the adapter
     * reads model/endpoint/system from this setting.
     */
    private static ChatClient configOnlyClient() {
        return new ChatClient() {
            private final ChatClientSetting setting = ChatClientSetting.builder()
                    .provider("google")
                    .model("gemini-3.1-pro-high")
                    .system(SYSTEM_MARKER)
                    .build();

            @Override
            public String chatSync(String prompt) {
                throw new UnsupportedOperationException("the native CLI performs the request");
            }

            @Override
            public ChatClientSetting getSetting() {
                return setting;
            }
        };
    }

    /** Returns the first interpreter that answers {@code --version}, as an absolute path. */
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

    /** @return true when argv holds {@code key} immediately followed by {@code value} */
    private static boolean containsPair(List<String> argv, String key, String value) {
        int index = argv.indexOf(key);
        return index >= 0 && index + 1 < argv.size() && value.equals(argv.get(index + 1));
    }

    /**
     * Antigravity adapter that keeps the production argv and runs the fake script.
     */
    private static final class ScriptedAntigravityAgent extends AntigravityAgent {

        /** Interpreter used to run the fake script. */
        private final String interpreter;

        /** Fake agy script. */
        private final Path script;

        /** Production argv of the last turn. */
        private volatile List<String> lastArgv = List.of();

        /**
         * Creates the scripted adapter.
         *
         * @param interpreter python command
         * @param script      fake agy script
         */
        private ScriptedAntigravityAgent(String interpreter, Path script) {
            this.interpreter = interpreter;
            this.script = script;
        }

        /** @return production argv built for the last turn */
        private List<String> lastArgv() {
            return lastArgv;
        }

        @Override
        protected List<String> command(Path binary, Channel channel, String nativeSession, Path stateDirectory) {
            lastArgv = List.copyOf(super.command(binary, channel, nativeSession, stateDirectory));
            return List.of(interpreter, script.toString());
        }
    }
}
