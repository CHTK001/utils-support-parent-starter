package com.chua.common.support.ai.agent;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.utils.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 把宿主审批规则包装成「权限提示工具」，供原生 CLI 的非交互审批回调使用。
 *
 * <p>Claude Code 的 {@code --permission-prompt-tool} 会在需要人工批准时回调一个 MCP 工具，
 * 期望工具返回 {@code {"behavior":"allow"}} 或 {@code {"behavior":"deny","message":...}}。
 * 本类把那套协议翻译到平台统一的 {@link AgentRiskAdjudicator} 上：风险分级仍由
 * {@link ToolRiskPolicy} 决定，裁决仍由同一个裁决器（含 AI 决策）给出，不另写一套判据。</p>
 *
 * <p><b>失败关闭</b>：裁决器抛异常、返回 {@code null}、给出 {@link AgentRiskDecision.Verdict#DENY}
 * 或 {@link AgentRiskDecision.Verdict#CONFIRM_REQUIRED} 时一律回 {@code deny}。
 * {@code CONFIRM_REQUIRED} 无法在非交互进程里升级成人机对话，因此按「拒绝并说明需人工确认」
 * 处理，绝不静默放行。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
public final class AgentPermissionPromptTool {

    /** 工具名；作为 MCP 工具暴露时由服务名加前缀。 */
    public static final String NAME = "ai_permission_decision";

    /** 待审批工具名的参数键。 */
    private static final String TOOL_NAME = "tool_name";

    /** 待审批工具入参的参数键。 */
    private static final String TOOL_INPUT = "input";

    /** 禁止实例化工厂。 */
    private AgentPermissionPromptTool() {
    }

    /**
     * 创建权限提示工具。
     *
     * @param agentId    发起审批的 Agent 标识，可为 null
     * @param adjudicator 审批裁决器；为 null 时一律拒绝
     * @return 可供 MCP 暴露的工具
     */
    public static AgentTool create(String agentId, AgentRiskAdjudicator adjudicator) {
        return AgentTool.builder()
                .name(NAME)
                .description("审批一次工具调用是否放行。返回 {\"behavior\":\"allow\"} 或 "
                        + "{\"behavior\":\"deny\",\"message\":\"原因\"}；危险操作与需要人工确认的操作一律拒绝。")
                .parameters(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                TOOL_NAME, Map.of("type", "string", "description", "待审批的工具名"),
                                TOOL_INPUT, Map.of("type", "object", "description", "待审批工具入参")),
                        "required", java.util.List.of(TOOL_NAME),
                        "additionalProperties", true))
                .executor(arguments -> decide(agentId, adjudicator, arguments))
                .build();
    }

    /**
     * 执行一次审批翻译。
     *
     * @param agentId     发起审批的 Agent 标识
     * @param adjudicator 审批裁决器
     * @param arguments   工具参数
     * @return Claude 权限提示协议要求的 JSON 文本
     */
    private static String decide(String agentId, AgentRiskAdjudicator adjudicator, Map<String, Object> arguments) {
        Object rawName = arguments == null ? null : arguments.get(TOOL_NAME);
        String toolName = rawName instanceof String text ? text.trim() : null;
        if (StringUtils.isBlank(toolName)) {
            return Json.toJson(deny("审批请求缺少工具名"));
        }
        String evidence = evidence(arguments.get(TOOL_INPUT));
        String level = ToolRiskPolicy.classify(toolName, evidence);
        AgentRiskDecision decision;
        try {
            decision = adjudicator == null ? null
                    : adjudicator.adjudicate(AgentRiskRequest.of(agentId, toolName, evidence, level));
        } catch (RuntimeException failure) {
            return Json.toJson(deny("审批规则执行失败，已拒绝: "
                    + (StringUtils.isBlank(failure.getMessage()) ? failure.getClass().getSimpleName()
                    : failure.getMessage())));
        }
        if (decision == null) {
            return Json.toJson(deny("审批规则未给出结论，已拒绝"));
        }
        if (decision.verdict() == AgentRiskDecision.Verdict.ALLOW) {
            Map<String, Object> allow = new LinkedHashMap<>();
            allow.put("behavior", "allow");
            return Json.toJson(allow);
        }
        String reason = StringUtils.isBlank(decision.reason()) ? "未说明原因" : decision.reason();
        if (decision.verdict() == AgentRiskDecision.Verdict.CONFIRM_REQUIRED) {
            return Json.toJson(deny("需要人工确认（" + reason + "）；当前为非交互运行，已按失败关闭拒绝"));
        }
        return Json.toJson(deny(reason));
    }

    /**
     * 把工具入参压成便于分级的文本。
     *
     * @param value 原始入参
     * @return 文本证据；缺失时为空串
     */
    private static String evidence(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof String text) {
            return text;
        }
        try {
            return Json.toJson(value);
        } catch (RuntimeException ignored) {
            return String.valueOf(value);
        }
    }

    /**
     * 构造拒绝结果。
     *
     * @param message 拒绝原因
     * @return Claude 权限提示协议响应
     */
    private static Map<String, Object> deny(String message) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("behavior", "deny");
        response.put("message", message);
        return response;
    }
}
