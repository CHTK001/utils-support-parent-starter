package com.chua.deeplearning.support.agent.cli;

import com.chua.common.support.ai.agent.AgentDecisionConfig;
import com.chua.common.support.ai.agent.AgentPermissionPromptTool;
import com.chua.common.support.ai.agent.AgentTool;
import com.chua.common.support.ai.chat.DecisionsClient;
import com.chua.common.support.ai.mcp.AgentToolMcpServer;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonNode;
import com.chua.common.support.utils.StringUtils;
import com.chua.deeplearning.support.agent.AgentDecisionMcp;
import com.chua.common.support.spi.annotations.Spi;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Optional Google Antigravity CLI ({@code agy}) Agent.
 *
 * <p>Uses the documented headless protocol: the prompt is sent on stdin as a
 * {@code stream-json} user event, native events are NDJSON ({@code init},
 * {@code step_update}, {@code result}), and the conversation UUID is resumed
 * with {@code --conversation}. Antigravity authenticates through the OS keyring
 * ({@code agy} sign-in), so the channel key is not forwarded.</p>
 *
 * <p>Host tools (including {@code ai_decision} when decision tools are enabled)
 * are exposed through the shared in-process MCP bridge, declared in the
 * workspace {@code .agents/mcp_config.json} that Antigravity CLI loads. That
 * file is written per turn and restored afterwards, so a user's own server
 * entries are preserved. Skills registered via {@code skill(..)} travel the
 * same bridge.</p>
 *
 * <p>Not claimed: {@code shell-control} (the CLI has no flag to disable its
 * command tool, and permissions are user settings) and {@code native-read-only}
 * ({@code --sandbox} restricts the terminal, it is not a read-only workspace
 * guarantee).</p>
 *
 * <p>The class is not final so a deployment (or the adapter test) can substitute
 * the native executable while keeping the documented argv, stdin payload and
 * event parsing.</p>
 *
 * @author CH
 * @since 4.0.0.54
 */
@Spi(value = "antigravity", order = -100)
public class AntigravityAgent extends AbstractCliAgent {

    /** Workspace MCP configuration loaded by Antigravity CLI. */
    private static final String WORKSPACE_MCP = ".agents/mcp_config.json";

    /** Adapter diagnostics; never logs prompts, tokens or credentials. */
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(AntigravityAgent.class);

    /** Last written MCP file, restored after the turn. */
    private Path injectedMcpFile;

    /** Original MCP file content, or null when the file did not exist. */
    private String previousMcpText;

    /** Creates an adapter without launching or installing the CLI. */
    public AntigravityAgent() {
        super("antigravity", "agy");
    }

    /**
     * Declares only capabilities this adapter really implements.
     *
     * @return immutable capability names
     */
    @Override
    public Set<String> supportedFeatures() {
        Set<String> features = new LinkedHashSet<>(super.supportedFeatures());
        // 无原生关闭命令工具的开关（权限由用户 settings 决定），也不提供只读工作区沙箱。
        features.remove("shell-control");
        features.remove("native-read-only");
        // 决策工具经进程内 MCP 桥以 eager 工具下发（与 claude-code / codex-cli 同口径）。
        features.add("decision-tool");
        features.add("decision-risk");
        return Set.copyOf(features);
    }

    /**
     * 在通用决策工具之后追加权限提示工具（桥内 eager 下发，模型需要审批时调用）。
     *
     * @param agentId Agent 标识
     * @param client  决策客户端，可为 null
     * @param config  生效的决策配置
     * @return 本轮要暴露的工具
     */
    @Override
    protected List<AgentTool> decisionTools(String agentId, DecisionsClient client, AgentDecisionConfig config) {
        List<AgentTool> tools = new ArrayList<>(super.decisionTools(agentId, client, config));
        if (config != null && config.enabled() && config.riskAssessment()) {
            tools.add(AgentPermissionPromptTool.create(agentId, riskAdjudicator()));
        }
        return tools;
    }

    /**
     * Antigravity signs in through the OS keyring; a channel key is not used.
     *
     * @return false
     */
    @Override
    protected boolean requiresChannelKey() {
        return false;
    }

    /**
     * Resolves a native npm layout instead of running the {@code agy.cmd} wrapper.
     *
     * @param npmDirectory directory containing the PATH wrapper
     * @return native executable, or null
     */
    @Override
    protected Path npmExecutable(Path npmDirectory) {
        Path modules = npmDirectory.resolve("node_modules");
        for (Path binary : List.of(
                modules.resolve("@google/antigravity-cli/bin/agy.exe"),
                modules.resolve("antigravity-cli/bin/agy.exe"),
                modules.resolve("@google/antigravity/bin/agy.exe"))) {
            if (Files.isRegularFile(binary)) {
                return binary;
            }
        }
        return null;
    }

