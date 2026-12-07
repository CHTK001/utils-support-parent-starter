package com.chua.deeplearning.support.agent.cli.probe;

import com.chua.common.support.ai.agent.AgentDecisionConfig;
import com.chua.common.support.ai.agent.AgentPermissionPromptTool;
import com.chua.common.support.ai.agent.AgentTool;
import com.chua.common.support.ai.agent.DecisionsAgentTool;
import com.chua.common.support.ai.mcp.AgentToolMcpServer;
import com.chua.common.support.ai.mcp.McpClient;
import com.chua.common.support.ai.mcp.McpManager;
import com.chua.common.support.ai.mcp.McpToolCall;
import com.chua.common.support.ai.mcp.McpToolDescriptor;
import com.chua.common.support.ai.mcp.McpToolResult;
import com.chua.common.support.ai.chat.DecisionsClient;
import com.chua.common.support.ai.chat.DecisionQuestion;
import com.chua.common.support.ai.chat.DecisionsResult;
import com.chua.deeplearning.support.agent.AgentDecisionMcp;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 断言 CLI 适配器把宿主工具真的写进了 {@code --allowedTools} / {@code mcp_servers}。
 *
 * <p>这是「宿主工具能否被真实 CLI 调用」的前置条件：工具经 MCP 桥暴露，但原生 CLI
 * 只有在 argv 里显式放行该工具名（Claude 的 {@code --allowedTools}）或配置了服务端
 * （Codex 的 {@code mcp_servers.<name>.url}）时，模型才可能调用到。若漏了名字，
 * 表现是「工具注册了但模型永不调用」，从外面看就是功能失效。</p>
 *
 * <p>本探针直接调用 {@code command(..)} 检查真实 argv，不启动子进程、不联网。
 * {@code Channel} 是 protected 嵌套 record，本探针不在同一包，因此全程走反射。</p>
 *
 * @author CH
 */
public final class CliAllowedToolsProbe {

    private static final String AGENT_CLASS = "com.chua.deeplearning.support.agent.cli.AbstractCliAgent";

    private static int checks;

    private CliAllowedToolsProbe() {
    }

    /**
     * 入口。
     *
     * @param args 未使用
     * @throws Exception 探针失败
     */
    public static void main(String[] args) throws Exception {
        Path binary = Path.of("fake-binary.exe");

        claudeAllowedTools(binary);
        claudeNoBridgeHasNoAllowedTools(binary);
        claudePermissionPromptWhenRiskOn(binary);
        codexMcpServerRegistered(binary);
        codexNoBridgeHasEmptyMcpServers(binary);

        System.out.println("CLI_ALLOWEDTOOLS_PASS checks=" + checks);
    }

    // ==================== Claude Code ====================

    /** 注册宿主工具后，--allowedTools 必须逐个带上 mcp__chua_decision__<name>。 */
    private static void claudeAllowedTools(Path binary) throws Exception {
        Object agent = newAgent("com.chua.deeplearning.support.agent.cli.ClaudeCodeAgent");
        try {
            tool(agent, "read_report");
            tool(agent, "send_mail");
            mcpManager(agent, fakeMcp("issues", "list_issues", "close_issue"));
            decisionsClient(agent);
            decisionConfig(agent, new AgentDecisionConfig(true, false, true, false, 0.8d));
            openBridge(agent);

            List<String> argv = command(agent, binary);
            String allowed = valueOf(argv, "--allowedTools");
            check(allowed != null, "--allowedTools 参数存在");
            List<String> entries = split(allowed);
            check(entries.contains(AgentDecisionMcp.reference("read_report")),
                    "--allowedTools 含宿主 tool(read_report)，实际：" + entries);
            check(entries.contains(AgentDecisionMcp.reference("send_mail")),
                    "--allowedTools 含宿主 tool(send_mail)");
            check(entries.contains(AgentDecisionMcp.reference("list_issues")),
                    "--allowedTools 含 MCP 工具(list_issues)");
            check(entries.contains(AgentDecisionMcp.reference("close_issue")),
                    "--allowedTools 含 MCP 工具(close_issue)");
            check(entries.contains(AgentDecisionMcp.reference(DecisionsAgentTool.NAME)),
                    "--allowedTools 含决策工具");

            // --mcp-config 必须指向桥的真实端点，否则放行了名字也无从解析
            String mcpConfig = valueOf(argv, "--mcp-config");
            check(mcpConfig != null && mcpConfig.contains(AgentDecisionMcp.SERVER_NAME),
                    "--mcp-config 含服务名 " + AgentDecisionMcp.SERVER_NAME);
            check(mcpConfig != null && mcpConfig.contains("mcpServers"),
                    "--mcp-config 含 mcpServers 结构");
            String endpoint = bridgeEndpoint(agent);
            check(mcpConfig != null && endpoint != null && mcpConfig.contains(endpoint),
                    "--mcp-config 里的 url 就是桥端点（端点：" + endpoint + "）");
        } finally {
            closeBridge(agent);
            closeAgent(agent);
        }
    }

