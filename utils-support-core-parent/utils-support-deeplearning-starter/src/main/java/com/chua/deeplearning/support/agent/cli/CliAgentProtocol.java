package com.chua.deeplearning.support.agent.cli;

import com.chua.common.support.ai.AiUsage;
import com.chua.common.support.ai.agent.AgentStreamEvent;
import com.chua.common.support.lang.json.JsonNode;
import com.chua.common.support.utils.PrivacyUtils;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Per-invocation parser for native CLI JSON protocols.
 *
 * <p>Native session continuation is separate from Agent HITL resume. Output
 * limits apply before publishing events. Incomplete streams are never successful.</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
final class CliAgentProtocol {

    /** Maximum accumulated textual output per invocation. */
    private static final int MAX_OUTPUT_CHARS = 4 * 1024 * 1024;

    /** Maximum tool preview length. */
    private static final int MAX_TOOL_CHARS = 8192;

    /** Maximum native failure detail length. */
    private static final int MAX_FAILURE_CHARS = 600;

    /** Prefix included in the native failure detail bound. */
    private static final String FAILURE_PREFIX = "Codex CLI: ";

    /** Receiver owned by the current invocation. */
    private final Consumer<AgentStreamEvent> receiver;

    /** Agent identifier displayed with events. */
    private final String agentId;

    /** Explicit invocation credential removed before native errors are published. */
    private final List<String> credentials;

    /** Previously published native item snapshots. */
    private final Map<String, String> snapshots = new HashMap<>();

    /** Native tool IDs already announced. */
    private final Set<String> toolStarts = new HashSet<>();

    /** Native tool IDs already completed. */
    private final Set<String> toolResults = new HashSet<>();

    /** Native tool names correlated with completion IDs. */
    private final Map<String, String> toolNames = new HashMap<>();

    /** Number of published text characters. */
    private int outputChars;

    /** Body characters, excluding reasoning summaries. */
    private int bodyChars;

    /** Whether the current Claude message has partial text. */
    private boolean messageHasDeltas;

    /** Native session/thread ID. */
    private String sessionId;

    /** Whether a successful native terminal event was observed. */
    private boolean complete;

    /** Native error mapped to a credential-free message. */
    private String failure;

    /** Last transient error; only used when no successful terminal event arrives. */
    private String transientError;

    /** Usage reported by this invocation. */
    private AiUsage usage;

    /**
     * Creates state for one process execution.
     *
     * @param agentId display identifier
     * @param receiver event receiver
     */
    CliAgentProtocol(String agentId, Consumer<AgentStreamEvent> receiver) {
        this(agentId, receiver, List.of());
    }

    /**
     * Creates state with the credential of the selected invocation channel.
     *
     * @param agentId display identifier
     * @param receiver event receiver
     * @param credential explicit channel credential, or null for a protocol-only caller
     */
    CliAgentProtocol(String agentId, Consumer<AgentStreamEvent> receiver, String credential) {
        this(agentId, receiver, credential == null ? List.of() : List.of(credential));
    }

    /** @param agentId display identifier @param receiver event receiver @param credentials channel secrets to redact */
    CliAgentProtocol(String agentId, Consumer<AgentStreamEvent> receiver, List<String> credentials) {
        this.agentId = agentId;
        this.receiver = receiver;
        this.credentials = credentials.stream().filter(value -> value != null && !value.isEmpty())
                .distinct().sorted(java.util.Comparator.comparingInt(String::length).reversed()).toList();
    }

