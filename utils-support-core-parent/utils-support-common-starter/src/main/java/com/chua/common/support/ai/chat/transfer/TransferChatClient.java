package com.chua.common.support.ai.chat.transfer;

import com.chua.common.support.ai.AiUsage;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import com.chua.common.support.ai.chat.ChatClientType;
import com.chua.common.support.ai.chat.ChatMessage;
import com.chua.common.support.ai.chat.ChatResponse;
import com.chua.common.support.ai.chat.ChatSyncResponse;
import com.chua.common.support.ai.chat.ChatTool;
import com.chua.common.support.ai.chat.ChatToolCallData;
import com.chua.common.support.ai.chat.ModelDefinition;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.network.server.transfer.TransferConnector;
import com.chua.common.support.network.server.transfer.TransferContext;
import com.chua.common.support.network.server.transfer.TransferFrame;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.utils.StringUtils;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * 协议桥接 ChatClient。
 *
 * <p>由 {@link ChatClient#create(ChatClientSetting)} 在 {@code setting.transferConnector}
 * 非空时自动装配：按所选 {@link TransferConnector} 声明的输入/输出协议，把对话请求
 * 构造成「输入协议」报文，经连接器转换为「输出协议」后真实转发到目标端，
 * 再把响应还原为「输入协议」并解析回 {@link ChatSyncResponse}。</p>
 *
 * <p>适用于调用方协议与上游协议不一致的桥接场景，例如调用方使用 OpenAI Responses、
 * 上游只提供 Chat Completions（连接器 {@code response-to-chat}），或 Claude Code
 * 客户端直连只提供 Responses 端点的网关（连接器 {@code claude-code-to-response}）。</p>
 *
 * <p>其余能力（模型目录、链式配置、设置读取）全部委托给被包装客户端，
 * 不改变其可观测行为。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public class TransferChatClient implements ChatClient {

    /**
     * OpenAI Responses 协议标识
     */
    public static final String PROTOCOL_RESPONSES = "openai-responses";

    /**
     * Chat Completions 协议标识
     */
    public static final String PROTOCOL_CHAT = "openai-chat";

    /**
     * Claude Code（Anthropic Messages）协议标识
     */
    public static final String PROTOCOL_CLAUDE_CODE = "claude-code";

    /**
     * Google Gemini 协议标识
     */
    public static final String PROTOCOL_GEMINI = "gemini";

    /**
     * 支持的协议标识
     */
    private static final List<String> SUPPORTED_PROTOCOLS =
            List.of(PROTOCOL_RESPONSES, PROTOCOL_CHAT, PROTOCOL_CLAUDE_CODE, PROTOCOL_GEMINI);

    /**
     * 默认请求超时（毫秒）
     */
    private static final long DEFAULT_TIMEOUT_MILLIS = 120_000L;

    /**
     * Claude 协议未给输出上限时使用的默认值（该协议要求必填 {@code max_tokens}）
     */
    private static final int DEFAULT_CLAUDE_MAX_TOKENS = 4096;

    /**
     * 被包装客户端
     */
    private final ChatClient delegate;

    /**
     * 协议转换连接器
     */
    private final TransferConnector connector;

    /**
     * 调用方协议（报文输入协议）
     */
    private final String inputType;

    /**
     * 上游协议（报文输出协议）
     */
    private final String outputType;

    /**
     * 上游基础地址
     */
    private final String target;

    /**
     * 当前模型
     */
    private String model;

    /**
     * 系统提示词
     */
    private String system;

    /**
     * 输出上限
     */
    private Integer maxTokens;

    /**
     * 温度
     */
    private Double temperature;

    /**
     * 工具定义（与 delegate 同步，桥接时按目标协议转换）
     */
    private final List<ChatTool> tools = new ArrayList<>();

    /**
     * 工具选择策略（与 delegate 同步）
     */
    private String toolChoice;

    /**
     * 宿主回放的历史消息（{@code addUserHistory}/{@code addAssistantHistory}/{@code history}）。
     *
     * <p>协议桥接不经过 delegate 的请求实现，历史必须由本类保存并在每帧重建，
     * 否则多轮与工具结果在桥接处丢失。</p>
     */
    private final List<ChatMessage> historyMessages = new ArrayList<>();

    /**
     * 私有构造：只能经 {@link #wrap(ChatClient, String)} 创建。
     *
     * @param delegate   被包装客户端
     * @param connector  协议转换连接器
     * @param inputType  调用方协议
     * @param outputType 上游协议
     * @param target     上游基础地址
     */
    private TransferChatClient(ChatClient delegate, TransferConnector connector,
                               String inputType, String outputType, String target) {
        this.delegate = delegate;
        this.connector = connector;
        this.inputType = inputType;
        this.outputType = outputType;
        this.target = target;
        this.model = delegate.getModel();
    }

    /**
     * 按连接器名包装客户端。
     *
     * <p>连接器未注册、协议不受支持或上游地址缺失时，记录告警并返回原客户端，
     * 保证 {@code create} 不会因桥接配置失败而整体不可用。</p>
     *
     * @param delegate      被包装客户端
     * @param connectorName 连接器 SPI 名
     * @return 包装后的客户端；无法桥接时返回原客户端
     */
    public static ChatClient wrap(ChatClient delegate, String connectorName) {
        if (delegate == null || StringUtils.isBlank(connectorName)) {
            return delegate;
        }
        TransferConnector connector = ServiceProvider.of(TransferConnector.class).getExtension(connectorName);
        if (connector == null) {
            log.warn("[TransferChatClient] 协议转换连接器 {} 未注册，跳过协议桥接", connectorName);
            return delegate;
        }
        return wrap(delegate, connector);
    }

    /**
     * 按连接器实例包装客户端。
     *
     * <p>与按名称包装等价，但供 {@code Agent.connector(TransferConnector)} 这类
     * 已持有实例的调用方使用；连接器不可桥接时返回原客户端。</p>
     *
     * @param delegate  被包装客户端
     * @param connector 连接器实例
     * @return 包装后的客户端；无法桥接时返回原客户端
     */
    public static ChatClient wrap(ChatClient delegate, TransferConnector connector) {
        if (delegate == null || connector == null) {
            return delegate;
        }
        String input = connector.capability().inputType();
        String output = connector.capability().outputType();
        if (!SUPPORTED_PROTOCOLS.contains(input) || !SUPPORTED_PROTOCOLS.contains(output)) {
            log.warn("[TransferChatClient] 连接器 {} 的协议方向不受支持（{} → {}），跳过协议桥接",
                    connector.capability().name(), input, output);
            return delegate;
        }
        String baseUrl = delegate.getBaseUrl();
        if (StringUtils.isBlank(baseUrl)) {
            ChatClientSetting setting = delegate.getSetting();
            baseUrl = setting == null ? null : setting.getBaseUrl();
        }
        if (StringUtils.isBlank(baseUrl)) {
            log.warn("[TransferChatClient] 连接器 {} 需要上游地址，但客户端未配置 baseUrl，跳过协议桥接",
                    connector.capability().name());
            return delegate;
        }
        return new TransferChatClient(delegate, connector, input, output, baseUrl);
    }

    /**
     * 当前协议转换连接器。
     *
     * @return 连接器实例
     */
    public TransferConnector connector() {
        return connector;
    }

    @Override
    public String chatSync(String prompt) {
        ChatSyncResponse response = chatSyncWithResponse(prompt);
        return response == null ? null : response.getText();
    }

    @Override
    public ChatSyncResponse chatSyncWithResponse(String prompt) {
        return toSyncResponse(transferBody(prompt));
    }

    @Override
    public void chat(String prompt, Consumer<ChatResponse> consumer, Runnable onComplete, Consumer<Throwable> onError) {
        try {
            Map<String, Object> body = transferBody(prompt);
            String text = extractText(body);
            if (!text.isEmpty()) {
                consumer.accept(ChatResponse.builder()
                        .state(ChatResponse.State.STREAMING)
                        .content(text)
                        .build());
            }
            consumer.accept(ChatResponse.builder()
                    .state(ChatResponse.State.STOP)
                    .usage(usageOf(body))
                    .toolCalls(extractToolCalls(body))
                    .build());
            onComplete.run();
        } catch (Throwable ex) {
            consumer.accept(ChatResponse.builder()
                    .state(ChatResponse.State.ERROR)
                    .errorMessage(ex.getMessage())
                    .build());
            onError.accept(ex);
        }
    }

    @Override
    public CompletableFuture<ChatSyncResponse> chatAsync(String prompt) {
        return CompletableFuture.supplyAsync(() -> chatSyncWithResponse(prompt));
    }

    @Override
    public ChatClient provider(String provider) {
        delegate.provider(provider);
        return this;
    }

    @Override
    public ChatClient model(String model) {
        this.model = model;
        delegate.model(model);
        return this;
    }

    @Override
    public ChatClient system(String system) {
        this.system = system;
        delegate.system(system);
        return this;
    }

    @Override
    public ChatClient temperature(double temperature) {
        this.temperature = temperature;
        delegate.temperature(temperature);
        return this;
    }

    @Override
    public ChatClient maxTokens(int maxTokens) {
        this.maxTokens = maxTokens;
        delegate.maxTokens(maxTokens);
        return this;
    }

    @Override
    public ChatClient addImage(String imageUrl) {
        delegate.addImage(imageUrl);
        return this;
    }

    @Override
    public ChatClient addUserHistory(String content) {
        this.historyMessages.add(ChatMessage.builder().role("user").content(content).build());
        delegate.addUserHistory(content);
        return this;
    }

    @Override
    public ChatClient addAssistantHistory(String content) {
        this.historyMessages.add(ChatMessage.builder().role("assistant").content(content).build());
        delegate.addAssistantHistory(content);
        return this;
    }

    @Override
    public ChatClient history(List<ChatMessage> messages) {
        this.historyMessages.clear();
        if (messages != null) {
            this.historyMessages.addAll(messages);
        }
        delegate.history(messages);
        return this;
    }

    @Override
    public ChatClient tools(List<ChatTool> tools) {
        if (tools != null) {
            this.tools.clear();
            this.tools.addAll(tools);
        }
        delegate.tools(tools);
        return this;
    }

    @Override
    public ChatClient tool(ChatTool tool) {
        if (tool != null) {
            this.tools.add(tool);
        }
        delegate.tool(tool);
        return this;
    }

    @Override
    public ChatClient toolChoice(String toolChoice) {
        this.toolChoice = toolChoice;
        delegate.toolChoice(toolChoice);
        return this;
    }

    @Override
    public ChatClient addAttachment(String name, byte[] data, String mimeType) {
        delegate.addAttachment(name, data, mimeType);
        return this;
    }

    @Override
    public ChatClient addAttachmentUrl(String name, String url, String mimeType) {
        delegate.addAttachmentUrl(name, url, mimeType);
        return this;
    }

    @Override
    public ChatClient session(String sessionId) {
        delegate.session(sessionId);
        return this;
    }

    @Override
    public ChatClient newChat() {
        this.historyMessages.clear();
        delegate.newChat();
        return this;
    }

    @Override
    public List<ModelDefinition> models() {
        return delegate.models();
    }

    @Override
    public List<String> listModels() {
        return delegate.listModels();
    }

    @Override
    public void close() {
        delegate.close();
    }

    @Override
    public ChatClientSetting getSetting() {
        return delegate.getSetting();
    }

    @Override
    public ChatClientType type() {
        return delegate.type();
    }

    @Override
    public String getModel() {
        return model != null ? model : delegate.getModel();
    }

    // ======================== 内部方法 ========================

    /**
     * 构造传输上下文。
     *
     * @return 传输上下文
     */
    private TransferContext context() {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("headers", headers());
        return new TransferContext(inputType, null, config);
    }

    /**
     * 构造上游请求头。
     *
     * @return 请求头
     */
    private Map<String, Object> headers() {
        Map<String, Object> headers = new LinkedHashMap<>();
        Map.Entry<String, String> auth = delegate.resolveAuthHeader();
        if (auth != null && auth.getKey() != null && auth.getValue() != null) {
            headers.put(auth.getKey(), auth.getValue());
        }
        ChatClientSetting setting = delegate.getSetting();
        if (setting != null && setting.getExtraHeaders() != null) {
            headers.putAll(setting.getExtraHeaders());
        }
        if (PROTOCOL_CLAUDE_CODE.equals(inputType)) {
            headers.put("anthropic-version", "2023-06-01");
        }
        return headers;
    }

    /**
     * 构造调用方协议请求帧。
     *
     * @param prompt 用户输入
     * @return 请求帧
     */
    private TransferFrame request(String prompt) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", getModel());
        if (temperature != null) {
            body.put("temperature", temperature);
        }
        String systemPrompt = system;
        switch (inputType) {
            case PROTOCOL_RESPONSES -> {
                if (StringUtils.isNotBlank(systemPrompt)) {
                    body.put("instructions", systemPrompt);
                }
                body.put("input", responsesInput(prompt));
                if (maxTokens != null) {
                    body.put("max_output_tokens", maxTokens);
                }
            }
            case PROTOCOL_CHAT -> {
                body.put("messages", chatMessages(prompt));
                if (maxTokens != null) {
                    body.put("max_tokens", maxTokens);
                }
            }
            case PROTOCOL_CLAUDE_CODE -> {
                if (StringUtils.isNotBlank(systemPrompt)) {
                    body.put("system", systemPrompt);
                }
                body.put("messages", claudeMessages(prompt));
                body.put("max_tokens", maxTokens != null ? maxTokens : DEFAULT_CLAUDE_MAX_TOKENS);
            }
            case PROTOCOL_GEMINI -> {
                body.put("model", getModel());
                if (StringUtils.isNotBlank(systemPrompt)) {
                    Map<String, Object> instruction = new LinkedHashMap<>();
                    instruction.put("parts", List.of(Map.of("text", systemPrompt)));
                    body.put("systemInstruction", instruction);
                }
                body.put("contents", geminiContents(prompt));
                Map<String, Object> generation = new LinkedHashMap<>();
                if (temperature != null) {
                    generation.put("temperature", temperature);
                }
                if (maxTokens != null) {
                    generation.put("maxOutputTokens", maxTokens);
                }
                if (!generation.isEmpty()) {
                    body.put("generationConfig", generation);
                }
            }
            default -> {
                // 不支持的方向已在 wrap 阶段拒绝，这里保持原样
            }
        }

        // 工具定义按调用方协议下发；连接器的能力位声明了 toolCall，转换器负责
        // 把它翻译成目标协议（Chat ↔ Responses ↔ Claude ↔ Gemini）。
        if (!tools.isEmpty()) {
            switch (inputType) {
                case PROTOCOL_CHAT -> body.put("tools", chatTools());
                case PROTOCOL_RESPONSES -> body.put("tools", responsesTools());
                case PROTOCOL_CLAUDE_CODE -> body.put("tools", claudeTools());
                case PROTOCOL_GEMINI -> body.put("tools", geminiTools());
                default -> {
                    // 非对话协议不携带工具
                }
            }
        }
        if (StringUtils.isNotBlank(toolChoice)) {
            body.put("tool_choice", toolChoice);
        }

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("uri", endpoint());
        metadata.put("method", "POST");
        metadata.put("contentType", "application/json");
        return new TransferFrame(TransferFrame.Type.REQUEST,
                Json.toJsonByte(body), metadata);
    }

    /**
     * 重建 Chat Completions 消息（系统提示 + 历史 + 本轮输入）。
     *
     * @param prompt 本轮用户输入
     * @return 消息数组
     */
    private List<Map<String, Object>> chatMessages(String prompt) {
        List<Map<String, Object>> messages = new ArrayList<>();
        if (StringUtils.isNotBlank(system)) {
            messages.add(message("system", system));
        }
        for (ChatMessage historyMessage : historyMessages) {
            String role = historyMessage.getRole();
            if (StringUtils.isBlank(role)) {
                continue;
            }
            if ("system".equalsIgnoreCase(role)) {
                messages.add(message("system", historyMessage.getContent()));
                continue;
            }
            if ("tool".equalsIgnoreCase(role)) {
                Map<String, Object> tool = new LinkedHashMap<>();
                tool.put("role", "tool");
                tool.put("tool_call_id", historyMessage.getToolCallId());
                tool.put("content", historyMessage.getContent() == null ? "" : historyMessage.getContent());
                messages.add(tool);
                continue;
            }
            Map<String, Object> item = message(role, historyMessage.getContent());
            if (historyMessage.getToolCalls() != null && !historyMessage.getToolCalls().isEmpty()) {
                item.put("tool_calls", chatToolCalls(historyMessage.getToolCalls()));
            }
            messages.add(item);
        }
        messages.add(message("user", prompt));
        return messages;
    }

    /**
     * 重建 Responses 输入项（历史 + 本轮输入）。
     *
     * @param prompt 本轮用户输入
     * @return 输入项数组
     */
    private List<Map<String, Object>> responsesInput(String prompt) {
        List<Map<String, Object>> input = new ArrayList<>();
        for (ChatMessage historyMessage : historyMessages) {
            String role = historyMessage.getRole();
            if (StringUtils.isBlank(role)) {
                continue;
            }
            if ("tool".equalsIgnoreCase(role)) {
                Map<String, Object> output = new LinkedHashMap<>();
                output.put("type", "function_call_output");
                output.put("call_id", historyMessage.getToolCallId());
                output.put("output", historyMessage.getContent() == null ? "" : historyMessage.getContent());
                input.add(output);
                continue;
            }
            if ("assistant".equalsIgnoreCase(role)
                    && historyMessage.getToolCalls() != null && !historyMessage.getToolCalls().isEmpty()) {
                if (StringUtils.isNotBlank(historyMessage.getContent())) {
                    input.add(item("assistant", historyMessage.getContent()));
                }
                for (ChatToolCallData call : historyMessage.getToolCalls()) {
                    Map<String, Object> functionCall = new LinkedHashMap<>();
                    functionCall.put("type", "function_call");
                    functionCall.put("call_id", call.getId());
                    functionCall.put("name", call.getName());
                    functionCall.put("arguments", call.getArguments() == null ? "{}" : call.getArguments());
                    input.add(functionCall);
                }
                continue;
            }
            input.add(item(role, historyMessage.getContent()));
        }
        input.add(item("user", prompt));
        return input;
    }

    /**
     * 重建 Claude Messages 消息（历史 + 本轮输入）。
     *
     * @param prompt 本轮用户输入
     * @return 消息数组
     */
    private List<Map<String, Object>> claudeMessages(String prompt) {
        List<Map<String, Object>> messages = new ArrayList<>();
        for (ChatMessage historyMessage : historyMessages) {
            String role = historyMessage.getRole();
            if (StringUtils.isBlank(role) || "system".equalsIgnoreCase(role)) {
                continue;
            }
            if ("tool".equalsIgnoreCase(role)) {
                Map<String, Object> block = new LinkedHashMap<>();
                block.put("type", "tool_result");
                block.put("tool_use_id", historyMessage.getToolCallId());
                block.put("content", historyMessage.getContent() == null ? "" : historyMessage.getContent());
                Map<String, Object> message = new LinkedHashMap<>();
                message.put("role", "user");
                message.put("content", List.of(block));
                messages.add(message);
                continue;
            }
            if ("assistant".equalsIgnoreCase(role)
                    && historyMessage.getToolCalls() != null && !historyMessage.getToolCalls().isEmpty()) {
                List<Map<String, Object>> blocks = new ArrayList<>();
                if (StringUtils.isNotBlank(historyMessage.getContent())) {
                    Map<String, Object> text = new LinkedHashMap<>();
                    text.put("type", "text");
                    text.put("text", historyMessage.getContent());
                    blocks.add(text);
                }
                for (ChatToolCallData call : historyMessage.getToolCalls()) {
                    Map<String, Object> block = new LinkedHashMap<>();
                    block.put("type", "tool_use");
                    block.put("id", call.getId());
                    block.put("name", call.getName());
                    block.put("input", parseArguments(call.getArguments()));
                    blocks.add(block);
                }
                Map<String, Object> message = new LinkedHashMap<>();
                message.put("role", "assistant");
                message.put("content", blocks);
                messages.add(message);
                continue;
            }
            messages.add(message(role, historyMessage.getContent()));
        }
        messages.add(message("user", prompt));
        return messages;
    }

    /**
     * 重建 Gemini contents（历史 + 本轮输入）。
     *
     * @param prompt 本轮用户输入
     * @return contents 数组
     */
    private List<Map<String, Object>> geminiContents(String prompt) {
        List<Map<String, Object>> contents = new ArrayList<>();
        for (ChatMessage historyMessage : historyMessages) {
            String role = historyMessage.getRole();
            if (StringUtils.isBlank(role) || "system".equalsIgnoreCase(role)) {
                continue;
            }
            List<Map<String, Object>> parts = new ArrayList<>();
            if (StringUtils.isNotBlank(historyMessage.getContent())) {
                parts.add(Map.of("text", historyMessage.getContent()));
            }
            if ("tool".equalsIgnoreCase(role)) {
                Map<String, Object> response = new LinkedHashMap<>();
                response.put("name", historyMessage.getToolCallId() == null ? "" : historyMessage.getToolCallId());
                response.put("response", Map.of("output",
                        historyMessage.getContent() == null ? "" : historyMessage.getContent()));
                parts.add(Map.of("functionResponse", response));
                contents.add(geminiContent("user", parts));
                continue;
            }
            if (historyMessage.getToolCalls() != null) {
                for (ChatToolCallData call : historyMessage.getToolCalls()) {
                    Map<String, Object> functionCall = new LinkedHashMap<>();
                    functionCall.put("name", call.getName());
                    functionCall.put("args", parseArguments(call.getArguments()));
                    parts.add(Map.of("functionCall", functionCall));
                }
            }
            if (parts.isEmpty()) {
                parts.add(Map.of("text", ""));
            }
            contents.add(geminiContent("assistant".equalsIgnoreCase(role) ? "model" : "user", parts));
        }
        contents.add(geminiContent("user", List.of(Map.of("text", prompt == null ? "" : prompt))));
        return contents;
    }

    /**
     * 构造 Gemini 内容块。
     *
     * @param role  Gemini 角色
     * @param parts 内容片段
     * @return 内容块
     */
    private Map<String, Object> geminiContent(String role, List<Map<String, Object>> parts) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("role", role);
        content.put("parts", parts);
        return content;
    }

    /**
     * Chat 工具定义数组。
     *
     * @return Chat Completions {@code tools}
     */
    private List<Map<String, Object>> chatTools() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (ChatTool tool : tools) {
            Map<String, Object> function = new LinkedHashMap<>();
            function.put("name", tool.getName());
            if (tool.getDescription() != null) {
                function.put("description", tool.getDescription());
            }
            if (tool.getParameters() != null) {
                function.put("parameters", tool.getParameters());
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", "function");
            item.put("function", function);
            result.add(item);
        }
        return result;
    }

    /**
     * Responses 工具定义数组。
     *
     * @return Responses {@code tools}
     */
    private List<Map<String, Object>> responsesTools() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (ChatTool tool : tools) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", "function");
            item.put("name", tool.getName());
            if (tool.getDescription() != null) {
                item.put("description", tool.getDescription());
            }
            if (tool.getParameters() != null) {
                item.put("parameters", tool.getParameters());
            }
            result.add(item);
        }
        return result;
    }

    /**
     * Claude 工具定义数组。
     *
     * @return Anthropic {@code tools}
     */
    private List<Map<String, Object>> claudeTools() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (ChatTool tool : tools) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", tool.getName());
            if (tool.getDescription() != null) {
                item.put("description", tool.getDescription());
            }
            item.put("input_schema", tool.getParameters() == null
                    ? Map.of("type", "object", "properties", Map.of()) : tool.getParameters());
            result.add(item);
        }
        return result;
    }

    /**
     * Gemini 工具定义数组。
     *
     * @return Gemini {@code tools}
     */
    private List<Map<String, Object>> geminiTools() {
        List<Map<String, Object>> declarations = new ArrayList<>();
        for (ChatTool tool : tools) {
            Map<String, Object> declaration = new LinkedHashMap<>();
            declaration.put("name", tool.getName());
            if (tool.getDescription() != null) {
                declaration.put("description", tool.getDescription());
            }
            if (tool.getParameters() != null) {
                declaration.put("parameters", tool.getParameters());
            }
            declarations.add(declaration);
        }
        return List.of(Map.of("functionDeclarations", declarations));
    }

    /**
     * Chat 历史工具调用转换为报文数组。
     *
     * @param toolCalls 工具调用
     * @return 报文数组
     */
    private List<Map<String, Object>> chatToolCalls(List<ChatToolCallData> toolCalls) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (ChatToolCallData call : toolCalls) {
            Map<String, Object> function = new LinkedHashMap<>();
            function.put("name", call.getName());
            function.put("arguments", call.getArguments() == null ? "{}" : call.getArguments());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", call.getId());
            item.put("type", "function");
            item.put("function", function);
            result.add(item);
        }
        return result;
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
                Map<String, Object> parsed = Json.fromJson(chars.toString());
                return parsed == null ? new LinkedHashMap<>() : parsed;
            } catch (Exception ignored) {
                return new LinkedHashMap<>();
            }
        }
        return new LinkedHashMap<>();
    }

    /**
     * 解析上游地址为完整端点。
     *
     * @return 完整端点
     */
    private String endpoint() {
        String base = target == null ? "" : target.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String path = pathOf(outputType);
        if (path.isEmpty()) {
            return base;
        }
        if (base.endsWith(path)) {
            return base;
        }
        if (base.endsWith("/v1")) {
            return base + path.substring("/v1".length());
        }
        return base + path;
    }

    /**
     * 协议端点路径。
     *
     * @param protocol 协议标识
     * @return 端点路径，未知协议返回空串
     */
    private String pathOf(String protocol) {
        return switch (protocol) {
            case PROTOCOL_RESPONSES -> "/v1/responses";
            case PROTOCOL_CHAT -> "/v1/chat/completions";
            case PROTOCOL_CLAUDE_CODE -> "/v1/messages";
            case PROTOCOL_GEMINI -> geminiPath();
            default -> "";
        };
    }

    /**
     * Gemini 生成端点路径（模型名位于路径中）。
     *
     * @return 端点路径
     */
    private String geminiPath() {
        String current = getModel();
        if (StringUtils.isBlank(current)) {
            ChatClientSetting setting = delegate.getSetting();
            current = setting == null ? null : setting.getModel();
        }
        return "/v1beta/models/" + (StringUtils.isBlank(current) ? "unknown" : current) + ":generateContent";
    }

    /**
     * 执行一次协议桥接并返回响应载荷。
     *
     * @param prompt 用户输入
     * @return 响应载荷
     */
    private Map<String, Object> transferBody(String prompt) {
        TransferFrame frame = connector
                .transferOnce(context(), request(prompt))
                .block(timeout());
        if (frame == null) {
            throw new IllegalStateException("协议转换连接器未返回响应帧: " + connector.capability().name());
        }
        Map<String, Object> body = parsePayload(frame.payload());
        int status = frame.metadata().get("status") instanceof Number number ? number.intValue() : 200;
        if (status >= 400) {
            String text = extractText(body);
            throw new IllegalStateException("协议转换请求失败: HTTP " + status
                    + (text.isEmpty() ? "" : " " + text));
        }
        return body;
    }

    /**
     * 解析响应载荷为同步结果。
     *
     * @param body 响应载荷
     * @return 同步结果
     */
    private ChatSyncResponse toSyncResponse(Map<String, Object> body) {
        return new ChatSyncResponse(extractText(body), usageOf(body));
    }

    /**
     * 解析载荷为映射。
     *
     * @param payload 载荷
     * @return 映射；无法解析返回空映射
     */
    private Map<String, Object> parsePayload(Object payload) {
        String json;
        if (payload instanceof byte[] bytes) {
            json = new String(bytes, StandardCharsets.UTF_8);
        } else if (payload instanceof CharSequence chars) {
            json = chars.toString();
        } else {
            return Map.of();
        }
        try {
            Map<String, Object> map = Json.fromJson(json);
            return map == null ? Map.of() : map;
        } catch (Exception ex) {
            return Map.of();
        }
    }

    /**
     * 按调用方协议抽取响应文本。
     *
     * @param body 响应载荷
     * @return 文本，缺失返回空串
     */
    private String extractText(Map<String, Object> body) {
        if (body.isEmpty()) {
            return "";
        }
        return switch (inputType) {
            case PROTOCOL_RESPONSES -> responsesText(body);
            case PROTOCOL_CHAT -> chatText(body);
            case PROTOCOL_CLAUDE_CODE -> claudeText(body);
            case PROTOCOL_GEMINI -> geminiText(body);
            default -> "";
        };
    }

    /**
     * 按调用方协议抽取工具调用。
     *
     * @param body 响应载荷
     * @return 工具调用；没有返回空列表
     */
    private List<ChatToolCallData> extractToolCalls(Map<String, Object> body) {
        if (body.isEmpty()) {
            return List.of();
        }
        List<ChatToolCallData> result = new ArrayList<>();
        switch (inputType) {
            case PROTOCOL_CHAT -> {
                for (Map<String, Object> choice : maps(body.get("choices"))) {
                    Map<String, Object> message = asMap(choice.get("message"));
                    for (Map<String, Object> call : maps(message.get("tool_calls"))) {
                        Map<String, Object> function = asMap(call.get("function"));
                        result.add(ChatToolCallData.builder()
                                .index(result.size())
                                .id(asString(call.get("id")))
                                .name(asString(function.get("name")))
                                .arguments(asString(function.get("arguments")))
                                .build());
                    }
                }
            }
            case PROTOCOL_RESPONSES -> {
                for (Map<String, Object> item : maps(body.get("output"))) {
                    if (!"function_call".equals(asString(item.get("type")))) {
                        continue;
                    }
                    result.add(ChatToolCallData.builder()
                            .index(result.size())
                            .id(asString(item.get("call_id") != null ? item.get("call_id") : item.get("id")))
                            .name(asString(item.get("name")))
                            .arguments(asString(item.get("arguments")))
                            .build());
                }
            }
            case PROTOCOL_CLAUDE_CODE -> {
                for (Map<String, Object> block : maps(body.get("content"))) {
                    if (!"tool_use".equals(asString(block.get("type")))) {
                        continue;
                    }
                    Object input = block.get("input");
                    result.add(ChatToolCallData.builder()
                            .index(result.size())
                            .id(asString(block.get("id")))
                            .name(asString(block.get("name")))
                            .arguments(input == null ? "{}" : Json.toJson(input))
                            .build());
                }
            }
            case PROTOCOL_GEMINI -> {
                for (Map<String, Object> candidate : maps(body.get("candidates"))) {
                    Map<String, Object> content = asMap(candidate.get("content"));
                    for (Map<String, Object> part : maps(content.get("parts"))) {
                        Map<String, Object> call = asMap(part.get("functionCall"));
                        if (call.isEmpty()) {
                            continue;
                        }
                        Object args = call.get("args");
                        result.add(ChatToolCallData.builder()
                                .index(result.size())
                                .name(asString(call.get("name")))
                                .arguments(args == null ? "{}" : Json.toJson(args))
                                .build());
                    }
                }
            }
            default -> {
                // 非对话协议没有工具调用
            }
        }
        return result;
    }

    /**
     * 值转映射。
     *
     * @param value 值
     * @return 映射；非映射返回空映射
     */
    private Map<String, Object> asMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, item) -> result.put(String.valueOf(key), item));
            return result;
        }
        return Map.of();
    }

    /**
     * 值转映射数组。
     *
     * @param value 值
     * @return 映射数组；非数组返回空列表
     */
    private List<Map<String, Object>> maps(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : list) {
            Map<String, Object> map = asMap(item);
            if (!map.isEmpty()) {
                result.add(map);
            }
        }
        return result;
    }

    /**
     * 对象转字符串。
     *
     * @param value 值
     * @return 字符串；null 返回 null
     */
    private String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 按调用方协议解析用量。
     *
     * @param body 响应载荷
     * @return 用量；缺失返回 null
     */
    private AiUsage usageOf(Map<String, Object> body) {
        Object usage = PROTOCOL_GEMINI.equals(inputType) ? body.get("usageMetadata") : body.get("usage");
        if (!(usage instanceof Map<?, ?> map)) {
            return null;
        }
        String inKey;
        String outKey;
        String totalKey = "total_tokens";
        if (PROTOCOL_GEMINI.equals(inputType)) {
            inKey = "promptTokenCount";
            outKey = "candidatesTokenCount";
            totalKey = "totalTokenCount";
        } else if (PROTOCOL_CHAT.equals(inputType)) {
            inKey = "prompt_tokens";
            outKey = "completion_tokens";
        } else {
            inKey = "input_tokens";
            outKey = "output_tokens";
        }
        int input = (int) longValue(map.get(inKey));
        int output = (int) longValue(map.get(outKey));
        int total = (int) longValue(map.get(totalKey));
        if (input <= 0 && output <= 0 && total <= 0) {
            return null;
        }
        return AiUsage.builder()
                .model(getModel())
                .provider(delegate.getSetting() == null ? null : delegate.getSetting().getProvider())
                .inputTokens(input)
                .outputTokens(output)
                .totalTokens(total > 0 ? total : input + output)
                .finishReason("stop")
                .build();
    }

    /**
     * 从 Chat Completions 响应抽取文本。
     *
     * @param body 响应载荷
     * @return 文本
     */
    private String chatText(Map<String, Object> body) {
        List<Map<String, Object>> choices = mapList(body.get("choices"));
        if (choices.isEmpty()) {
            return "";
        }
        Map<String, Object> first = choices.get(0);
        Object message = first.get("message");
        if (message instanceof Map<?, ?> map) {
            String content = text(map.get("content"));
            if (!content.isEmpty()) {
                return content;
            }
        }
        return text(first.get("text"));
    }

    /**
     * 从 OpenAI Responses 响应抽取文本。
     *
     * @param body 响应载荷
     * @return 文本
     */
    private String responsesText(Map<String, Object> body) {
        String top = text(body.get("output_text"));
        if (!top.isEmpty()) {
            return top;
        }
        StringBuilder builder = new StringBuilder();
        for (Map<String, Object> item : mapList(body.get("output"))) {
            if (!item.containsKey("content")) {
                continue;
            }
            for (Map<String, Object> block : mapList(item.get("content"))) {
                String type = block.get("type") == null ? null : String.valueOf(block.get("type"));
                if (type == null || "output_text".equals(type) || "text".equals(type)) {
                    builder.append(text(block.get("text")));
                }
            }
        }
        return builder.toString();
    }

    /**
     * 从 Claude Messages 响应抽取文本。
     *
     * @param body 响应载荷
     * @return 文本
     */
    private String claudeText(Map<String, Object> body) {
        Object content = body.get("content");
        if (content instanceof CharSequence chars) {
            return chars.toString();
        }
        StringBuilder builder = new StringBuilder();
        for (Map<String, Object> block : mapList(content)) {
            String type = block.get("type") == null ? null : String.valueOf(block.get("type"));
            if (type == null || "text".equals(type)) {
                builder.append(text(block.get("text")));
            }
        }
        return builder.toString();
    }

    /**
     * 从 Gemini 响应抽取文本。
     *
     * @param body 响应载荷
     * @return 文本
     */
    private String geminiText(Map<String, Object> body) {
        StringBuilder builder = new StringBuilder();
        for (Map<String, Object> candidate : mapList(body.get("candidates"))) {
            Object content = candidate.get("content");
            if (!(content instanceof Map<?, ?> contentMap)) {
                continue;
            }
            for (Map<String, Object> part : mapList(contentMap.get("parts"))) {
                builder.append(text(part.get("text")));
            }
        }
        return builder.toString();
    }

    /**
     * 抽取内容文本。
     *
     * @param content 内容
     * @return 文本
     */
    private String text(Object content) {
        if (content == null) {
            return "";
        }
        if (content instanceof CharSequence chars) {
            return chars.toString();
        }
        if (content instanceof Map<?, ?> map) {
            return text(map.get("text"));
        }
        if (content instanceof List<?> list) {
            StringBuilder builder = new StringBuilder();
            for (Object item : list) {
                builder.append(text(item));
            }
            return builder.toString();
        }
        return String.valueOf(content);
    }

    /**
     * 把值规范化为映射列表。
     *
     * @param value 值
     * @return 映射列表
     */
    private List<Map<String, Object>> mapList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                Map<String, Object> copy = new LinkedHashMap<>();
                map.forEach((key, itemValue) -> copy.put(String.valueOf(key), itemValue));
                result.add(copy);
            }
        }
        return result;
    }

    /**
     * 构造 Chat Completions 消息。
     *
     * @param role    角色
     * @param content 内容
     * @return 消息
     */
    private Map<String, Object> message(String role, String content) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", role);
        message.put("content", content == null ? "" : content);
        return message;
    }

    /**
     * 构造 OpenAI Responses 输入项。
     *
     * @param role    角色
     * @param content 内容
     * @return 输入项
     */
    private Map<String, Object> item(String role, String content) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", "message");
        item.put("role", role);
        item.put("content", content == null ? "" : content);
        return item;
    }

    /**
     * 对象转长整数。
     *
     * @param value 值
     * @return 长整数值
     */
    private long longValue(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        return 0L;
    }

    /**
     * 请求超时。
     *
     * @return 超时
     */
    private Duration timeout() {
        ChatClientSetting setting = delegate.getSetting();
        Long configured = setting == null ? null : setting.getTimeoutMillis();
        long millis = configured == null || configured <= 0L ? DEFAULT_TIMEOUT_MILLIS : configured;
        return Duration.ofMillis(millis);
    }
}