    /** 完全没有宿主工具/MCP/技能时，不应凭空生成 --allowedTools。 */
    private static void claudeNoBridgeHasNoAllowedTools(Path binary) throws Exception {
        Object agent = newAgent("com.chua.deeplearning.support.agent.cli.ClaudeCodeAgent");
        try {
            decisionConfig(agent, AgentDecisionConfig.disabled());
            openBridge(agent);
            List<String> argv = command(agent, binary);
            check(valueOf(argv, "--allowedTools") == null,
                    "无宿主工具时不生成 --allowedTools");
            String mcpConfig = valueOf(argv, "--mcp-config");
            check(mcpConfig != null && mcpConfig.contains("\"mcpServers\":{}"),
                    "无宿主工具时 mcpServers 为空对象（实际：" + mcpConfig + "）");
        } finally {
            closeBridge(agent);
            closeAgent(agent);
        }
    }

    /** 打开风险审批时，--permission-prompt-tool 要指向权限提示工具。 */
    private static void claudePermissionPromptWhenRiskOn(Path binary) throws Exception {
        Object agent = newAgent("com.chua.deeplearning.support.agent.cli.ClaudeCodeAgent");
        try {
            tool(agent, "run_shell");
            decisionConfig(agent, new AgentDecisionConfig(true, true, true, false, 0.8d));
            openBridge(agent);

            List<String> argv = command(agent, binary);
            String promptTool = valueOf(argv, "--permission-prompt-tool");
            check(AgentDecisionMcp.reference(AgentPermissionPromptTool.NAME).equals(promptTool),
                    "--permission-prompt-tool 指向权限提示工具（实际：" + promptTool + "）");
            check("auto".equals(valueOf(argv, "--permission-mode")),
                    "审批桥打开时 permission-mode=auto（实际："
                            + valueOf(argv, "--permission-mode") + "）");
            List<String> entries = split(valueOf(argv, "--allowedTools"));
            check(entries.contains(AgentDecisionMcp.reference("run_shell")),
                    "审批桥打开时仍放行宿主工具");
            check(entries.contains(AgentDecisionMcp.reference(AgentPermissionPromptTool.NAME)),
                    "审批桥打开时放行权限提示工具");
        } finally {
            closeBridge(agent);
            closeAgent(agent);
        }
    }

    // ==================== Codex CLI ====================

    /** 注册宿主工具后，mcp_servers 必须指向桥的真实端点 + bearer 环境变量。 */
    private static void codexMcpServerRegistered(Path binary) throws Exception {
        Object agent = newAgent("com.chua.deeplearning.support.agent.cli.CodexCliAgent");
        try {
            tool(agent, "read_report");
            decisionConfig(agent, new AgentDecisionConfig(true, false, true, false, 0.8d));
            openBridge(agent);

            List<String> argv = command(agent, binary);
            List<String> values = configValues(argv);
            String endpoint = bridgeEndpoint(agent);
            check(endpoint != null, "决策桥已启动并给出端点");
            String expectedUrl = "mcp_servers." + AgentDecisionMcp.SERVER_NAME
                    + ".url=\"" + endpoint + "\"";
            check(values.contains(expectedUrl),
                    "mcp_servers.<name>.url 指向桥端点（期望：" + expectedUrl + "）");
            String expectedToken = "mcp_servers." + AgentDecisionMcp.SERVER_NAME
                    + ".bearer_token_env_var=\"" + AgentDecisionMcp.BEARER_ENV + "\"";
            check(values.contains(expectedToken),
                    "mcp_servers.<name>.bearer_token_env_var 设置令牌变量（期望："
                            + expectedToken + "）");
        } finally {
            closeBridge(agent);
            closeAgent(agent);
        }
    }

    /** 无宿主工具时，mcp_servers 必须被重置为空，避免继承全局配置。 */
    private static void codexNoBridgeHasEmptyMcpServers(Path binary) throws Exception {
        Object agent = newAgent("com.chua.deeplearning.support.agent.cli.CodexCliAgent");
        try {
            decisionConfig(agent, AgentDecisionConfig.disabled());
            openBridge(agent);
            List<String> argv = command(agent, binary);
            List<String> values = configValues(argv);
            check(values.contains("mcp_servers={}"),
                    "无宿主工具时 mcp_servers 被重置为空（实际：" + values + "）");
            check(values.stream().noneMatch(v ->
                            v.startsWith("mcp_servers." + AgentDecisionMcp.SERVER_NAME + ".")),
                    "无宿主工具时不写具体 MCP 服务端");
        } finally {
            closeBridge(agent);
            closeAgent(agent);
        }
    }

    // ==================== 反射工具 ====================