    /**
     * Builds a headless streaming invocation.
     *
     * @param binary        native executable
     * @param channel       channel model and endpoint
     * @param nativeSession conversation UUID, or null
     * @param stateDirectory isolated native state root
     * @return argv without the prompt or credentials
     */
    @Override
    protected List<String> command(Path binary, Channel channel, String nativeSession, Path stateDirectory) {
        List<String> argv = arguments(binary, "--input-format", "stream-json",
                "--output-format", "stream-json");
        if (nativeSession != null) {
            argv.addAll(List.of("--conversation", nativeSession));
        }
        if (!channel.model().isBlank()) {
            // Headless mode fails loudly on an unknown slug instead of silently
            // falling back, so the channel model must be a real `agy models` slug.
            argv.addAll(List.of("--model", channel.model()));
        }
        if (Boolean.getBoolean("deeplearning.cli.antigravity.skip-permissions")) {
            // 默认沿用用户的权限设置：无审批时高风险工具会被软拒绝，而不是自动放行。
            argv.add("--dangerously-skip-permissions");
        }
        if (Boolean.getBoolean("deeplearning.cli.antigravity.sandbox")) {
            argv.add("--sandbox");
        }
        return argv;
    }

    /**
     * Wraps the prompt as the documented {@code stream-json} user event.
     *
     * @param input   prompt with recalled memory
     * @param channel channel snapshot
     * @return single-line JSON user event
     */
    @Override
    protected String stdinPayload(String input, Channel channel) {
        String content = input;
        if (channel.system() != null && !channel.system().isBlank()) {
            content = channel.system() + "\n\n" + input;
        }
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("content", content);
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("event", "user");
        event.put("message", message);
        return Json.toJson(event);
    }

    /**
     * Supplies only the configured proxy; authentication stays with the CLI.
     *
     * @param channel        channel snapshot
     * @param stateDirectory isolated session namespace
     * @return child-only environment
     */
    @Override
    protected Map<String, String> environment(Channel channel, Path stateDirectory) {
        return new LinkedHashMap<>(proxyEnvironment(channel));
    }

