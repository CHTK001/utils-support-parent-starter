package com.chua.deeplearning.support.agent.cli;

import com.chua.common.support.ai.agent.AgentDecisionConfig;
import com.chua.common.support.ai.agent.AgentPermissionPromptTool;
import com.chua.common.support.ai.agent.AgentTool;
import com.chua.common.support.ai.chat.DecisionsClient;
import com.chua.common.support.ai.mcp.AgentToolMcpServer;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonNode;
import com.chua.deeplearning.support.agent.AgentDecisionMcp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Optional Codex exec CLI Agent with a channel-selected model and endpoint.
 *
 * <p>Codex uses the Responses wire protocol. A model from any provider can be
 * selected when its configured gateway implements that protocol. No model-name
 * check couples this executor to GPT. Native sessions are selected by exact UUID,
 * never by a global "last conversation" shortcut.</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi(value = "codex-cli", order = -100)
public final class CodexCliAgent extends AbstractCliAgent {

    /** Creates an adapter without launching or installing the CLI. */
    public CodexCliAgent() {
        super("codex-cli", "codex");
    }

    /**
     * 声明真实接通的决策能力。
     *
     * <p>{@code decision-tool}：通用决策工具经进程内 MCP 桥暴露。{@code decision-risk}：
     * 风险裁决器同样经 MCP 桥暴露为 {@code ai_permission_decision} 工具——{@code codex exec}
     * 是非交互运行，没有宿主审批回调（改 {@code approval_policy} 会破坏非交互语义），
     * 因此风险审批不走原生审批通道，而是由模型在需要审批时调用该工具，裁决器按
     * 平台统一 {@link com.chua.common.support.ai.agent.AgentRiskAdjudicator} 判定，
     * {@code CONFIRM_REQUIRED} / 异常 / 空裁决一律失败关闭为 deny。</p>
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
     * 在通用决策工具之上追加风险审批工具。
     *
     * <p>与 claude-code 的 {@code --permission-prompt-tool} 回调不同，codex 的审批工具
     * 只是进程内 MCP 桥上的一个普通工具：模型在需要审批时调用它，裁决器当场给出
     * allow / deny，不需要人应答；无法当场确认的（{@code CONFIRM_REQUIRED}）失败关闭为
     * deny。非交互语义不因本工具改变。</p>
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
     * Resolves known npm native layouts instead of invoking codex.cmd.
     *
     * @param npmDirectory directory containing codex.cmd
     * @return native executable, or null
     */
    @Override
    protected Path npmExecutable(Path npmDirectory) {
        boolean arm = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT).contains("aarch64")
                || System.getProperty("os.arch", "").toLowerCase(Locale.ROOT).contains("arm64");
        String platform = arm ? "win32-arm64" : "win32-x64";
        String target = arm ? "aarch64-pc-windows-msvc" : "x86_64-pc-windows-msvc";
        Path root = npmDirectory.resolve("node_modules/@openai/codex");
        for (Path binary : List.of(
                root.resolve("node_modules/@openai/codex-" + platform + "/vendor/" + target + "/bin/codex.exe"),
                root.resolve("node_modules/@openai/codex-" + platform + "/vendor/" + target + "/codex/codex.exe"),
                root.resolve("vendor/" + target + "/codex/codex.exe"))) {
            if (Files.isRegularFile(binary)) {
                return binary;
            }
        }
        return null;
    }

    /**
     * Builds a noninteractive read-only invocation with isolated native tools.
     *
     * @param binary native executable
     * @param channel channel model and endpoint
     * @param nativeSession exact native UUID or null
     * @param stateDirectory isolated native state root
     * @return native argv without prompt or credentials
     */
    @Override
    protected List<String> command(Path binary, Channel channel, String nativeSession, Path stateDirectory) {
        List<String> argv = arguments(binary, "exec");
        if (nativeSession != null) {
            argv.addAll(List.of("resume", nativeSession));
        }
        argv.addAll(List.of("--json", "--ignore-user-config", "--ignore-rules", "--skip-git-repo-check",
                "--model", channel.model()));
        config(argv, "approval_policy", "never");
        config(argv, "sandbox_mode", "read-only");
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            // The isolated CODEX_HOME has no elevated sandbox runner provisioned;
            // the unelevated restricted-token backend works without it and keeps
            // sandbox_mode=read-only as the write boundary.
            config(argv, "windows.sandbox", "unelevated");
        }
        config(argv, "model_provider", "chua-channel");
        config(argv, "model_providers.chua-channel.name", "Agent channel");
        if (usesNativeApiKey(channel)) {
            config(argv, "model_providers.chua-channel.env_key", "CHUA_AGENT_API_KEY");
        }
        int headerIndex = 0;
        for (String header : channel.headers().keySet()) {
            config(argv, "model_providers.chua-channel.env_http_headers." + Json.toJson(header),
                    "CHUA_AGENT_HTTP_HEADER_" + headerIndex++);
        }
        // Codex 0.172 removed the chat wire API; responses is the only supported value.
        config(argv, "model_providers.chua-channel.wire_api", "responses");
        String catalog = System.getProperty("deeplearning.cli.codex-cli.model-catalog");
        if (catalog != null && !catalog.isBlank()) {
            // Optional model catalog for custom gateways; without it Codex may
            // fall back to metadata that has no tool support.
            config(argv, "model_catalog_json", catalog);
        }
        config(argv, "model_providers.chua-channel.base_url",
                channel.endpoint() == null || channel.endpoint().isBlank()
                        ? "https://api.openai.com/v1" : channel.endpoint());
        // Codex performs file reads through command_execution. Keep its own shell
        // available under sandbox_mode=read-only so a read-only agent can still
        // inspect the workspace; writes remain denied by the sandbox.
        argv.addAll(List.of("--config", "features.shell_tool=true"));
        for (String feature : List.of("unified_exec", "js_repl", "code_mode",
                "multi_agent", "multi_agent_v2", "hooks", "plugins", "browser_use", "computer_use",
                "image_generation", "codex_apps_mcp_2026_07_28",
                "memories", "remote_control", "daemon_auto_start")) {
            argv.addAll(List.of("--config", "features." + feature + "=false"));
        }
        // 先清空 MCP 服务表再按需登记本进程的决策工具桥；顺序颠倒会把刚登记的条目清掉。
        argv.addAll(List.of("--config", "mcp_servers={}"));
        AgentToolMcpServer bridge = decisionToolServer();
        if (bridge != null) {
            config(argv, "mcp_servers." + AgentDecisionMcp.SERVER_NAME + ".url", bridge.endpoint());
            config(argv, "mcp_servers." + AgentDecisionMcp.SERVER_NAME + ".bearer_token_env_var",
                    AgentDecisionMcp.BEARER_ENV);
        }
        argv.addAll(List.of("--config", "web_search=\"disabled\"",
                "--config", "agents.enabled=false", "--config", "apps._default.enabled=false",
                "--config", "notify=[]",
                "--config", "shell_environment_policy.inherit=\"none\"",
                "--config", "features.skip_host_skill_discovery=true"));
        if (channel.system() != null && !channel.system().isBlank()) {
            config(argv, "developer_instructions", channel.system());
        }
        // Codex 0.172 rejects a lone "-" positional; without a prompt it reads stdin.
        return argv;
    }

    /**
     * Encodes a TOML string value as a single argv element.
     *
     * <p>Codex 0.172 splits a double-quoted multi-word value at spaces after the
     * Windows argument round-trip. JSON string escaping is valid TOML basic-string
     * escaping, and replacing literal spaces with {@code \u0020} keeps the value in
     * one argv token while TOML decodes them back to spaces. This also handles
     * apostrophes, quotes, newlines and the {@code '''} delimiter.</p>
     *
     * @param argv destination argument list
     * @param key trusted configuration key
     * @param value arbitrary string value
     */
    private static void config(List<String> argv, String key, String value) {
        argv.addAll(List.of("--config", key + "=" + Json.toJson(value).replace(" ", "\\u0020")));
    }

    /**
     * Provides only the selected channel's credential in a private native home.
     *
     * @param channel channel snapshot
     * @param stateDirectory isolated session namespace
     * @return child-only environment
     */
    @Override
    protected Map<String, String> environment(Channel channel, Path stateDirectory) throws IOException {
        Path nativeHome = owned(stateDirectory, "codex-home");
        Files.createDirectories(nativeHome);
        Map<String, String> environment = new LinkedHashMap<>(proxyEnvironment(channel));
        if (usesNativeApiKey(channel)) {
            environment.put("CHUA_AGENT_API_KEY", channel.key());
        }
        AgentToolMcpServer bridge = decisionToolServer();
        if (bridge != null) {
            environment.put(AgentDecisionMcp.BEARER_ENV, bridge.token());
        }
        environment.put("CODEX_HOME", nativeHome.toString());
        int headerIndex = 0;
        for (String value : channel.headers().values()) {
            environment.put("CHUA_AGENT_HTTP_HEADER_" + headerIndex++, value);
        }
        return environment;
    }

    /** @param channel explicit channel @return whether native bearer authentication is not overridden */
    private boolean usesNativeApiKey(Channel channel) {
        return channel.authHeader() == null && !channel.headers().containsKey("Authorization");
    }

    /**
     * Parses one documented Codex exec JSON event.
     *
     * @param protocol per-turn parser
     * @param event native event
     */
    @Override
    protected void parse(CliAgentProtocol protocol, JsonNode event) {
        protocol.codex(event);
    }
}
