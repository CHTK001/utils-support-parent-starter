package com.chua.common.support.ai.agent;

/**
 * Agent 决策能力配置，独立于对话模型和运行时提供者。
 *
 * @param enabled 总开关
 * @param riskAssessment 是否使用决策客户端辅助工具风险审批
 * @param decisionTool 是否向模型提供通用决策工具
 * @param autoApproveHighRisk 是否允许高风险工具经决策模型批准；危险操作仍须人工确认
 * @param minimumConfidence 自动批准或拒绝所需的最低置信度，范围为 [0, 1]
 */
public record AgentDecisionConfig(boolean enabled, boolean riskAssessment, boolean decisionTool,
                                  boolean autoApproveHighRisk, double minimumConfidence) {

    /** 默认自动裁决置信度下限。 */
    private static final double DEFAULT_MINIMUM_CONFIDENCE = 0.80d;

    /**
     * 校验所有风险裁决共用的置信度范围。
     *
     * @throws IllegalArgumentException 置信度不是 [0, 1] 范围的有限数
     */
    public AgentDecisionConfig {
        if (!Double.isFinite(minimumConfidence) || minimumConfidence < 0d || minimumConfidence > 1d) {
            throw new IllegalArgumentException("minimumConfidence 必须为 [0, 1] 范围的有限数");
        }
    }

    /**
     * 返回关闭全部决策能力的配置。
     *
     * @return 禁用配置
     */
    public static AgentDecisionConfig disabled() {
        return new AgentDecisionConfig(false, false, false, false, DEFAULT_MINIMUM_CONFIDENCE);
    }

    /**
     * 返回兼容既有决策客户端行为的配置：启用风险审批，高风险仍需人工确认。
     *
     * @return 默认启用配置
     */
    public static AgentDecisionConfig defaults() {
        return new AgentDecisionConfig(true, true, false, false, DEFAULT_MINIMUM_CONFIDENCE);
    }
}
