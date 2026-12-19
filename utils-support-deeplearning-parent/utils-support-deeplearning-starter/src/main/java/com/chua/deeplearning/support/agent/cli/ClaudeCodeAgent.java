package com.chua.deeplearning.support.agent.cli;

import com.chua.common.support.ai.agent.AgentDecisionConfig;
import com.chua.common.support.ai.agent.AgentPermissionPromptTool;
import com.chua.common.support.ai.agent.AgentTool;
import com.chua.common.support.ai.chat.DecisionsClient;
import com.chua.common.support.ai.mcp.AgentToolMcpServer;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.lang.json.JsonNode;
import com.chua.deeplearning.support.agent.AgentDecisionMcp;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Optional Claude Code CLI Agent using the documented headless JSON protocol.
 *
 * <p>Any model identifier is passed through to the configured Anthropic-compatible
 * endpoint. API compatibility determines which channels the native CLI can use.
 * Skills and host HITL are not advertised; the AI decision tool and the AI-assisted
 * approval callback are exposed through an in-process MCP bridge owned by this adapter.</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi(value = "claude-code", order = -100)
public final class ClaudeCodeAgent extends AbstractCliAgent {

    /** Creates an adapter without launching or installing the CLI. */
    public ClaudeCodeAgent() {
        super("claude-code", "claude");
    }

    /**
     * Finds an npm native Windows binary without evaluating its shell wrapper.
     *
     * @param npmDirectory directory containing claude.cmd
     * @return installed native executable, or null
     */
    @Override
    protected Path npmExecutable(Path npmDirectory) {
        Path binary = npmDirectory.resolve("node_modules/@anthropic-ai/claude-code/bin/claude.exe");
        return Files.isRegularFile(binary) ? binary : null;
    }

    /**
     * Uses explicit read-only tools without discovery or interactive approvals.
     *
     * @param binary native executable
     * @param channel explicit channel
     * @param nativeSession previous native UUID
     * @param stateDirectory isolated native state root
     * @return individual CLI arguments
     */
    @Override
    protected List<String> command(Path binary, Channel channel, String nativeSession, Path stateDirectory) {
        requireNativeAuthentication(channel);
        AgentToolMcpServer bridge = decisionToolServer();
        // 只有真正挂了审批回调工具时才把权限提示交给宿主管；
        // 否则保持“非交互、全部自动拒绝”，避免出现无人应答的提示。
        // auto 只在原生判定为有风险时升级到 --permission-prompt-tool：
        // 普通读取仍走原生快速路径，不会为每次 Read 都产生一次审批请求。
        boolean approvalBridge = bridge != null && decisionConfig().riskAssessment();
        // 不能使用 --bare / --safe-mode：前者跳过 --mcp-config，后者直接禁用 MCP servers，
        // 进程内 MCP 桥（决策工具、宿主 tool/skill）会整体失效，模型侧看不到任何桥接工具。
        // 隔离改由 --setting-sources user + --strict-mcp-config + 隔离的 CLAUDE_CONFIG_DIR
        // 实现（三者已在下方与 environment() 中设置）。
        List<String> argv = arguments(binary, "--restricted", "--print",
                "--output-format", "stream-json", "--verbose", "--include-partial-messages",
                "--permission-mode", approvalBridge ? "auto" : "dontAsk",
                "--permission-prompts", approvalBridge ? "host" : "none",
                // 空字符串会被解析器当成“缺值”，把下一个参数吞成 setting source（实测报
                // Invalid setting source: --strict-mcp-config）。显式只读 user，配合隔离的
                // CLAUDE_CONFIG_DIR 即可既不读工作区 project/local 设置，又不破坏参数解析。
                "--setting-sources", "user", "--strict-mcp-config", "--mcp-config", mcpConfigFile(bridge, stateDirectory),
                "--disable-slash-commands", "--no-chrome", "--tools", "Read,Glob,Grep",
                "--model", channel.model());
        if (approvalBridge) {
            argv.addAll(List.of("--permission-prompt-tool",
                    AgentDecisionMcp.reference(AgentPermissionPromptTool.NAME)));
        }
        if (bridge != null) {
            // 决策工具属于平台能力，不应再走一次审批（否则每次调用都要多付一次裁决）；
            // --tools 只限制内置工具集，MCP 工具靠 allowedTools 放行。
            //
            // 白名单必须以桥实际暴露的工具为准：桥里除了 tool(..)/skill(..) 注册的宿主工具，
            // 还并入了 McpManager 与 SkillManager 的工具。只遍历 tools() 会漏掉后两类——
            // 模型在 tools/list 里看得见，dontAsk 模式下调用却被拒，表现为「工具存在但永不生效」。
            // 同理也不能无条件放行 ai_decision：决策工具未启用时它并不在桥上。
            List<String> allowed = new ArrayList<>();
            for (String exposed : bridge.toolNames()) {
                allowed.add(AgentDecisionMcp.reference(exposed));
            }
            if (approvalBridge) {
                // 权限提示工具经 --permission-prompt-tool 指定，需在白名单里额外放行。
                allowed.add(AgentDecisionMcp.reference(AgentPermissionPromptTool.NAME));
            }
            if (!allowed.isEmpty()) {
                argv.addAll(List.of("--allowedTools", String.join(",", allowed)));
            }
        }
        if (nativeSession != null) {
            argv.addAll(List.of("--resume", nativeSession));
        }
        if (channel.system() != null && !channel.system().isBlank()) {
            argv.addAll(List.of("--append-system-prompt", channel.system()));
        }
        return argv;
    }

