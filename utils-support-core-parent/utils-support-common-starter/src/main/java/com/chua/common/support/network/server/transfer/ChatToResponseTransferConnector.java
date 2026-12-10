package com.chua.common.support.network.server.transfer;

import com.chua.common.support.network.client.ReactiveHttpClient;
import com.chua.common.support.spi.annotations.Spi;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Chat Completions → Responses 协议转换连接器。
 *
 * <p>把 Chat Completions 协议（{@code /v1/chat/completions}）的请求转换为 OpenAI Responses 协议
 * （{@code /v1/responses}）后转发到目标端，并把目标端返回的 Responses 响应还原为
 * Chat Completions 响应。适用于「调用方说 Chat、上游只说 Responses」的桥接。</p>
 *
 * <p>请求转换：{@code system}/{@code developer} 消息合并为 {@code instructions}，
 * 其余消息转为 {@code input} 输入项；{@code max_tokens} 转为 {@code max_output_tokens}。
 * 响应转换：{@code output_text} 还原为 {@code choices[0].message.content}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("chat-to-response")
public class ChatToResponseTransferConnector extends AbstractProtocolTransferConnector {

    /**
     * 默认构造。
     */
    public ChatToResponseTransferConnector() {
        super();
    }

    /**
     * 指定客户端与并发度构造。
     *
     * @param client      HTTP 客户端
     * @param concurrency 并发度
     */
    public ChatToResponseTransferConnector(ReactiveHttpClient client, int concurrency) {
        super(client, concurrency);
    }

    @Override
    public TransferCapability capability() {
        return new TransferCapability("chat-to-response", "openai-chat", "openai-responses", false, true, true);
    }

    @Override
    protected byte[] transformRequest(byte[] body) {
        Map<String, Object> source = parse(body);
        if (source == null || !source.containsKey("messages")) {
            return body;
        }

        Map<String, Object> target = new LinkedHashMap<>();
        copy(source, target, "model", "stream", "temperature", "top_p", "user");
        if (source.containsKey("max_tokens")) {
            target.put("max_output_tokens", source.get("max_tokens"));
        }

        // 工具定义与选择：Chat 的嵌套 function 形状转为 Responses 的扁平形状。
        List<Map<String, Object>> tools = responsesToolSpecs(source.get("tools"));
        if (!tools.isEmpty()) {
            target.put("tools", tools);
        }
        if (source.containsKey("tool_choice")) {
            target.put("tool_choice", responsesToolChoice(source.get("tool_choice")));
        }
        if (source.containsKey("parallel_tool_calls")) {
            target.put("parallel_tool_calls", source.get("parallel_tool_calls"));
        }

        StringBuilder instructions = new StringBuilder();
        List<Map<String, Object>> input = new ArrayList<>();
        for (Map<String, Object> item : mapList(source.get("messages"))) {
            String role = asString(item.get("role"));
            if (role == null) {
                continue;
            }
            String content = text(item.get("content"));
            if ("system".equalsIgnoreCase(role) || "developer".equalsIgnoreCase(role)) {
                if (!content.isBlank()) {
                    if (!instructions.isEmpty()) {
                        instructions.append("\n\n");
                    }
                    instructions.append(content);
                }
                continue;
            }
            // assistant 的历史工具调用转为 function_call 输入项，工具结果转为
            // function_call_output 输入项，保持多轮工具对话可续。
            if ("assistant".equalsIgnoreCase(role) && item.containsKey("tool_calls")) {
                input.add(inputItem("assistant", content));
                input.addAll(responseFunctionCallItems(item.get("tool_calls")));
                continue;
            }
            if ("tool".equalsIgnoreCase(role)) {
                Map<String, Object> outputItem = new LinkedHashMap<>();
                outputItem.put("type", "function_call_output");
                outputItem.put("call_id", item.get("tool_call_id"));
                outputItem.put("output", content);
                input.add(outputItem);
                continue;
            }
            input.add(inputItem(role, content));
        }

        if (!instructions.isEmpty()) {
            target.put("instructions", instructions.toString());
        }
        target.put("input", input);
        return toBytes(target);
    }

    @Override
    protected byte[] transformResponse(byte[] body) {
        Map<String, Object> source = parse(body);
        if (source == null || !(source.containsKey("output") || source.containsKey("output_text"))) {
            return body;
        }

        String text = responsesText(source);
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "assistant");
        message.put("content", text);
        // Responses 的 function_call 输出还原为 Chat 的 tool_calls，
        // finish_reason 相应改为 tool_calls。
        List<Map<String, Object>> toolCalls = chatToolCallEntries(source.get("output"));
        if (!toolCalls.isEmpty()) {
            message.put("tool_calls", toolCalls);
        }

        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("index", 0);
        choice.put("message", message);
        choice.put("finish_reason", toolCalls.isEmpty() ? "stop" : "tool_calls");

        Map<String, Object> target = new LinkedHashMap<>();
        target.put("id", "chatcmpl-" + randomId());
        target.put("object", "chat.completion");
        target.put("created", epochSeconds());
        target.put("model", source.get("model"));
        target.put("choices", List.of(choice));
        target.put("usage", chatUsage(source.get("usage"), "input_tokens", "output_tokens"));
        return toBytes(target);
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
