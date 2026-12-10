package com.chua.common.support.network.server.transfer;

import com.chua.common.support.network.client.ReactiveHttpClient;
import com.chua.common.support.spi.annotations.Spi;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Responses → Chat Completions 协议转换连接器。
 *
 * <p>把 OpenAI Responses 协议（{@code /v1/responses}）的请求转换为 Chat Completions 协议
 * （{@code /v1/chat/completions}）后转发到目标端，并把目标端返回的 Chat Completions 响应
 * 还原为 Responses 响应。适用于「调用方说 Responses、上游只说 Chat Completions」的桥接。</p>
 *
 * <p>请求转换：{@code instructions} 转为 {@code system} 消息；{@code input} 数组转为
 * {@code messages}；{@code max_output_tokens} 转为 {@code max_tokens}。
 * 响应转换：{@code choices[0].message.content} 还原为 {@code output_text} 与
 * {@code output[].content[].text}。非协议载荷原样透传。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("response-to-chat")
public class HttpResponseToChatTransferConnector extends AbstractProtocolTransferConnector {

    /**
     * 默认构造。
     */
    public HttpResponseToChatTransferConnector() {
        super();
    }

    /**
     * 指定客户端与并发度构造。
     *
     * @param client      HTTP 客户端
     * @param concurrency 并发度
     */
    public HttpResponseToChatTransferConnector(ReactiveHttpClient client, int concurrency) {
        super(client, concurrency);
    }

    @Override
    public TransferCapability capability() {
        return new TransferCapability("response-to-chat", "openai-responses", "openai-chat", false, true, true);
    }

    @Override
    protected byte[] transformRequest(byte[] body) {
        Map<String, Object> source = parse(body);
        if (source == null || source.containsKey("messages") || !isResponsesRequest(source)) {
            return body;
        }

        Map<String, Object> target = new LinkedHashMap<>();
        copy(source, target, "model", "stream", "temperature", "top_p", "user");
        if (source.containsKey("max_output_tokens")) {
            target.put("max_tokens", source.get("max_output_tokens"));
        }

        // 工具定义与选择：Responses 的扁平形状转为 Chat 的嵌套 function 形状。
        List<Map<String, Object>> tools = chatToolSpecs(source.get("tools"));
        if (!tools.isEmpty()) {
            target.put("tools", tools);
        }
        if (source.containsKey("tool_choice")) {
            target.put("tool_choice", chatToolChoice(source.get("tool_choice")));
        }
        if (source.containsKey("parallel_tool_calls")) {
            target.put("parallel_tool_calls", source.get("parallel_tool_calls"));
        }

        List<Map<String, Object>> messages = new ArrayList<>();
        String instructions = text(source.get("instructions"));
        if (!instructions.isBlank()) {
            messages.add(message("system", instructions));
        }

        Object input = source.get("input");
        if (input instanceof List<?> list) {
            for (Map<String, Object> item : mapList(list)) {
                String type = asString(item.get("type"));
                if (type != null) {
                    switch (type) {
                        case "function_call" -> {
                            // Responses 的 function_call 输入项还原为 assistant 消息
                            // 上的 tool_calls（Chat 的多轮工具对话载体）。
                            Map<String, Object> function = new LinkedHashMap<>();
                            if (item.containsKey("name")) {
                                function.put("name", item.get("name"));
                            }
                            function.put("arguments", argumentsJson(item.get("arguments")));
                            Map<String, Object> call = new LinkedHashMap<>();
                            call.put("id", item.get("call_id") != null ? item.get("call_id") : item.get("id"));
                            call.put("type", "function");
                            call.put("function", function);
                            Map<String, Object> assistant = new LinkedHashMap<>();
                            assistant.put("role", "assistant");
                            assistant.put("content", "");
                            assistant.put("tool_calls", List.of(call));
                            messages.add(assistant);
                        }
                        case "function_call_output" -> {
                            Map<String, Object> result = new LinkedHashMap<>();
                            result.put("role", "tool");
                            result.put("tool_call_id", item.get("call_id"));
                            result.put("content", text(item.get("output")));
                            messages.add(result);
                        }
                        default -> {
                            String role = asString(item.get("role"));
                            if (role != null) {
                                messages.add(message(role, text(item.get("content"))));
                            }
                        }
                    }
                    continue;
                }
                String role = asString(item.get("role"));
                if (role == null) {
                    continue;
                }
                messages.add(message(role, text(item.get("content"))));
            }
        } else if (input != null) {
            String prompt = text(input);
            if (!prompt.isBlank()) {
                messages.add(message("user", prompt));
            }
        }
        target.put("messages", messages);
        return toBytes(target);
    }

    @Override
    protected byte[] transformResponse(byte[] body) {
        Map<String, Object> source = parse(body);
        if (source == null || !source.containsKey("choices")) {
            return body;
        }

        String text = chatCompletionText(source);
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

        // Chat 的 tool_calls 还原为 Responses 的 function_call 输出项，否则
        // 调用方拿不到工具调用、多轮工具对话在桥接处断链。
        List<Map<String, Object>> functionCalls = responseFunctionCalls(source.get("choices"));
        output.addAll(functionCalls);

        Map<String, Object> target = new LinkedHashMap<>();
        target.put("id", "resp_" + randomId());
        target.put("object", "response");
        target.put("created_at", epochSeconds());
        target.put("status", "completed");
        target.put("model", source.get("model"));
        target.put("output", output);
        target.put("output_text", text);
        target.put("parallel_tool_calls", Boolean.TRUE);
        target.put("usage", responsesUsage(source.get("usage"), "prompt_tokens", "completion_tokens"));
        return toBytes(target);
    }

    /**
     * 从 Chat Completions 响应中提取工具调用为 Responses 的 {@code function_call} 输出项。
     *
     * @param choices Chat 的 {@code choices} 数组
     * @return Responses 输出项数组；空数组表示没有工具调用
     */
    private List<Map<String, Object>> responseFunctionCalls(Object choices) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> choice : mapList(choices)) {
            Map<String, Object> message = mapValue(choice.get("message"));
            for (Map<String, Object> call : mapList(message.get("tool_calls"))) {
                Map<String, Object> function = mapValue(call.get("function"));
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("type", "function_call");
                item.put("id", "fc_" + randomId());
                Object callId = call.get("id");
                item.put("call_id", callId != null ? callId : item.get("id"));
                if (function.containsKey("name")) {
                    item.put("name", function.get("name"));
                }
                item.put("arguments", argumentsJson(function.get("arguments")));
                item.put("status", "completed");
                result.add(item);
            }
        }
        return result;
    }

    /**
     * 判断载荷是否为 Responses 请求。
     *
     * @param source 载荷
     * @return true 表示 Responses 请求
     */
    private boolean isResponsesRequest(Map<String, Object> source) {
        return source.containsKey("input") || source.containsKey("instructions");
    }

    /**
     * 从源载荷拷贝指定字段到目标载荷。
     *
     * @param source 源载荷
     * @param target 目标载荷
     * @param keys   需要拷贝的字段名
     */
    private void copy(Map<String, Object> source, Map<String, Object> target, String... keys) {
        for (String key : keys) {
            if (source.containsKey(key)) {
                target.put(key, source.get(key));
            }
        }
    }
}
