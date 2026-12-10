package com.chua.common.support.network.server.transfer;

import com.chua.common.support.network.client.ReactiveHttpClient;
import com.chua.common.support.spi.annotations.Spi;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Responses → Gemini 协议转换连接器。
 *
 * <p>把 OpenAI Responses 协议（{@code /v1/responses}）的请求转换为 Google Gemini 协议
 * （{@code models/{model}:generateContent}）后转发到目标端，并把目标端返回的 Gemini 响应
 * 还原为 Responses 响应。适用于「调用方说 Responses、上游只说 Gemini」的桥接。</p>
 *
 * <p>请求转换：{@code instructions} 转为 {@code systemInstruction}；{@code input} 转为
 * {@code contents}（{@code assistant} 角色映射为 {@code model}）；{@code max_output_tokens} /
 * {@code temperature} / {@code top_p} 转入 {@code generationConfig}。Gemini 的模型名位于路径而非请求体，
 * 因此调用方需按目标协议给出 {@code uri}（{@code /v1beta/models/{model}:generateContent}）。</p>
 *
 * <p>响应转换：Gemini 的 {@code candidates[].content.parts[].text} 还原为
 * {@code output_text} 与 {@code output[].content[].text}；{@code usageMetadata} 转为
 * {@code input_tokens}/{@code output_tokens}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("response-to-gemini")
public class ResponseToGeminiTransferConnector extends AbstractProtocolTransferConnector {

    /**
     * 默认构造。
     */
    public ResponseToGeminiTransferConnector() {
        super();
    }

    /**
     * 指定客户端与并发度构造。
     *
     * @param client      HTTP 客户端
     * @param concurrency 并发度
     */
    public ResponseToGeminiTransferConnector(ReactiveHttpClient client, int concurrency) {
        super(client, concurrency);
    }

    @Override
    public TransferCapability capability() {
        return new TransferCapability("response-to-gemini", "openai-responses", "gemini", false, true);
    }

    @Override
    protected byte[] transformRequest(byte[] body) {
        Map<String, Object> source = parse(body);
        if (source == null || !isResponsesRequest(source)) {
            return body;
        }

        Map<String, Object> target = new LinkedHashMap<>();

        String instructions = text(source.get("instructions"));
        if (!instructions.isBlank()) {
            target.put("systemInstruction", Map.of("parts", List.of(Map.of("text", instructions))));
        }

        List<Map<String, Object>> contents = new ArrayList<>();
        Object input = source.get("input");
        if (input instanceof List<?> list) {
            for (Map<String, Object> item : mapList(list)) {
                String role = asString(item.get("role"));
                if (role == null) {
                    continue;
                }
                contents.add(geminiContent("assistant".equalsIgnoreCase(role) ? "model" : "user",
                        text(item.get("content"))));
            }
        } else if (input != null) {
            String prompt = text(input);
            if (!prompt.isBlank()) {
                contents.add(geminiContent("user", prompt));
            }
        }
        target.put("contents", contents);

        Map<String, Object> generation = new LinkedHashMap<>();
        if (source.containsKey("max_output_tokens")) {
            generation.put("maxOutputTokens", source.get("max_output_tokens"));
        }
        if (source.containsKey("temperature")) {
            generation.put("temperature", source.get("temperature"));
        }
        if (source.containsKey("top_p")) {
            generation.put("topP", source.get("top_p"));
        }
        if (!generation.isEmpty()) {
            target.put("generationConfig", generation);
        }
        return toBytes(target);
    }

    @Override
    protected byte[] transformResponse(byte[] body) {
        Map<String, Object> source = parse(body);
        if (source == null || !source.containsKey("candidates")) {
            return body;
        }

        String text = geminiText(source);
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", "output_text");
        block.put("text", text);
        block.put("annotations", List.of());

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", "message");
        item.put("status", "completed");
        item.put("role", "assistant");
        item.put("content", List.of(block));

        Map<String, Object> target = new LinkedHashMap<>();
        target.put("id", "resp_" + randomId());
        target.put("object", "response");
        target.put("created_at", epochSeconds());
        target.put("status", "completed");
        target.put("model", source.get("modelVersion"));
        target.put("output", List.of(item));
        target.put("output_text", text);
        target.put("parallel_tool_calls", Boolean.TRUE);
        target.put("usage", responsesUsage(source.get("usageMetadata"), "promptTokenCount", "candidatesTokenCount"));
        return toBytes(target);
    }

    /**
     * 判断载荷是否为 Responses 请求。
     *
     * @param source 载荷
     * @return true 表示 Responses 请求
     */
    private boolean isResponsesRequest(Map<String, Object> source) {
        if (source.containsKey("contents") || source.containsKey("candidates")) {
            return false;
        }
        return source.containsKey("input") || source.containsKey("instructions");
    }

    /**
     * 构造 Gemini 内容块。
     *
     * @param role Gemini 角色（user / model）
     * @param text 文本
     * @return 内容块
     */
    private Map<String, Object> geminiContent(String role, String text) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("role", role);
        content.put("parts", List.of(Map.of("text", text == null ? "" : text)));
        return content;
    }
}
