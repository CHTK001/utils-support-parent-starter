package com.chua.common.support.network.server.transfer;

import com.chua.common.support.network.client.ReactiveHttpClient;
import com.chua.common.support.spi.annotations.Spi;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Gemini → Responses 协议转换连接器。
 *
 * <p>把 Google Gemini（{@code models/{model}:generateContent}）请求转换为 OpenAI Responses 协议
 * （{@code /v1/responses}）后转发到目标端，并把目标端的 Responses 响应还原为 Gemini 响应。
 * 适用于 Gemini 客户端直连只提供 Responses 端点的网关。</p>
 *
 * <p>请求转换：{@code systemInstruction.parts} 转为 {@code instructions}；{@code contents} 转为
 * {@code input}（{@code model} 角色映射为 {@code assistant}）；{@code generationConfig} 的
 * {@code maxOutputTokens}/{@code temperature}/{@code topP} 转为对应字段。模型名取自请求体的
 * {@code model}，缺失时从 URI 的 {@code /models/{model}} 段解析。</p>
 *
 * <p>响应转换：Responses 的 {@code output_text} 还原为 Gemini 的
 * {@code candidates[].content.parts[].text}；{@code input_tokens}/{@code output_tokens} 转为
 * {@code usageMetadata}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("gemini-to-response")
public class GeminiToResponseTransferConnector extends AbstractProtocolTransferConnector {

    /**
     * 从 URI 中提取模型名
     */
    private static final Pattern MODEL_IN_URI = Pattern.compile("/models/([^:/?]+)");

    /**
     * 默认构造。
     */
    public GeminiToResponseTransferConnector() {
        super();
    }

    /**
     * 指定客户端与并发度构造。
     *
     * @param client      HTTP 客户端
     * @param concurrency 并发度
     */
    public GeminiToResponseTransferConnector(ReactiveHttpClient client, int concurrency) {
        super(client, concurrency);
    }

    @Override
    public TransferCapability capability() {
        return new TransferCapability("gemini-to-response", "gemini", "openai-responses", false, true);
    }

    @Override
    protected byte[] transformRequest(byte[] body) {
        return transformRequest(body, null);
    }

    @Override
    protected byte[] transformRequest(byte[] body, String uri) {
        Map<String, Object> source = parse(body);
        if (source == null || !isGeminiRequest(source)) {
            return body;
        }

        Map<String, Object> target = new LinkedHashMap<>();
        String model = asString(source.get("model"));
        if (model == null) {
            model = modelFromUri(uri);
        }
        if (model != null) {
            target.put("model", model);
        }
        if (uri != null && uri.contains(":streamGenerateContent")) {
            target.put("stream", Boolean.TRUE);
        }

        String instructions = partsText(source.get("systemInstruction"));
        if (!instructions.isBlank()) {
            target.put("instructions", instructions);
        }

        List<Map<String, Object>> input = new ArrayList<>();
        for (Map<String, Object> content : mapList(source.get("contents"))) {
            String role = asString(content.get("role"));
            if ("model".equalsIgnoreCase(role)) {
                role = "assistant";
            }
            if (role == null) {
                role = "user";
            }
            input.add(inputItem(role, partsText(content.get("parts"))));
        }
        target.put("input", input);

        Map<String, Object> generation = asMap(source.get("generationConfig"));
        if (generation != null) {
            if (generation.containsKey("maxOutputTokens")) {
                target.put("max_output_tokens", generation.get("maxOutputTokens"));
            }
            copyIfPresent(generation, target, "temperature");
            if (generation.containsKey("topP")) {
                target.put("top_p", generation.get("topP"));
            }
        }
        return toBytes(target);
    }

    @Override
    protected byte[] transformResponse(byte[] body) {
        Map<String, Object> source = parse(body);
        if (source == null || !(source.containsKey("output") || source.containsKey("output_text"))) {
            return body;
        }

        String text = responsesText(source);
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("candidates", List.of(geminiCandidate(text)));
        target.put("usageMetadata", geminiUsage(source.get("usage"), "input_tokens", "output_tokens"));
        if (source.get("model") != null) {
            target.put("modelVersion", source.get("model"));
        }
        return toBytes(target);
    }

    /**
     * 构造 Gemini 候选。
     *
     * @param text 文本
     * @return 候选
     */
    private Map<String, Object> geminiCandidate(String text) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("role", "model");
        content.put("parts", List.of(Map.of("text", text == null ? "" : text)));

        Map<String, Object> candidate = new LinkedHashMap<>();
        candidate.put("content", content);
        candidate.put("finishReason", "STOP");
        candidate.put("index", 0);
        return candidate;
    }

    @Override
    protected String adjustUri(byte[] convertedBody, String uri) {
        if (uri != null && (uri.contains(":generateContent") || uri.contains(":streamGenerateContent"))) {
            return "/v1/responses";
        }
        return uri;
    }

    /**
     * 判断载荷是否为 Gemini 请求。
     *
     * @param source 载荷
     * @return true 表示 Gemini 请求
     */
    private boolean isGeminiRequest(Map<String, Object> source) {
        if (source.containsKey("candidates")) {
            return false;
        }
        return source.containsKey("contents")
                || source.containsKey("systemInstruction")
                || source.containsKey("generationConfig");
    }

    /**
     * 从 URI 解析模型名。
     *
     * @param uri 请求 URI
     * @return 模型名，缺失返回 null
     */
    private String modelFromUri(String uri) {
        if (uri == null || uri.isEmpty()) {
            return null;
        }
        Matcher matcher = MODEL_IN_URI.matcher(uri);
        return matcher.find() ? matcher.group(1) : null;
    }

    /**
     * 抽取 Gemini 内容（{@code {parts:[...]}} 或直接 parts 数组）的文本。
     *
     * @param value 内容对象或 parts 数组
     * @return 拼接后的文本
     */
    private String partsText(Object value) {
        if (value instanceof Map<?, ?> map) {
            return partsText(map.get("parts"));
        }
        StringBuilder builder = new StringBuilder();
        for (Map<String, Object> part : mapList(value)) {
            builder.append(text(part.get("text")));
        }
        return builder.toString();
    }

    /**
     * 把对象规范化为映射。
     *
     * @param value 值
     * @return 映射；非映射返回 null
     */
    private Map<String, Object> asMap(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, item) -> result.put(String.valueOf(key), item));
        return result;
    }

    /**
     * 源字段存在时拷贝。
     *
     * @param source 源映射
     * @param target 目标映射
     * @param key    字段名
     */
    private void copyIfPresent(Map<String, Object> source, Map<String, Object> target, String key) {
        if (source.containsKey(key)) {
            target.put(key, source.get(key));
        }
    }
}
