package com.chua.common.support.ai.agent;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从 Agent 事件流中解析 ROUTER 实际选中的子 Agent。
 *
 * <p>agentscope 的 ROUTER 通过 {@code agent_spawn} 工具委派子 Agent，不会回填
 * {@link AgentResponse#getSelectedAgent()}；工具名在 {@code TOOL_START} 事件上，
 * 参数（含 {@code agent_id}）在后续 {@code KIND_TOOL_ARGS} 的 trace 片段中分片下发。
 * 本工具把同一 {@code agent_spawn} 调用的参数片段拼起来再取 {@code agent_id}。</p>
 *
 * @author CH
 * @since 4.0.0.55
 */
public final class AgentRoutingTrace {

    /** agentscope 用于委派子 Agent 的工具名。 */
    public static final String SPAWN_TOOL = "agent_spawn";

    /** 参数片段中提取 agent_id 的表达式。 */
    private static final Pattern AGENT_ID = Pattern.compile("\"agent_id\"\\s*:\\s*\"([^\"]+)\"");

    private AgentRoutingTrace() {
    }

    /**
     * 解析事件流中 {@code agent_spawn} 的 {@code agent_id}。
     *
     * @param events 流式事件（可为 null）
     * @return 选中的子 Agent 标识；未发生委派时返回 null
     */
    public static String selectedAgent(List<AgentStreamEvent> events) {
        if (events == null || events.isEmpty()) {
            return null;
        }
        StringBuilder arguments = new StringBuilder();
        for (AgentStreamEvent event : events) {
            if (event == null || event.getType() != AgentStreamEvent.Type.TRACE) {
                continue;
            }
            AgentTrace trace = event.getTrace();
            if (trace == null
                    || !AgentTrace.KIND_TOOL_ARGS.equals(trace.getKind())
                    || !SPAWN_TOOL.equals(trace.getToolName())
                    || trace.getText() == null) {
                continue;
            }
            arguments.append(trace.getText());
        }
        Matcher matcher = AGENT_ID.matcher(arguments);
        return matcher.find() ? matcher.group(1) : null;
    }
}
