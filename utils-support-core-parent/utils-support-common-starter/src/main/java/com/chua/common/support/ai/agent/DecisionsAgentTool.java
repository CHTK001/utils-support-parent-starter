package com.chua.common.support.ai.agent;

import com.chua.common.support.ai.chat.DecisionQuestion;
import com.chua.common.support.ai.chat.DecisionsClient;
import com.chua.common.support.ai.chat.DecisionsResult;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.utils.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 各 Agent 运行时共用的决策工具，直接调用独立于对话模型的决策客户端。
 *
 * <p>支持是非、多选一、有序分级三种决策，不持有或关闭客户端的生命周期。
 * 该工具只返回决策证据，不批准其他工具调用，也不替代风险审批。</p>
 */
public final class DecisionsAgentTool {

    /** 决策工具的保留名称。 */
    public static final String NAME = "ai_decision";

    /** 单次工具调用中决策问题的名称。 */
    private static final String QUESTION_NAME = "decision";

    /** 禁止实例化工具工厂。 */
    private DecisionsAgentTool() {
    }

    /**
     * 创建独立的决策工具；客户端不可用时执行明确失败。
     *
     * @param client 调用方持有的决策客户端，可以为 null
     * @return 可供运行时注册的工具
     */
    public static AgentTool create(DecisionsClient client) {
        return AgentTool.builder()
                .name(NAME)
                .description("使用配置的决策模型对上下文做是非判断(noul)、多选一(choice)或有序分级(score)。"
                        + "返回模型、概率、置信度和拒绝信息；本工具不会批准其他工具或执行操作。")
                .parameters(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "input", Map.of("type", "string", "description", "用于判断的事实与上下文"),
                                "instructions", Map.of("type", "string", "description", "需要模型判断的问题"),
                                "type", Map.of("type", "string", "enum", List.of("noul", "choice", "score")),
                                "choices", Map.of("type", "object", "additionalProperties", Map.of("type", "string"),
                                        "description", "choice 必填，选项标识到选项说明的映射"),
                                "levels", Map.of("type", "array", "items", Map.of("type", "string"),
                                        "minItems", DecisionQuestion.MIN_LEVELS,
                                        "maxItems", DecisionQuestion.MAX_LEVELS,
                                        "description", "score 必填，从低到高排列的等级说明")),
                        "required", List.of("input", "instructions", "type"),
                        "additionalProperties", false))
                .executor(arguments -> execute(client, arguments))
                .build();
    }

    /**
     * 按配置为本地工具表附加决策工具，不修改调用方的工具表。
     *
     * @param tools 已注册的工具，可以为 null
     * @param client 决策客户端，可以为 null
     * @param config 决策配置，可以为 null
     * @return 保留注册顺序的独立工具表
     */
    public static Map<String, AgentTool> include(Map<String, AgentTool> tools, DecisionsClient client,
                                                AgentDecisionConfig config) {
        Map<String, AgentTool> result = new LinkedHashMap<>();
        if (tools != null) {
            result.putAll(tools);
        }
        if (config != null && config.enabled() && config.decisionTool()) {
            if (result.containsKey(NAME)) {
                throw new IllegalArgumentException("启用决策工具时不得注册同名工具: " + NAME);
            }
            result.put(NAME, create(client));
        }
        return result;
    }

    /**
     * 验证参数并执行一次决策请求。
     *
     * @param client 决策客户端
     * @param arguments 工具参数
     * @return 决策结果 JSON
     */
    private static String execute(DecisionsClient client, Map<String, Object> arguments) {
        if (arguments == null) {
            throw new IllegalArgumentException("决策工具参数不能为空");
        }
        String input = requiredText(arguments.get("input"), "input");
        String instructions = requiredText(arguments.get("instructions"), "instructions");
        String type = requiredText(arguments.get("type"), "type").toLowerCase(Locale.ROOT);
        DecisionQuestion question = switch (type) {
            case "noul" -> {
                rejectArgument(arguments, "choices");
                rejectArgument(arguments, "levels");
                yield DecisionQuestion.noul(QUESTION_NAME, instructions);
            }
            case "choice" -> {
                rejectArgument(arguments, "levels");
                yield DecisionQuestion.choice(QUESTION_NAME, instructions, choices(arguments.get("choices")));
            }
            case "score" -> {
                rejectArgument(arguments, "choices");
                yield DecisionQuestion.score(QUESTION_NAME, instructions, levels(arguments.get("levels")));
            }
            default -> throw new IllegalArgumentException("决策类型只支持 noul、choice、score");
        };
        if (client == null) {
            throw new IllegalStateException("未配置可用的决策客户端");
        }
        DecisionsResult result = client.decide(input, List.of(question));
        if (result == null || result.answers() == null || !result.answers().containsKey(QUESTION_NAME)
                || result.answers().get(QUESTION_NAME) == null) {
            throw new IllegalStateException("决策模型未返回该问题的答案");
        }
        return Json.toJson(result);
    }

    /**
     * 读取非空文本，拒绝将错误类型隐式转换为字符串。
     *
     * @param value 原始值
     * @param field 字段名称
     * @return 原始非空字符串
     */
    private static String requiredText(Object value, String field) {
        if (!(value instanceof String text) || StringUtils.isBlank(text)) {
            throw new IllegalArgumentException(field + " 必须为非空字符串");
        }
        return text;
    }

    /**
     * 读取多选一的选项表。
     *
     * @param value 原始选项
     * @return 已验证的选项表
     */
    private static Map<String, String> choices(Object value) {
        if (!(value instanceof Map<?, ?> options)) {
            throw new IllegalArgumentException("choice 必须提供 choices 对象");
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : options.entrySet()) {
            result.put(requiredText(entry.getKey(), "选项标识"), requiredText(entry.getValue(), "选项说明"));
        }
        return result;
    }

    /**
     * 读取有序等级列表。
     *
     * @param value 原始等级
     * @return 已验证的等级列表
     */
    private static List<String> levels(Object value) {
        if (!(value instanceof List<?> items)) {
            throw new IllegalArgumentException("score 必须提供 levels 数组");
        }
        List<String> result = new ArrayList<>(items.size());
        for (Object item : items) {
            result.add(requiredText(item, "等级说明"));
        }
        return result;
    }

    /**
     * 拒绝不适用于当前决策类型的字段。
     *
     * @param arguments 原始参数
     * @param field 不应出现的字段
     */
    private static void rejectArgument(Map<String, Object> arguments, String field) {
        if (arguments.get(field) != null) {
            throw new IllegalArgumentException("当前决策类型不支持 " + field);
        }
    }
}