    /**
     * Consumes one Claude Code stream-json event.
     *
     * @param node parsed native event
     */
    void claude(JsonNode node) {
        String type = text(node, "type");
        rememberSession(text(node, "session_id"));
        if ("stream_event".equals(type)) {
            claudePartial(node.get("event"));
        } else if ("assistant".equals(type) || "user".equals(type)) {
            JsonNode content = node.get("message").get("content");
            for (int index = 0; index < content.size(); index++) {
                JsonNode block = content.get(index);
                switch (text(block, "type")) {
                    case "text" -> {
                        if ("assistant".equals(type) && !messageHasDeltas) {
                            publishText(text(block, "text"), false);
                        }
                    }
                    case "tool_use" -> toolStart(text(block, "id"), text(block, "name"),
                            block.get("input").toString());
                    case "tool_result" -> toolResult(text(block, "tool_use_id"), "native-tool",
                            block.get("content").toString());
                    default -> { /* Non-text blocks are not user output. */ }
                }
            }
        } else if ("result".equals(type)) {
            JsonNode resultError = node.get("is_error");
            String subtype = text(node, "subtype");
            if (!resultError.isBoolean() || resultError.toBooleanValue()
                    || (!subtype.isEmpty() && !"success".equals(subtype))) {
                failure = "Claude Code CLI reported an unsuccessful result; check the channel and native permissions";
                return;
            }
            if (bodyChars == 0) {
                publishText(text(node, "result"), false);
            }
            JsonNode tokens = node.get("usage");
            if (tokens.isObject()) {
                int cached = nonNegative(tokens, "cache_read_input_tokens");
                int input = sum(nonNegative(tokens, "input_tokens"), cached,
                        nonNegative(tokens, "cache_creation_input_tokens"));
                int output = nonNegative(tokens, "output_tokens");
                usage = AiUsage.builder().inputTokens(input).outputTokens(output)
                        .totalTokens(sum(input, output)).cacheTokens(cached).build();
            }
            // total_cost_usd can include earlier resumed turns: do not charge it again.
            complete = true;
        } else if ("error".equals(type)) {
            failure = "Claude Code CLI reported a protocol error; check native CLI diagnostics";
        }
    }

    /**
     * Consumes a Claude native partial event.
     *
     * @param event native nested event
     */
    private void claudePartial(JsonNode event) {
        String type = text(event, "type");
        if ("message_start".equals(type)) {
            messageHasDeltas = false;
        } else if ("content_block_delta".equals(type)) {
            JsonNode delta = event.get("delta");
            if ("text_delta".equals(text(delta, "type"))) {
                messageHasDeltas = true;
                publishText(text(delta, "text"), false);
            } else if ("thinking_delta".equals(text(delta, "type"))) {
                publishText(text(delta, "thinking"), true);
            }
        } else if ("content_block_start".equals(type)) {
            JsonNode block = event.get("content_block");
            // Tool input is complete in the later assistant message; partial
            // content_block_start only contains an empty placeholder object.
            if ("text".equals(text(block, "type")) && !text(block, "text").isEmpty()) {
                messageHasDeltas = true;
                publishText(text(block, "text"), false);
            }
        }
    }

    /**
     * Consumes one Codex exec --json event.
     *
     * @param node parsed native event
     */
    void codex(JsonNode node) {
        String type = text(node, "type");
        if ("thread.started".equals(type)) {
            rememberSession(text(node, "thread_id"));
        } else if ("turn.completed".equals(type)) {
            JsonNode tokens = node.get("usage");
            if (tokens.isObject()) {
                int input = nonNegative(tokens, "input_tokens");
                int output = nonNegative(tokens, "output_tokens");
                usage = AiUsage.builder().inputTokens(input).outputTokens(output)
                        .totalTokens(sum(input, output))
                        .cacheTokens(nonNegative(tokens, "cached_input_tokens")).build();
            }
            complete = true;
        } else if ("turn.failed".equals(type)) {
            failure = detail(text(node.get("error"), "message"),
                    "Codex CLI reported an unsuccessful turn; check the channel and native permissions");
        } else if ("error".equals(type)) {
            // Reconnect / rate-limit errors are retried by Codex; a later
            // turn.completed decides success. Keep the message only for a
            // stream that ends without a terminal event.
            transientError = detail(text(node, "message"),
                    "Codex CLI reported a stream error; check the channel and native permissions");
        } else if (type.startsWith("item.")) {
            JsonNode item = node.get("item");
            String itemType = text(item, "type");
            String id = text(item, "id");
            if ("agent_message".equals(itemType) || "reasoning".equals(itemType)) {
                publishSnapshot(id, text(item, "text"), "reasoning".equals(itemType));
            } else if ("command_execution".equals(itemType) || "mcp_tool_call".equals(itemType)
                    || "file_change".equals(itemType)) {
                toolStart(id, itemType, preview(item.toString()));
                if ("item.completed".equals(type)) {
                    toolResult(id, itemType, preview(item.toString()));
                }
            }
        }
    }

