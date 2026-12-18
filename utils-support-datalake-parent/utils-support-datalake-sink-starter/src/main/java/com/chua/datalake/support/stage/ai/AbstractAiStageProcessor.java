package com.chua.datalake.support.stage.ai;

import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.lang.json.Json;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.stage.StageProcessor;
import com.chua.datalake.support.stage.StageSupport;
import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AI 处理段基类：把信封数据交给 {@link ChatClient}，由子类解释模型答案。
 *
 * <p>约定：</p>
 * <ul>
 *   <li>DSL 的 {@code name} 为 {@code ai}，即 {@code {"name": "ai"}}</li>
 *   <li>参数 {@code instruction}（缺省由子类给出）、{@code system}、{@code client}、
 *       {@code timeout}（毫秒，缺省 60000）、{@code maxChars}（送入模型的数据上限，缺省 4000）</li>
 *   <li>模型不可用、调用异常、答案无法解释一律 <b>fail-closed</b>：丢弃该条数据并写入 trace，
 *       不静默放行（与引擎「未注册处理段即丢弃」的口径一致）</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public abstract class AbstractAiStageProcessor implements StageProcessor {

    /**
     * 缺省调用超时（毫秒）。
     */
    private static final long DEFAULT_TIMEOUT_MILLIS = 60_000L;

    /**
     * 缺省送入模型的数据长度上限。
     */
    private static final int DEFAULT_MAX_CHARS = 4000;

    @Override
    public String type() {
        return "ai";
    }

    @Override
    public boolean available() {
        return AiStageClients.available();
    }

    @Override
    public boolean process(DataEnvelope envelope, Map<String, Object> config) {
        Map<String, Object> data = envelope.getParsed();
        if (data == null || data.isEmpty()) {
            envelope.addTrace(traceTag() + " ai 跳过：信封无数据");
            return true;
        }
        ChatClient client = AiStageClients.resolve(StageSupport.str(config, "client", null));
        if (client == null) {
            envelope.addTrace(traceTag()
                    + " ai 丢弃：未装配 ChatClient（宿主需注册 ChatClient Bean 或 ChatClientCatalog）");
            return false;
        }
        String answer;
        try {
            answer = client.chatSync(buildPrompt(config, data), timeoutMillis(config));
        } catch (Exception e) {
            log.warn("[datalake-pipeline] {} 段调用模型失败: {}", stage(), e.getMessage());
            envelope.addTrace(traceTag() + " ai 丢弃：调用模型失败 " + e.getMessage());
            return false;
        }
        if (answer == null || answer.isBlank()) {
            envelope.addTrace(traceTag() + " ai 丢弃：模型返回空内容");
            return false;
        }
        return interpret(envelope, config, data, answer);
    }

    /**
     * 该段的缺省指令。
     *
     * @return 指令文本
     */
    protected abstract String defaultInstruction();

    /**
     * 解释模型答案并改写信封。
     *
     * @param envelope 数据信封
     * @param config   处理器参数
     * @param data     处理前的数据
     * @param answer   模型答案
     * @return true 通过；false 丢弃
     */
    protected abstract boolean interpret(DataEnvelope envelope,
                                         Map<String, Object> config,
                                         Map<String, Object> data,
                                         String answer);

    /**
     * 组装提示词。
     *
     * @param config 处理器参数
     * @param data   当前数据
     * @return 提示词
     */
    protected String buildPrompt(Map<String, Object> config, Map<String, Object> data) {
        String instruction = StageSupport.str(config, "instruction", defaultInstruction());
        String system = StageSupport.str(config, "system", null);
        String payload = Json.toJson(data);
        int maxChars = (int) number(config, "maxChars", DEFAULT_MAX_CHARS);
        if (payload != null && payload.length() > maxChars) {
            payload = payload.substring(0, maxChars) + "…(已截断)";
        }
        StringBuilder prompt = new StringBuilder();
        if (system != null) {
            prompt.append(system).append('\n');
        }
        prompt.append("你是数据管线的 ").append(stage()).append(" 处理器。\n")
                .append(instruction).append('\n')
                .append("只输出结果本身，不要解释，不要使用代码块。\n")
                .append("数据：").append(payload);
        return prompt.toString();
    }

    /**
     * 从答案里提取 JSON 对象。
     *
     * @param answer 模型答案
     * @return 字段表；无合法 JSON 对象返回 null
     */
    @SuppressWarnings("unchecked")
    protected Map<String, Object> jsonObject(String answer) {
        int start = answer.indexOf('{');
        int end = answer.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            Object decoded = Json.fromJson(answer.substring(start, end + 1), Map.class);
            return decoded instanceof Map ? (Map<String, Object>) decoded : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 把模型给出的字段并入信封。
     *
     * @param envelope 数据信封
     * @param config   处理器参数（{@code merge} 缺省 true）
     * @param data     处理前的数据
     * @param updated  模型返回的字段
     * @return 恒为 true（已并入）
     */
    protected boolean applyFields(DataEnvelope envelope,
                                  Map<String, Object> config,
                                  Map<String, Object> data,
                                  Map<String, Object> updated) {
        boolean merge = StageSupport.bool(config, "merge", true);
        Map<String, Object> result = new LinkedHashMap<>();
        if (merge) {
            result.putAll(data);
        }
        result.putAll(updated);
        envelope.setParsed(result);
        envelope.addTrace(traceTag() + " ai 应用 " + updated.size() + " 个字段");
        return true;
    }

    /**
     * trace 前缀。
     *
     * @return 形如 {@code [filter]}
     */
    protected String traceTag() {
        return "[" + stage() + "]";
    }

    /**
     * 读取超时参数。
     *
     * @param config 处理器参数
     * @return 毫秒
     */
    private long timeoutMillis(Map<String, Object> config) {
        long value = number(config, "timeout", DEFAULT_TIMEOUT_MILLIS);
        return value > 0 ? value : DEFAULT_TIMEOUT_MILLIS;
    }

    /**
     * 读取数值参数，兼容字符串与任意 Number。
     *
     * @param config       处理器参数
     * @param key          参数名
     * @param defaultValue 缺省值
     * @return 数值
     */
    private long number(Map<String, Object> config, String key, long defaultValue) {
        Object value = config == null ? null : config.get(key);
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        if (value != null) {
            try {
                return Long.parseLong(String.valueOf(value).trim());
            } catch (NumberFormatException ignored) {
                return defaultValue;
            }
        }
        return defaultValue;
    }
}
