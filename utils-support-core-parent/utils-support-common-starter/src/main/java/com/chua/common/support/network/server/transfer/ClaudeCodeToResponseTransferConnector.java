package com.chua.common.support.network.server.transfer;

import com.chua.common.support.network.client.ReactiveHttpClient;
import com.chua.common.support.lang.json.Json;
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
        return new TransferCapability("claude-code-to-response", "claude-code", "openai-responses", false, true, true);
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

        // Claude 工具定义（name/description/input_schema）转 Responses 扁平形状。
        List<Map<String, Object>> tools = responsesToolSpecs(source.get("tools"));
        if (!tools.isEmpty()) {
            target.put("tools", tools);
        }
        if (source.containsKey("tool_choice")) {
            target.put("tool_choice", responsesToolChoice(source.get("tool_choice")));
        }

        List<Map<String, Object>> input = new ArrayList<>();
        for (Map<String, Object> item : mapList(source.get("messages"))) {
            String role = asString(item.get("role"));
            if (role == null) {
                continue;
            }
            // Claude 的 assistant 工具使用块转为 Responses 的 function_call 输入项，
            // tool_result 用户消息转为 function_call_output，保持多轮工具对话可续。
            if ("assistant".equalsIgnoreCase(role) && item.containsKey("content")) {
                List<Map<String, Object>> blocks = mapList(item.get("content"));
                boolean hasToolUse = blocks.stream().anyMatch(block -> "tool_use".equals(asString(block.get("type"))));
                if (hasToolUse) {
                    input.add(inputItem("assistant", claudeBlocksText(blocks)));
                    for (Map<String, Object> block : blocks) {
                        if (!"tool_use".equals(asString(block.get("type")))) {
                            continue;
                        }
                        Map<String, Object> call = new LinkedHashMap<>();
                        call.put("type", "function_call");
                        Object blockId = block.get("id");
                        call.put("id", blockId != null ? blockId : "call_" + randomId());
                        call.put("call_id", call.get("id"));
                        if (block.containsKey("name")) {
                            call.put("name", block.get("name"));
                        }
                        call.put("arguments", argumentsJson(block.get("input")));
                        input.add(call);
                    }
                    continue;
                }
            }
            if ("user".equalsIgnoreCase(role) && item.containsKey("content")) {
                List<Map<String, Object>> blocks = mapList(item.get("content"));
                boolean hasToolResult = blocks.stream().anyMatch(block -> "tool_result".equals(asString(block.get("type"))));
                if (hasToolResult) {
                    for (Map<String, Object> block : blocks) {
                        if (!"tool_result".equals(asString(block.get("type")))) {
                            continue;
                        }
                        Map<String, Object> output = new LinkedHashMap<>();
                        output.put("type", "function_call_output");
                        output.put("call_id", block.get("tool_use_id"));
                        output.put("output", text(block.get("content")));
                        input.add(output);
                    }
                    continue;
                }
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

        // Responses 的 function_call 输出还原为 Claude 的 tool_use 内容块，
        // stop_reason 相应为 tool_use。
        List<Map<String, Object>> functionCalls = new ArrayList<>();
        for (Map<String, Object> item : mapList(source.get("output"))) {
            if (!"function_call".equals(asString(item.get("type")))) {
                continue;
            }
            Map<String, Object> block = new LinkedHashMap<>();
            block.put("type", "tool_use");
            block.put("id", item.get("call_id") != null ? item.get("call_id") : item.get("id"));
            if (item.containsKey("name")) {
                block.put("name", item.get("name"));
            }
            block.put("input", parseArguments(item.get("arguments")));
            functionCalls.add(block);
        }

        List<Map<String, Object>> content = new ArrayList<>();
        String text = responsesText(source);
        if (!text.isBlank() || functionCalls.isEmpty()) {
            Map<String, Object> block = new LinkedHashMap<>();
            block.put("type", "text");
            block.put("text", text);
            content.add(block);
        }
        content.addAll(functionCalls);

        Map<String, Object> target = new LinkedHashMap<>();
        target.put("id", "msg_" + randomId());
        target.put("type", "message");
        target.put("role", "assistant");
        target.put("model", source.get("model"));
        target.put("content", content);
        target.put("stop_reason", functionCalls.isEmpty() ? "end_turn" : "tool_use");
        target.put("stop_sequence", null);
        target.put("usage", responsesUsage(source.get("usage"), "input_tokens", "output_tokens"));
        return toBytes(target);
    }

    /**
     * 工具参数（JSON 字符串）解析为映射。
     *
     * @param arguments 参数字符串或对象
     * @return 映射；解析失败返回空映射
     */
    private Map<String, Object> parseArguments(Object arguments) {
        if (arguments instanceof Map<?, ?> map) {
            return mapValue(map);
        }
        if (arguments instanceof CharSequence chars) {
            try {
                return mapValue(Json.parse(chars.toString()).getValue());
            } catch (RuntimeException ignored) {
                return new LinkedHashMap<>();
            }
        }
        return new LinkedHashMap<>();
    }

    /**
     * 拼接 Claude 内容块里的文本部分。
     *
     * @param blocks 内容块数组
     * @return 拼接文本
     */
    private String claudeBlocksText(List<Map<String, Object>> blocks) {
        StringBuilder builder = new StringBuilder();
        for (Map<String, Object> block : blocks) {
            if ("text".equals(asString(block.get("type")))) {
                builder.append(text(block.get("text")));
            }
        }
        return builder.toString();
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