    /**
     * Consumes one Antigravity CLI headless event.
     *
     * <p>Documented NDJSON shapes: {@code init} (run configuration),
     * {@code step_update} (per-step {@code state}, {@code step_type},
     * {@code text_delta}, {@code tool_info}) and {@code result} (terminal status,
     * response text and cumulative usage). Prompt input is the same protocol on
     * stdin.</p>
     *
     * @param node parsed native event
     */
    void antigravity(JsonNode node) {
        String event = text(node, "event");
        if ("init".equals(event)) {
            rememberSession(text(node, "conversation_id"));
            JsonNode init = node.get("init");
            if (init.isObject()) {
                rememberSession(text(init, "conversation_id"));
            }
        } else if ("step_update".equals(event)) {
            JsonNode step = node.get("step_update");
            if (!step.isObject()) {
                return;
            }
            rememberSession(text(step, "conversation_id"));
            String stepType = text(step, "step_type");
            String state = text(step, "state");
            if ("agent_response".equals(stepType)) {
                String delta = text(step, "text_delta");
                if (!delta.isEmpty()) {
                    publishText(delta, false);
                }
            } else if ("tool".equals(stepType)) {
                String id = "step-" + text(step, "step_index");
                String name = text(step, "tool_name");
                JsonNode info = step.get("tool_info");
                toolStart(id, name, info.isObject() ? info.toString() : "");
                if ("DONE".equals(state)) {
                    JsonNode error = info.isObject() ? info.get("error") : null;
                    if (error != null && error.isObject()) {
                        toolResult(id, name, error.toString());
                    } else {
                        toolResult(id, name, info.isObject() ? text(info, "output") : "");
                    }
                }
            }
        } else if ("result".equals(event)) {
            JsonNode result = node.get("result");
            if (!result.isObject()) {
                failure = detail("Antigravity CLI: ", "reported a result without a payload", null);
                return;
            }
            rememberSession(text(result, "conversation_id"));
            JsonNode tokens = result.get("usage");
            if (tokens.isObject()) {
                int cached = nonNegative(tokens, "cache_read_tokens");
                int input = nonNegative(tokens, "input_tokens");
                int output = nonNegative(tokens, "output_tokens");
                int thinking = nonNegative(tokens, "thinking_tokens");
                usage = AiUsage.builder().inputTokens(input).outputTokens(output)
                        .totalTokens(sum(input, output)).cacheTokens(cached)
                        .reasoningTokens(thinking).build();
            }
            String status = text(result, "status");
            if ("SUCCESS".equals(status)) {
                if (bodyChars == 0) {
                    publishText(text(result, "response"), false);
                }
                complete = true;
            } else {
                failure = detail("Antigravity CLI: ", text(result, "error"),
                        "ended with status " + (status.isEmpty() ? "unknown" : status)
                                + "; check native CLI diagnostics and sign-in");
            }
        }
    }

    /**
     * Publishes only new characters in a cumulative native item snapshot.
     *
     * @param id item identifier
     * @param current current cumulative text
     * @param thinking whether this is a reasoning item
     */
    private void publishSnapshot(String id, String current, boolean thinking) {
        String key = (thinking ? "thinking:" : "text:") + id;
        String previous = snapshots.getOrDefault(key, "");
        if (current.equals(previous)) {
            return;
        }
        if (!current.startsWith(previous)) {
            throw new IllegalStateException("Native CLI replaced an already published text item");
        }
        publishText(current.substring(previous.length()), thinking);
        snapshots.put(key, current);
    }

    /**
     * Emits a bounded text delta.
     *
     * @param value delta text
     * @param thinking whether this is a reasoning delta
     */
    private void publishText(String value, boolean thinking) {
        if (value.isEmpty()) {
            return;
        }
        if (value.length() > MAX_OUTPUT_CHARS - outputChars) {
            throw new IllegalStateException("Native CLI output exceeded the character limit");
        }
        outputChars += value.length();
        if (!thinking) {
            bodyChars += value.length();
        }
        receiver.accept(thinking ? AgentStreamEvent.thinkingDelta(agentId, value)
                : AgentStreamEvent.reasoningDelta(agentId, value));
    }