    /**
     * 声明真实接通的决策能力：决策工具经进程内 MCP 桥提供，风险审批经
     * {@code --permission-prompt-tool} 回调同一个裁决器。
     *
     * @return 能力集合
     */
    @Override
    public Set<String> supportedFeatures() {
        Set<String> features = new LinkedHashSet<>(super.supportedFeatures());
        features.add("decision-tool");
        features.add("decision-risk");
        return Set.copyOf(features);
    }

    /**
     * 在通用决策工具之上追加权限提示工具。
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
     * Writes the {@code --mcp-config} JSON into the isolated native state and returns its path.
     *
     * <p>必须传文件路径而不是内联 JSON：本机启动链会在重新解析参数时丢掉内联 JSON 的引号，
     * 原生 CLI 会把 {@code {mcpServers:{}}} 当成文件路径并报 "MCP config file not found"。</p>
     *
     * @param bridge 进程内 MCP 桥，可为 null
     * @param stateDirectory isolated native state root
     * @return absolute config file path
     */
    private String mcpConfigFile(AgentToolMcpServer bridge, Path stateDirectory) {
        Map<String, Object> servers = new LinkedHashMap<>();
        if (bridge != null) {
            servers.put(AgentDecisionMcp.SERVER_NAME,
                    AgentDecisionMcp.claudeServer(bridge.endpoint(), bridge.token()));
        }
        Path file = owned(stateDirectory, "mcp-config.json");
        try {
            Files.write(file, Json.toJson(Map.of("mcpServers", servers)).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to write the claude MCP config", e);
        }
        return file.toAbsolutePath().normalize().toString();
    }

    /**
     * Supplies channel authentication only to a child with private conversation
     * state, bypassing native account and keychain discovery.
     *
     * @param channel explicit channel
     * @param stateDirectory isolated session namespace
     * @return isolated environment
     */
    @Override
    protected Map<String, String> environment(Channel channel, Path stateDirectory) throws IOException {
        requireNativeAuthentication(channel);
        Map<String, String> environment = new HashMap<>(proxyEnvironment(channel));
        Path nativeHome = owned(stateDirectory, "claude-home");
        Files.createDirectories(nativeHome);
        String authHeader = authenticationHeader(channel);
        if ("Authorization".equalsIgnoreCase(authHeader)) {
            environment.put("ANTHROPIC_AUTH_TOKEN", channel.headers().get(authHeader).substring("Bearer ".length()));
        } else {
            environment.put("ANTHROPIC_API_KEY", authHeader == null ? channel.key() : channel.headers().get(authHeader));
        }
        if (!channel.headers().isEmpty()) {
            environment.put("ANTHROPIC_CUSTOM_HEADERS", channel.headers().entrySet().stream()
                    .map(header -> header.getKey() + ": " + header.getValue())
                    .collect(java.util.stream.Collectors.joining("\n")));
        }
        environment.put("CLAUDE_CONFIG_DIR", nativeHome.toString());
        environment.put("CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC", "1");
        if (channel.endpoint() != null && !channel.endpoint().isBlank()) {
            String base = channel.endpoint();
            while (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }
            if (base.endsWith("/v1")) {
                base = base.substring(0, base.length() - 3);
            }
            environment.put("ANTHROPIC_BASE_URL", base);
        }
        return environment;
    }

    /** @param channel selected channel @throws UnsupportedOperationException when native authentication cannot express the override */
    private void requireNativeAuthentication(Channel channel) {
        String header = authenticationHeader(channel);
        if (header == null) {
            return;
        }
        String value = channel.headers().get(header);
        if (!("x-api-key".equalsIgnoreCase(header) && value != null && !value.isBlank())
                && !("Authorization".equalsIgnoreCase(header) && value != null
                && value.startsWith("Bearer ") && !value.substring("Bearer ".length()).isBlank())) {
            throw unsupported("the configured authentication header or prefix; Claude Code accepts X-Api-Key or Authorization: Bearer");
        }
    }

    /** @param channel selected channel @return authentication override with explicit extra-header precedence */
    private String authenticationHeader(Channel channel) {
        if (channel.authHeader() != null) {
            return channel.authHeader();
        }
        if (channel.headers().containsKey("Authorization")) {
            return "Authorization";
        }
        return channel.headers().containsKey("X-Api-Key") ? "X-Api-Key" : null;
    }

    /**
     * Parses one documented Claude stream-json event.
     *
     * @param protocol per-turn parser
     * @param event native event
     */
    @Override
    protected void parse(CliAgentProtocol protocol, JsonNode event) {
        protocol.claude(event);
    }
}
