package com.chua.deeplearning.support.agent.cli;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.lang.json.JsonNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Optional Claude Code CLI Agent using the documented headless JSON protocol.
 *
 * <p>Any model identifier is passed through to the configured Anthropic-compatible
 * endpoint. API compatibility determines which channels the native CLI can use.
 * Host MCP, skills and HITL are not advertised by this read-only adapter.</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("claude-code")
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
     * @return individual CLI arguments
     */
    @Override
    protected List<String> command(Path binary, Channel channel, String nativeSession) {
        List<String> argv = arguments(binary, "--bare", "--safe-mode", "--restricted", "--print",
                "--output-format", "stream-json", "--verbose", "--include-partial-messages",
                "--permission-mode", "dontAsk", "--permission-prompts", "none",
                "--setting-sources", "", "--strict-mcp-config", "--mcp-config", "{\"mcpServers\":{}}",
                "--disable-slash-commands", "--no-chrome", "--tools", "Read,Glob,Grep",
                "--model", channel.model());
        if (nativeSession != null) {
            argv.addAll(List.of("--resume", nativeSession));
        }
        if (channel.system() != null && !channel.system().isBlank()) {
            argv.addAll(List.of("--append-system-prompt", channel.system()));
        }
        return argv;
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
        Map<String, String> environment = new HashMap<>(8);
        Path nativeHome = owned(stateDirectory, "claude-home");
        Files.createDirectories(nativeHome);
        environment.put("ANTHROPIC_API_KEY", channel.key());
        environment.put("CLAUDE_CONFIG_DIR", nativeHome.toString());
        environment.put("CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC", "1");
        if (channel.endpoint() != null && !channel.endpoint().isBlank()) {
            environment.put("ANTHROPIC_BASE_URL", channel.endpoint());
        }
        return environment;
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
