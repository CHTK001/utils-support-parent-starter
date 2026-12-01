package com.chua.deeplearning.support.agent.cli;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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
@Spi("codex-cli")
public final class CodexCliAgent extends AbstractCliAgent {

    /** Creates an adapter without launching or installing the CLI. */
    public CodexCliAgent() {
        super("codex-cli", "codex");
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
     * @return native argv without prompt or credentials
     */
    @Override
    protected List<String> command(Path binary, Channel channel, String nativeSession) {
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
        config(argv, "model_providers.chua-channel.env_key", "CHUA_AGENT_API_KEY");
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
        argv.addAll(List.of("--config", "mcp_servers={}", "--config", "web_search=\"disabled\"",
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
        return Map.of("CHUA_AGENT_API_KEY", channel.key(),
                "CODEX_HOME", nativeHome.toString());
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
