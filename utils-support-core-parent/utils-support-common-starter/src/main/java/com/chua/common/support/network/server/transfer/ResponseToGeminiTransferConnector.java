package com.chua.common.support.network.server.transfer;

import com.chua.common.support.lang.json.Json;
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
        return new TransferCapability("response-to-gemini", "openai-responses", "gemini", false, true, true);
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

        // Responses 的扁平工具定义转为 Gemini 的 functionDeclarations。
        List<Map<String, Object>> declarations = new ArrayList<>();
        for (Map<String, Object> tool : mapList(source.get("tools"))) {
            if (!"function".equals(asString(tool.get("type"))) && !tool.containsKey("name")) {
                continue;
            }
            Map<String, Object> declaration = new LinkedHashMap<>();
            if (tool.containsKey("name")) {
                declaration.put("name", tool.get("name"));
            }
            if (tool.containsKey("description")) {
                declaration.put("description", tool.get("description"));
            }
            if (tool.containsKey("parameters")) {
                declaration.put("parameters", tool.get("parameters"));
            }
            declarations.add(declaration);
        }
        if (!declarations.isEmpty()) {
            target.put("tools", List.of(Map.of("functionDeclarations", declarations)));
        }

        List<Map<String, Object>> contents = new ArrayList<>();
        Object input = source.get("input");
        if (input instanceof List<?> list) {
            for (Map<String, Object> item : mapList(list)) {
                String type = asString(item.get("type"));
                if ("function_call".equals(type)) {
                    Map<String, Object> part = new LinkedHashMap<>();
                    part.put("functionCall", Map.of(
                            "name", item.get("name"),
                            "args", parseArguments(item.get("arguments"))));
                    contents.add(geminiParts("model", List.of(part)));
                    continue;
                }
                if ("function_call_output".equals(type)) {
                    Map<String, Object> part = new LinkedHashMap<>();
                    part.put("functionResponse", Map.of(
                            "name", item.get("name") == null ? "" : item.get("name"),
                            "response", Map.of("output", text(item.get("output")))));
                    contents.add(geminiParts("user", List.of(part)));
                    continue;
                }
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
        List<Map<String, Object>> output = new ArrayList<>();
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", "output_text");
        block.put("text", text);
        block.put("annotations", List.of());

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", "message");
        item.put("status", "completed");
        item.put("role", "assistant");
        item.put("content", List.of(block));
        output.add(item);

        // Gemini 的 functionCall 还原为 Responses 的 function_call 输出项。
        for (Map<String, Object> candidate : mapList(source.get("candidates"))) {
            Map<String, Object> content = mapValue(candidate.get("content"));
            for (Map<String, Object> part : mapList(content.get("parts"))) {
                Map<String, Object> call = mapValue(part.get("functionCall"));
                if (call.isEmpty()) {
                    continue;
                }
                Map<String, Object> functionCall = new LinkedHashMap<>();
                functionCall.put("type", "function_call");
                functionCall.put("id", "fc_" + randomId());
                functionCall.put("call_id", functionCall.get("id"));
                functionCall.put("name", call.get("name"));
                functionCall.put("arguments", argumentsJson(call.get("args")));
                functionCall.put("status", "completed");
                output.add(functionCall);
            }
        }

        Map<String, Object> target = new LinkedHashMap<>();
        target.put("id", "resp_" + randomId());
        target.put("object", "response");
        target.put("created_at", epochSeconds());
        target.put("status", "completed");
        target.put("model", source.get("modelVersion"));
        target.put("output", output);
        target.put("output_text", text);
        target.put("parallel_tool_calls", Boolean.TRUE);
        target.put("usage", responsesUsage(source.get("usageMetadata"), "promptTokenCount", "candidatesTokenCount"));
        return toBytes(target);
    }

    /**
     * 构造带自定义 parts 的 Gemini 内容块。
     *
     * @param role  Gemini 角色（user / model）
     * @param parts 内容片段
     * @return 内容块
     */
    private Map<String, Object> geminiParts(String role, List<Map<String, Object>> parts) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("role", role);
        content.put("parts", parts);
        return content;
    }

    /**
     * 工具参数（JSON 字符串）解析为对象。
     *
     * @param arguments 参数字符串或对象
     * @return 参数对象；解析失败返回空映射
     */
    private Object parseArguments(Object arguments) {
        if (arguments instanceof Map<?, ?>) {
            return arguments;
        }
        if (arguments instanceof CharSequence chars) {
            try {
                return Json.parse(chars.toString()).getValue();
            } catch (RuntimeException ignored) {
                return new LinkedHashMap<>();
            }
        }
        return new LinkedHashMap<>();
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