    /**
     * Emits a native tool start once.
     *
     * @param id native tool identifier
     * @param name tool name
     * @param input tool input preview
     */
    private void toolStart(String id, String name, String input) {
        if (toolStarts.add(id)) {
            toolNames.put(id, name);
            receiver.accept(AgentStreamEvent.builder().type(AgentStreamEvent.Type.TOOL_START)
                    .agentId(agentId).toolName(name).toolInput(preview(input))
                    .timestamp(System.currentTimeMillis()).build());
        }
    }

    /**
     * Emits a native tool completion once.
     *
     * @param id native tool identifier
     * @param name tool name
     * @param output tool output preview
     */
    private void toolResult(String id, String name, String output) {
        if (toolResults.add(id)) {
            receiver.accept(AgentStreamEvent.builder().type(AgentStreamEvent.Type.TOOL_RESULT)
                    .agentId(agentId).toolName(toolNames.getOrDefault(id, name)).toolOutput(preview(output))
                    .timestamp(System.currentTimeMillis()).build());
        }
    }

    /**
     * Validates and remembers a native UUID without permitting path fragments.
     *
     * @param value native identifier
     */
    private void rememberSession(String value) {
        if (!value.isEmpty()) {
            if (!value.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
                throw new IllegalStateException("Native CLI returned an invalid session identifier");
            }
            sessionId = value;
        }
    }

    /** @return native session ID, or null before initialization */
    String sessionId() {
        return sessionId;
    }

    /** @return whether a successful terminal event was observed */
    boolean complete() {
        return complete && failure == null;
    }

    /** @return credential-free native failure, or null */
    String failure() {
        return failure != null ? failure : (complete ? null : transientError);
    }

    /** @return this invocation's native usage, or null when absent */
    AiUsage usage() {
        return usage;
    }

    /**
     * Reads text without representing absent fields as the literal null.
     *
     * @param node object node
     * @param key property name
     * @return text or empty string
     */
    static String text(JsonNode node, String key) {
        JsonNode value = node.get(key);
        return value.isNull() || value.isMissingValue() ? "" : value.toStringValue();
    }

    /**
     * Reads a non-negative bounded native token count.
     *
     * @param node usage object
     * @param key field name
     * @return bounded count
     */
    private static int nonNegative(JsonNode node, String key) {
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0, node.get(key).toLongValue()));
    }

    /**
     * Sums token counts without integer overflow.
     *
     * @param values non-negative counts
     * @return bounded sum
     */
    private static int sum(int... values) {
        long result = 0;
        for (int value : values) {
            result += value;
        }
        return (int) Math.min(Integer.MAX_VALUE, result);
    }

    /**
     * Bounds and flattens a native failure message.
     *
     * @param message native message, possibly multi-line
     * @param fallback generic message when the native message is absent
     * @return credential-free single-line failure
     */
    private String detail(String message, String fallback) {
        return detail(FAILURE_PREFIX, message, fallback);
    }

    /**
     * Bounds and flattens a native failure message with an explicit prefix.
     *
     * @param prefix  native CLI display prefix
     * @param message native message, possibly multi-line
     * @param fallback generic message when the native message is absent
     * @return credential-free single-line failure
     */
    private String detail(String prefix, String message, String fallback) {
        if (message == null || message.isBlank()) {
            return fallback;
        }
        String sanitized = message;
        for (String credential : credentials) {
            sanitized = sanitized.replace(credential, PrivacyUtils.hidePassword(credential));
        }
        String oneLine = sanitized.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ')
                .replace('\u2028', ' ').replace('\u2029', ' ').trim();
        int detailLimit = MAX_FAILURE_CHARS - prefix.length();
        if (oneLine.length() > detailLimit) {
            oneLine = oneLine.substring(0, detailLimit - 1) + "…";
        }
        return prefix + oneLine;
    }

    /**
     * Limits the size of a tool preview.
     *
     * @param value native tool representation
     * @return preview
     */
    private static String preview(String value) {
        return value.length() <= MAX_TOOL_CHARS ? value : value.substring(0, MAX_TOOL_CHARS) + "…";
    }
}
