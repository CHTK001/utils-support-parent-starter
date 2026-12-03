package com.chua.deeplearning.support.agent;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 进程外 Agent 运行时接入本进程决策工具的 MCP 配置口径。
 *
 * <p>opencode / Claude Code / Codex CLI 各自用不同字段声明 MCP 服务端，但服务名、
 * 鉴权头与工具引用格式必须一致，否则同一个桥在不同运行时上会被当成不同服务。
 * 本类把它们收敛到唯一来源，避免三处各写一份。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
public final class AgentDecisionMcp {

    /** MCP 服务名；同时作为 opencode 的 {@code mcp} 键、Codex 的 {@code mcp_servers} 键。 */
    public static final String SERVER_NAME = "chua_decision";

    /** Codex 读取 bearer 令牌的环境变量名。 */
    public static final String BEARER_ENV = "CHUA_AGENT_DECISION_TOKEN";

    /** 禁止实例化常量持有类。 */
    private AgentDecisionMcp() {
    }

    /**
     * Claude Code 引用 MCP 工具时使用的全名。
     *
     * @param toolName MCP 工具名
     * @return {@code mcp__<服务名>__<工具名>}
     */
    public static String reference(String toolName) {
        return "mcp__" + SERVER_NAME + "__" + toolName;
    }

    /**
     * opencode 的原生 {@code mcp} 条目（remote 传输）。
     *
     * @param url   MCP 端点
     * @param token 访问令牌
     * @return 可直接交给 {@code OpencodeProjectConfig#mcpServer} 的条目
     */
    public static Map<String, Object> opencodeServer(String url, String token) {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("type", "remote");
        spec.put("url", url);
        spec.put("headers", headers(token));
        return spec;
    }

    /**
     * Claude Code {@code --mcp-config} 中的 http 服务端条目。
     *
     * @param url   MCP 端点
     * @param token 访问令牌
     * @return 可直接序列化进 {@code mcpServers} 的条目
     */
    public static Map<String, Object> claudeServer(String url, String token) {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("type", "http");
        spec.put("url", url);
        spec.put("headers", headers(token));
        return spec;
    }

    /**
     * MCP 鉴权头。
     *
     * @param token 访问令牌
     * @return 头映射
     */
    static Map<String, Object> headers(String token) {
        Map<String, Object> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer " + token);
        return headers;
    }
}
