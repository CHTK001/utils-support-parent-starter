package com.chua.openai.support;

import com.chua.common.support.ai.AiUsage;
import com.chua.common.support.reflection.ReflectUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.openai.core.JsonValue;
import com.openai.models.completions.CompletionUsage;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 从 OpenAI 兼容响应里采集「上游自报花费 / 观测单价」。
 *
 * <p>背景：部分中转网关不提供余额或价目表接口，但会在响应里带花费或单价。两处来源：</p>
 * <ul>
 *   <li>{@code usage.cost_micros}（微美元）/ {@code usage.cost}（美元）：<b>单次请求真实花费</b>，
 *   优先采用，标记为非估算；</li>
 *   <li>{@code routing.alternatives[].price_per_1m}：本次实际服务模型的<b>输入单价</b>
 *   （USD / 百万 token）。只在上游没给花费时用于估算，且明确标记估算——它不含输出侧价格。</li>
 * </ul>
 *
 * <p>SDK 不识别这些字段，但会把未知键原样放进 {@code _additionalProperties()}，
 * 本类只读该 map，不改 SDK 类型。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class AiUsageCostSupport {

    /** 百万 token 换算基数。 */
    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000L);

    private AiUsageCostSupport() {
    }

    /**
     * 采集上游花费：优先真实花费，其次按观测输入单价估算。
     *
     * @param builder 用量构建器（token 数已写入）
     * @param usage   上游 usage 对象（可为空）
     * @param routing 承载 {@code routing} 的附加属性 map（可为空）
     * @param model   本次请求的模型标识（用于对齐 served 候选）
     */
    public static void apply(AiUsage.AiUsageBuilder builder, CompletionUsage usage,
                             Map<String, JsonValue> routing, String model) {
        if (builder == null) {
            return;
        }
        BigDecimal reported = reportedCost(usage);
        if (reported != null && reported.signum() > 0) {
            builder.totalCost(reported).estimated(false);
            return;
        }
        BigDecimal pricePer1m = routingPrice(routing, model);
        if (pricePer1m == null || pricePer1m.signum() <= 0 || usage == null) {
            return;
        }
        long tokens = Math.max(0L, usage.promptTokens().orElse(0L))
                + Math.max(0L, usage.completionTokens().orElse(0L));
        if (tokens <= 0) {
            return;
        }
        BigDecimal estimated = BigDecimal.valueOf(tokens).multiply(pricePer1m).divide(MILLION, 10,
                java.math.RoundingMode.HALF_UP);
        builder.inputUnitPrice(pricePer1m.movePointLeft(6)).totalCost(estimated).estimated(true);
    }

    /**
     * 读取上游自报花费（美元）。
     *
     * @param usage 上游 usage
     * @return 花费；未上报返回 null
     */
    static BigDecimal reportedCost(CompletionUsage usage) {
        if (usage == null) {
            return null;
        }
        @SuppressWarnings("unchecked")
        Map<String, JsonValue> extra = (Map<String, JsonValue>) ReflectUtils.invoke(
                usage, "_additionalProperties", Map.class);
        if (extra == null || extra.isEmpty()) {
            return null;
        }
        BigDecimal micros = decimal(extra.get("cost_micros"));
        if (micros != null && micros.signum() > 0) {
            return micros.movePointLeft(6);
        }
        BigDecimal cost = decimal(extra.get("cost"));
        if (cost != null && cost.signum() > 0) {
            return cost;
        }
        return decimal(extra.get("total_cost"));
    }

    /**
     * 读取路由给出的输入单价（USD / 百万 token）。
     *
     * @param routing 附加属性 map
     * @param model   请求模型
     * @return 单价；取不到返回 null
     */
    static BigDecimal routingPrice(Map<String, JsonValue> routing, String model) {
        if (routing == null || routing.isEmpty()) {
            return null;
        }
        JsonValue node = routing.get("routing");
        if (node == null) {
            return null;
        }
        JsonNode routingNode = node.convert(JsonNode.class);
        if (routingNode == null || !routingNode.isObject()) {
            return null;
        }
        String served = routingNode.path("model").asText(null);
        JsonNode alternatives = routingNode.get("alternatives");
        if (alternatives == null || !alternatives.isArray()) {
            return null;
        }
        String wanted = baseModelId(served != null ? served : model);
        for (JsonNode candidate : alternatives) {
            String candidateId = baseModelId(candidate.path("model_id").asText(null));
            if (wanted != null && candidateId != null && !wanted.equalsIgnoreCase(candidateId)) {
                continue;
            }
            JsonNode price = candidate.get("price_per_1m");
            if (price != null && price.isNumber()) {
                return price.decimalValue();
            }
        }
        return null;
    }

    /** 去掉变体后缀（{@code zai-glm-5-3-flash:fp4} → {@code zai-glm-5-3-flash}）。 */
    private static String baseModelId(String model) {
        if (model == null || model.isBlank()) {
            return null;
        }
        int idx = model.indexOf(':');
        return (idx > 0 ? model.substring(0, idx) : model).trim();
    }

    private static BigDecimal decimal(JsonValue value) {
        if (value == null) {
            return null;
        }
        JsonNode node = value.convert(JsonNode.class);
        if (node == null || !node.isNumber()) {
            return null;
        }
        return node.decimalValue();
    }
}