    private static AgentTool simpleTool(String name) {
        return AgentTool.builder()
                .name(name)
                .description("探针工具 " + name)
                .parameters(Map.of("type", "object", "properties", Map.of()))
                .executor(args -> "ok:" + name)
                .build();
    }

    private static McpManager fakeMcp(String server, String... tools) {        List<McpToolDescriptor> descriptors = new ArrayList<>();
        for (String tool : tools) {
            descriptors.add(new McpToolDescriptor(tool, server, "探针 MCP 工具 " + tool,
                    Map.of("type", "object", "properties", Map.of())));
        }
        return new McpManager() {
            @Override
            public McpManager register(String name, McpClient client) {
                return this;
            }

            @Override
            public McpClient get(String name) {
                return null;
            }

            @Override
            public Map<String, McpClient> getAll() {
                return Map.of();
            }

            @Override
            public List<McpToolDescriptor> listAllTools() {
                return descriptors;
            }

            @Override
            public McpToolResult callTool(String serverName, McpToolCall toolCall) {
                return null;
            }

            @Override
            public void initAll() {
            }

            @Override
            public void closeAll() {
            }
        };
    }

    private static Object newAgent(String className) throws Exception {
        return Class.forName(className).getConstructor().newInstance();
    }

    private static void tool(Object agent, String name) throws Exception {
        Method method = Class.forName(AGENT_CLASS).getMethod("tool", AgentTool.class);
        method.invoke(agent, simpleTool(name));
    }

    private static void mcpManager(Object agent, McpManager manager) throws Exception {
        Method method = Class.forName(AGENT_CLASS).getMethod("mcpManager", McpManager.class);
        method.invoke(agent, manager);
    }

    /** 决策工具只在 client 非空时才产出，这里给一个永不调用的假实现。 */
    private static void decisionsClient(Object agent) throws Exception {
        Method method = Class.forName(AGENT_CLASS).getMethod("decisionsClient", DecisionsClient.class);
        method.invoke(agent, fakeDecisions());
    }

    private static DecisionsClient fakeDecisions() {
        return new DecisionsClient() {
            @Override
            public DecisionsResult decide(String input, List<DecisionQuestion> questions) {
                throw new UnsupportedOperationException("探针不调用决策模型");
            }
        };
    }

    private static void decisionConfig(Object agent, AgentDecisionConfig config) throws Exception {
        Method method = Class.forName(AGENT_CLASS).getMethod("decisionConfig", AgentDecisionConfig.class);
        method.invoke(agent, config);
    }

    private static void openBridge(Object agent) throws Exception {
        Method method = Class.forName(AGENT_CLASS).getDeclaredMethod("openDecisionToolServer", String.class);
        method.setAccessible(true);
        method.invoke(agent, "probe-agent");
    }

    private static void closeBridge(Object agent) throws Exception {
        Method method = Class.forName(AGENT_CLASS).getDeclaredMethod("closeDecisionToolServer");
        method.setAccessible(true);
        method.invoke(agent);
    }

    private static String bridgeEndpoint(Object agent) throws Exception {
        Method method = Class.forName(AGENT_CLASS).getDeclaredMethod("decisionToolServer");
        method.setAccessible(true);
        AgentToolMcpServer server = (AgentToolMcpServer) method.invoke(agent);
        return server == null ? null : server.endpoint();
    }

    private static void closeAgent(Object agent) {
        try {
            Class.forName(AGENT_CLASS).getMethod("close").invoke(agent);
        } catch (Exception ignored) {
            // 关闭失败不影响断言结论
        }
    }

    private static List<String> command(Object agent, Path binary) throws Exception {
        Class<?> agentClass = Class.forName(AGENT_CLASS);
        Class<?> channelClass = Class.forName(AGENT_CLASS + "$Channel");
        Constructor<?> channelCtor = channelClass.getDeclaredConstructor(
                String.class, String.class, String.class, String.class, long.class);
        channelCtor.setAccessible(true);
        Object channel = channelCtor.newInstance("probe-model", "probe-key",
                "http://127.0.0.1:1/v1", "probe-system", 30_000L);

        Method method = agentClass.getDeclaredMethod("command", Path.class, channelClass, String.class);
        method.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<String> argv = (List<String>) method.invoke(agent, binary, channel, null);
        return argv;
    }

    private static String valueOf(List<String> argv, String flag) {
        int index = argv.indexOf(flag);
        return index < 0 || index + 1 >= argv.size() ? null : argv.get(index + 1);
    }

    private static List<String> split(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return List.of(value.split(","));
    }

    private static List<String> configValues(List<String> argv) {
        List<String> values = new ArrayList<>();
        for (int index = 0; index < argv.size(); index++) {
            if ("--config".equals(argv.get(index)) && index + 1 < argv.size()) {
                values.add(argv.get(index + 1));
            }
        }
        return values;
    }

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
        checks++;
        System.out.println("PASS " + label);
    }
}
