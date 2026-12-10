package com.chua.common.support.network.server.transfer;

import com.chua.common.support.network.client.ReactiveHttpClient;
import com.chua.common.support.spi.annotations.Spi;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Claude Code（Anthropic Messages）→ Responses 协议转换连接器。
 *
 * <p>把 Claude Code 使用的 Anthropic Messages 协议（{@code /v1/messages}）请求转换为
 * OpenAI Responses 协议（{@code /v1/responses}）后转发到目标端，并把目标端返回的
 * Responses 响应还原为 Anthropic Messages 响应。适用于 Claude Code 客户端直连
 * 只提供 Responses 端点的网关。</p>
 *
 * <p>请求转换：{@code system} 转为 {@code instructions}；{@code messages} 转为 {@code input} 输入项；
 * {@code max_tokens} 转为 {@code max_output_tokens}。
 * 响应转换：{@code output_text} 还原为 {@code content[{type:"text",text:"..."}]}，
 * {@code stop_reason} 固定 {@code end_turn}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("claude-code-to-response")
public class ClaudeCodeToResponseTransferConnector extends AbstractProtocolTransferConnector {

    /**
     * 未显式给出时的默认输出上限（Anthropic 协议要求必填 {@code max_tokens}）
     */
    private static final int DEFAULT_MAX_TOKENS = 4096;

    /**
     * 默认构造。
     */
    public ClaudeCodeToResponseTransferConnector() {
        super();
    }

    /**
     * 指定客户端与并发度构造。
     *
     * @param client      HTTP 客户端
     * @param concurrency 并发度
     */
    public ClaudeCodeToResponseTransferConnector(ReactiveHttpClient client, int concurrency) {
        super(client, concurrency);
    }

    @Override
    public TransferCapability capability() {
        return new TransferCapability("claude-code-to-response", "claude-code", "openai-responses", false, true);
    }

    @Override
    protected byte[] transformRequest(byte[] body) {
        Map<String, Object> source = parse(body);
        if (source == null || !isClaudeRequest(source)) {
            return body;
        }

        Map<String, Object> target = new LinkedHashMap<>();
        copy(source, target, "model", "stream", "temperature", "top_p");
        if (source.containsKey("max_tokens")) {
            target.put("max_output_tokens", source.get("max_tokens"));
        }

        String system = text(source.get("system"));
        if (!system.isBlank()) {
            target.put("instructions", system);
        }

        List<Map<String, Object>> input = new ArrayList<>();
        for (Map<String, Object> item : mapList(source.get("messages"))) {
            String role = asString(item.get("role"));
            if (role == null) {
                continue;
            }
            input.add(inputItem(role, text(item.get("content"))));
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
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", "text");
        block.put("text", text);

        Map<String, Object> target = new LinkedHashMap<>();
        target.put("id", "msg_" + randomId());
        target.put("type", "message");
        target.put("role", "assistant");
        target.put("model", source.get("model"));
        target.put("content", List.of(block));
        target.put("stop_reason", "end_turn");
        target.put("stop_sequence", null);
        target.put("usage", responsesUsage(source.get("usage"), "input_tokens", "output_tokens"));
        return toBytes(target);
    }

    /**
     * 判断载荷是否为 Claude Messages 请求。
     *
     * <p>Anthropic 请求必带 {@code max_tokens}，或带 {@code system} / {@code stop_sequences}
     * 等 Chat Completions 没有的字段，据此与 Chat Completions 请求区分。</p>
     *
     * @param source 载荷
     * @return true 表示 Claude Messages 请求
     */
    private boolean isClaudeRequest(Map<String, Object> source) {
        if (!source.containsKey("messages") || source.containsKey("choices")) {
            return false;
        }
        return source.containsKey("max_tokens")
                || source.containsKey("system")
                || source.containsKey("stop_sequences")
                || source.containsKey("anthropic_version");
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
