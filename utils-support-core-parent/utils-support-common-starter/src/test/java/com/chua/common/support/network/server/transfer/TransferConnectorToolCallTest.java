package com.chua.common.support.network.server.transfer;

import com.chua.common.support.lang.json.Json;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 协议转换连接器的 {@code tool_call} 能力位与工具映射门户测试。
 *
 * <p>门户是 {@link TransferConnector}：只断言「能力位声明的就是转换器真正做的」，
 * 不测各实现内部细节。所有断言落在转换后的报文上（工具定义、工具调用、工具结果），
 * 用真实 Chat / Responses / Claude / Gemini 报文形状，不打桩。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class TransferConnectorToolCallTest {

    /**
     * 每个连接器都必须声明可承载工具调用，且能力位与协议方向一致。
     */
    @Test
    void everyConnectorDeclaresToolCall() {
        List<TransferConnector> connectors = List.of(
                new ChatToResponseTransferConnector(),
                new HttpResponseToChatTransferConnector(),
                new ClaudeCodeToResponseTransferConnector(),
                new GeminiToResponseTransferConnector(),
                new ResponseToGeminiTransferConnector(),
                new HttpTransferConnector());
        for (TransferConnector connector : connectors) {
            TransferCapability capability = connector.capability();
            assertTrue(capability.toolCall(), capability.name() + " 必须声明 tool_call");
            assertTrue(capability.name() != null && !capability.name().isBlank(),
                    "连接器必须声明名称");
        }
        assertEquals("openai-chat", new ChatToResponseTransferConnector().capability().inputType());
        assertEquals("openai-responses", new ChatToResponseTransferConnector().capability().outputType());
    }

    /**
     * Chat → Responses：工具定义扁平化，assistant 工具调用与工具结果转成
     * function_call / function_call_output 输入项，多轮工具对话不断链。
     */
    @Test
    void chatRequestCarriesToolsAndToolResults() {
        String body = "{\"model\":\"m\",\"messages\":["
                + "{\"role\":\"system\",\"content\":\"sys\"},"
                + "{\"role\":\"assistant\",\"content\":\"\",\"tool_calls\":[{\"id\":\"call_1\","
                + "\"type\":\"function\",\"function\":{\"name\":\"get_weather\",\"arguments\":\"{\\\"city\\\":\\\"hz\\\"}\"}}]},"
                + "{\"role\":\"tool\",\"tool_call_id\":\"call_1\",\"content\":\"sunny\"}],"
                + "\"tools\":[{\"type\":\"function\",\"function\":{\"name\":\"get_weather\","
                + "\"description\":\"weather\",\"parameters\":{\"type\":\"object\"}}}],"
                + "\"tool_choice\":{\"type\":\"function\",\"function\":{\"name\":\"get_weather\"}}}";
        Map<String, Object> target = parse(new ChatToResponseTransferConnector()
                .transformRequest(bytes(body)));
        List<Map<String, Object>> tools = maps(target.get("tools"));
        assertEquals(1, tools.size());
        assertEquals("get_weather", tools.get(0).get("name"));
        assertTrue(tools.get(0).get("function") == null, "Responses 工具必须扁平化");
        assertEquals("function", target.get("tool_choice") instanceof Map<?, ?> choice
                ? choice.get("type") : null);

        List<Map<String, Object>> input = maps(target.get("input"));
        assertEquals(3, input.size(), "assistant 工具调用与工具结果都要保留: " + input);
        assertEquals("function_call", input.get(1).get("type"));
        assertEquals("call_1", input.get(1).get("call_id"));
        assertEquals("{\"city\":\"hz\"}", input.get(1).get("arguments"));
        assertEquals("function_call_output", input.get(2).get("type"));
        assertEquals("call_1", input.get(2).get("call_id"));
        assertEquals("sunny", input.get(2).get("output"));
    }

    /**
     * Responses → Chat：工具定义还原为嵌套 function 形状，function_call 输出
     * 还原为 tool_calls 且 finish_reason 为 tool_calls。
     */
    @Test
    void responsesResponseRestoresToolCalls() {
        String body = "{\"model\":\"m\",\"output\":["
                + "{\"type\":\"message\",\"role\":\"assistant\",\"content\":[{\"type\":\"output_text\",\"text\":\"\"}]},"
                + "{\"type\":\"function_call\",\"call_id\":\"call_2\",\"name\":\"get_weather\","
                + "\"arguments\":\"{\\\"city\\\":\\\"hz\\\"}\"}],"
                + "\"output_text\":\"\"}";
        Map<String, Object> target = parse(new ChatToResponseTransferConnector()
                .transformResponse(bytes(body)));
        Map<String, Object> choice = maps(target.get("choices")).get(0);
        assertEquals("tool_calls", choice.get("finish_reason"));
        List<Map<String, Object>> calls = maps(asMap(choice.get("message")).get("tool_calls"));
        assertEquals(1, calls.size());
        assertEquals("call_2", calls.get(0).get("id"));
        assertEquals("get_weather", asMap(calls.get(0).get("function")).get("name"));
    }

    /**
     * Responses → Chat：请求侧 function_call / function_call_output 还原为
     * assistant tool_calls 与 tool 消息，工具定义转回嵌套形状。
     */
    @Test
    void responsesRequestRestoresToolMessages() {
        String body = "{\"model\":\"m\",\"instructions\":\"sys\",\"input\":["
                + "{\"type\":\"message\",\"role\":\"user\",\"content\":\"hi\"},"
                + "{\"type\":\"function_call\",\"call_id\":\"call_3\",\"name\":\"get_weather\",\"arguments\":\"{}\"},"
                + "{\"type\":\"function_call_output\",\"call_id\":\"call_3\",\"output\":\"sunny\"}],"
                + "\"tools\":[{\"type\":\"function\",\"name\":\"get_weather\",\"parameters\":{\"type\":\"object\"}}]}";
        Map<String, Object> target = parse(new HttpResponseToChatTransferConnector()
                .transformRequest(bytes(body)));
        List<Map<String, Object>> messages = maps(target.get("messages"));
        assertEquals("system", messages.get(0).get("role"));
        Map<String, Object> assistant = messages.get(2);
        assertEquals("assistant", assistant.get("role"));
        assertEquals(1, maps(assistant.get("tool_calls")).size());
        Map<String, Object> tool = messages.get(3);
        assertEquals("tool", tool.get("role"));
        assertEquals("call_3", tool.get("tool_call_id"));
        assertEquals("sunny", tool.get("content"));

        List<Map<String, Object>> tools = maps(target.get("tools"));
        assertEquals(1, tools.size());
        assertEquals("get_weather", asMap(tools.get(0).get("function")).get("name"));
    }

    /**
     * Chat → Responses（响应侧）：tool_calls 还原为 function_call 输出项，
     * 调用方拿到 Responses 工具调用而不是空文本。
     */
    @Test
    void responsesResponseFromChatCarriesFunctionCalls() {
        String body = "{\"model\":\"m\",\"choices\":[{\"index\":0,\"finish_reason\":\"tool_calls\","
                + "\"message\":{\"role\":\"assistant\",\"content\":\"\",\"tool_calls\":[{\"id\":\"call_4\","
                + "\"type\":\"function\",\"function\":{\"name\":\"get_weather\",\"arguments\":\"{}\"}}]}}],"
                + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1}}";
        Map<String, Object> target = parse(new HttpResponseToChatTransferConnector()
                .transformResponse(bytes(body)));
        List<Map<String, Object>> output = maps(target.get("output"));
        Map<String, Object> call = output.get(output.size() - 1);
        assertEquals("function_call", call.get("type"));
        assertEquals("call_4", call.get("call_id"));
        assertEquals("get_weather", call.get("name"));
    }

    /**
     * Claude → Responses：input_schema 转 parameters，tool_use / tool_result 转
     * function_call / function_call_output。
     */
    @Test
    void claudeRequestCarriesTools() {
        String body = "{\"model\":\"m\",\"max_tokens\":10,\"system\":\"sys\",\"messages\":["
                + "{\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":\"ok\"},"
                + "{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"get_weather\",\"input\":{\"city\":\"hz\"}}]},"
                + "{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"toolu_1\","
                + "\"content\":\"sunny\"}]}],"
                + "\"tools\":[{\"name\":\"get_weather\",\"description\":\"weather\","
                + "\"input_schema\":{\"type\":\"object\"}}]}";
        Map<String, Object> target = parse(new ClaudeCodeToResponseTransferConnector()
                .transformRequest(bytes(body)));
        List<Map<String, Object>> tools = maps(target.get("tools"));
        assertEquals(1, tools.size());
        assertEquals("get_weather", tools.get(0).get("name"));
        Map<String, Object> schema = asMap(tools.get(0).get("parameters"));
        assertEquals("object", schema.get("type"));

        List<Map<String, Object>> input = maps(target.get("input"));
        assertEquals("function_call", input.get(1).get("type"));
        assertEquals("toolu_1", input.get(1).get("call_id"));
        assertEquals("function_call_output", input.get(2).get("type"));
        assertEquals("sunny", input.get(2).get("output"));
    }

    /**
     * Gemini → Responses：functionDeclarations 转扁平工具，响应中的 functionCall
     * 还原为 function_call。
     */
    @Test
    void geminiCarriesToolsBothWays() {
        String request = "{\"model\":\"m\",\"contents\":[{\"role\":\"user\",\"parts\":[{\"text\":\"hi\"}]}],"
                + "\"tools\":[{\"functionDeclarations\":[{\"name\":\"get_weather\","
                + "\"description\":\"weather\",\"parameters\":{\"type\":\"object\"}}]}]}";
        Map<String, Object> target = parse(new GeminiToResponseTransferConnector()
                .transformRequest(bytes(request), "/v1beta/models/m:generateContent"));
        List<Map<String, Object>> tools = maps(target.get("tools"));
        assertEquals(1, tools.size());
        assertEquals("get_weather", tools.get(0).get("name"));

        String response = "{\"model\":\"m\",\"output\":["
                + "{\"type\":\"function_call\",\"call_id\":\"call_5\",\"name\":\"get_weather\",\"arguments\":\"{}\"}]}";
        Map<String, Object> gemini = parse(new GeminiToResponseTransferConnector()
                .transformResponse(bytes(response)));
        Map<String, Object> candidate = maps(gemini.get("candidates")).get(0);
        List<Map<String, Object>> parts = maps(asMap(candidate.get("content")).get("parts"));
        assertTrue(parts.stream().anyMatch(part -> part.get("functionCall") != null),
                "functionCall 必须出现在 parts 中: " + parts);
    }

    /**
     * Responses → Gemini：工具定义转 functionDeclarations，function_call 输入项
     * 转 functionCall part，响应中的 functionCall 还原为 function_call。
     */
    @Test
    void responsesToGeminiCarriesTools() {
        String request = "{\"model\":\"m\",\"instructions\":\"sys\",\"input\":["
                + "{\"type\":\"function_call\",\"call_id\":\"call_6\",\"name\":\"get_weather\",\"arguments\":\"{\\\"city\\\":\\\"hz\\\"}\"},"
                + "{\"type\":\"function_call_output\",\"call_id\":\"call_6\",\"output\":\"sunny\"}],"
                + "\"tools\":[{\"type\":\"function\",\"name\":\"get_weather\",\"parameters\":{\"type\":\"object\"}}]}";
        Map<String, Object> target = parse(new ResponseToGeminiTransferConnector()
                .transformRequest(bytes(request)));
        List<Map<String, Object>> tools = maps(target.get("tools"));
        Map<String, Object> declaration = maps(tools.get(0).get("functionDeclarations")).get(0);
        assertEquals("get_weather", declaration.get("name"));

        List<Map<String, Object>> contents = maps(target.get("contents"));
        assertTrue(contents.stream().anyMatch(content -> maps(content.get("parts")).stream()
                .anyMatch(part -> part.get("functionCall") != null)), "functionCall 必须出现");
        assertTrue(contents.stream().anyMatch(content -> maps(content.get("parts")).stream()
                .anyMatch(part -> part.get("functionResponse") != null)), "functionResponse 必须出现");

        String response = "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":["
                + "{\"functionCall\":{\"name\":\"get_weather\",\"args\":{\"city\":\"hz\"}}}]}}]}";
        Map<String, Object> responses = parse(new ResponseToGeminiTransferConnector()
                .transformResponse(bytes(response)));
        List<Map<String, Object>> output = maps(responses.get("output"));
        Map<String, Object> call = output.get(output.size() - 1);
        assertEquals("function_call", call.get("type"));
        assertEquals("get_weather", call.get("name"));
    }

    /* ---------------- helpers ---------------- */

    /** UTF-8 编码。 */
    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    /** JSON 解析为字符串键映射。 */
    private static Map<String, Object> parse(byte[] json) {
        Map<String, Object> parsed = Json.fromJson(new String(json, StandardCharsets.UTF_8));
        return parsed == null ? Map.of() : parsed;
    }

    /** 值转映射。 */
    private static Map<String, Object> asMap(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        map.forEach((key, item) -> result.put(String.valueOf(key), item));
        return result;
    }

    /** 值转映射数组。 */
    private static List<Map<String, Object>> maps(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> result = new java.util.ArrayList<>();
        for (Object item : list) {
            Map<String, Object> map = asMap(item);
            if (!map.isEmpty()) {
                result.add(map);
            }
        }
        return result;
    }
}
