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
        return new TransferCapability("response-to-chat", "openai-responses", "openai-chat", false, true);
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

        List<Map<String, Object>> messages = new ArrayList<>();
        String instructions = text(source.get("instructions"));
        if (!instructions.isBlank()) {
            messages.add(message("system", instructions));
        }

        Object input = source.get("input");
        if (input instanceof List<?> list) {
            for (Map<String, Object> item : mapList(list)) {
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
        target.put("model", source.get("model"));
        target.put("output", List.of(item));
        target.put("output_text", text);
        target.put("parallel_tool_calls", Boolean.TRUE);
        target.put("usage", responsesUsage(source.get("usage"), "prompt_tokens", "completion_tokens"));
        return toBytes(target);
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