    /**
     * Declares this turn's in-process MCP bridge in the workspace configuration.
     *
     * @param workspaceDirectory authorized workspace
     * @param stateDirectory     isolated native state root
     * @param channel            channel snapshot
     * @throws IOException configuration could not be written
     */
    @Override
    protected void beforeNativeTurn(Path workspaceDirectory, Path stateDirectory, Channel channel) throws IOException {
        AgentToolMcpServer bridge = decisionToolServer();
        if (bridge == null) {
            return;
        }
        Path file = workspaceDirectory.resolve(WORKSPACE_MCP);
        String original = Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8) : null;
        Map<String, Object> root = parseObject(original);
        Map<String, Object> servers = asMap(root.get("mcpServers"));
        Map<String, Object> entry = new LinkedHashMap<>();
        // Antigravity 远程 MCP 只支持 Streamable HTTP，字段名为 serverUrl（url 亦可）。
        entry.put("serverUrl", bridge.endpoint());
        entry.put("headers", Map.of("Authorization", "Bearer " + bridge.token()));
        // 默认懒加载：模型只看到工具名，调用前还要读 schema 文件并经 call_mcp_tool 转发。
        // 桥里的工具数量有限且都需要直连（ai_decision / 宿主 tool、skill），
        // 逐个标 eager，模型可直接调用 mcp_<server>_<tool>，与其它适配器行为一致。
        Map<String, Object> eager = new LinkedHashMap<>();
        for (String name : bridge.toolNames()) {
            eager.put(name, Map.of("eager", true));
        }
        entry.put("tools", eager);
        servers.put(AgentDecisionMcp.SERVER_NAME, entry);
        root.put("mcpServers", servers);
        Files.createDirectories(file.getParent());
        Files.writeString(file, Json.toJson(root), StandardCharsets.UTF_8);
        injectedMcpFile = file;
        previousMcpText = original;
    }

    /**
     * Restores the workspace MCP configuration when it still holds our entry.
     *
     * @param workspaceDirectory authorized workspace
     */
    @Override
    protected void afterNativeTurn(Path workspaceDirectory) {
        Path file = injectedMcpFile;
        if (file == null) {
            return;
        }
        injectedMcpFile = null;
        String original = previousMcpText;
        previousMcpText = null;
        try {
            if (!Files.isRegularFile(file)) {
                return;
            }
            Map<String, Object> root = parseObject(Files.readString(file, StandardCharsets.UTF_8));
            Map<String, Object> servers = asMap(root.get("mcpServers"));
            Object ours = servers.remove(AgentDecisionMcp.SERVER_NAME);
            if (ours == null) {
                // 其他会话已经改写过这份文件，交给它们维护。
                return;
            }
            if (original != null) {
                // 只回滚本会话改动：保留其他会话/用户新增的条目。
                Map<String, Object> base = parseObject(original);
                Map<String, Object> baseServers = asMap(base.get("mcpServers"));
                baseServers.putAll(servers);
                base.put("mcpServers", baseServers);
                Files.writeString(file, Json.toJson(base), StandardCharsets.UTF_8);
            } else if (servers.isEmpty()) {
                Files.deleteIfExists(file);
            } else {
                root.put("mcpServers", servers);
                Files.writeString(file, Json.toJson(root), StandardCharsets.UTF_8);
            }
        } catch (IOException | RuntimeException failure) {
            LOG.debug("[antigravity] MCP 配置回滚失败: {}", failure.getMessage());
        }
    }

    /**
     * Parses one Antigravity headless event.
     *
     * @param protocol per-turn parser
     * @param event    native event
     */
    @Override
    protected void parse(CliAgentProtocol protocol, JsonNode event) {
        protocol.antigravity(event);
    }

    /**
     * Accumulates this turn's answer text for long-term memory.
     *
     * @param event native event
     * @param sink  answer accumulator
     */
    @Override
    protected void collectAnswerText(JsonNode event, StringBuilder sink) {
        String type = textOf(event, "event");
        if ("step_update".equals(type)) {
            JsonNode step = event.get("step_update");
            if (step != null && "agent_response".equals(textOf(step, "step_type"))) {
                String delta = textOf(step, "text_delta");
                if (!delta.isEmpty()) {
                    sink.append(delta);
                }
            }
        } else if ("result".equals(type) && sink.length() == 0) {
            JsonNode result = event.get("result");
            String response = result == null ? "" : textOf(result, "response");
            if (!response.isEmpty()) {
                sink.append(response);
            }
        }
    }

    /**
     * Accumulates usage and tool calls for the budget fuse.
     *
     * @param event       native event
     * @param toolCalls   tool call counter
     * @param totalTokens token counter
     */
    @Override
    protected void accumulateUsage(JsonNode event, java.util.concurrent.atomic.AtomicLong toolCalls,
                                   java.util.concurrent.atomic.AtomicLong totalTokens) {
        String type = textOf(event, "event");
        JsonNode usage = null;
        if ("step_update".equals(type)) {
            JsonNode step = event.get("step_update");
            if (step == null) {
                return;
            }
            usage = step.get("usage");
            if ("tool".equals(textOf(step, "step_type")) && "DONE".equals(textOf(step, "state"))) {
                toolCalls.incrementAndGet();
            }
        } else if ("result".equals(type)) {
            JsonNode result = event.get("result");
            usage = result == null ? null : result.get("usage");
        }
        if (usage != null && usage.isObject()) {
            long input = longOf(usage, "input_tokens");
            long output = longOf(usage, "output_tokens");
            if (input > 0 || output > 0) {
                totalTokens.addAndGet(input + output);
            }
        }
    }

    /**
     * Reads an object field without representing absence as {@code "null"}.
     *
     * @param node parent
     * @param key  field name
     * @return text or empty string
     */
    private static String textOf(JsonNode node, String key) {
        if (node == null) {
            return "";
        }
        JsonNode value = node.get(key);
        return value == null || value.isNull() || value.isMissingValue() ? "" : value.toStringValue();
    }

    /**
     * Reads a bounded non-negative token count.
     *
     * @param node usage object
     * @param key  field name
     * @return count, 0 when absent
     */
    private static long longOf(JsonNode node, String key) {
        JsonNode value = node.get(key);
        if (value == null || value.isNull() || value.isMissingValue()) {
            return 0L;
        }
        try {
            return Math.max(0L, value.toLongValue());
        } catch (RuntimeException failure) {
            return 0L;
        }
    }

    /**
     * Parses JSON text into a mutable map; invalid input yields an empty map.
     *
     * @param text JSON text, may be null
     * @return mutable object map
     */
    private static Map<String, Object> parseObject(String text) {
        if (StringUtils.isBlank(text)) {
            return new LinkedHashMap<>();
        }
        try {
            Object value = Json.parse(text).toValue(Map.class);
            return value instanceof Map<?, ?> map ? asMap(map) : new LinkedHashMap<>();
        } catch (RuntimeException failure) {
            return new LinkedHashMap<>();
        }
    }

    /**
     * Copies an arbitrary map into a mutable string-keyed map.
     *
     * @param value source map, may be null
     * @return mutable copy
     */
    private static Map<String, Object> asMap(Object value) {
        Map<String, Object> copy = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) {
            map.forEach((key, item) -> {
                if (key != null) {
                    copy.put(String.valueOf(key), item);
                }
            });
        }
        return copy;
    }
}
