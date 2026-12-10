package com.chua.common.support.ai.chat.transfer;

import com.chua.common.support.ai.AiUsage;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import com.chua.common.support.ai.chat.ChatClientType;
import com.chua.common.support.ai.chat.ChatMessage;
import com.chua.common.support.ai.chat.ChatResponse;
import com.chua.common.support.ai.chat.ChatSyncResponse;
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
        String input = connector.capability().inputType();
        String output = connector.capability().outputType();
        if (!SUPPORTED_PROTOCOLS.contains(input) || !SUPPORTED_PROTOCOLS.contains(output)) {
            log.warn("[TransferChatClient] 连接器 {} 的协议方向不受支持（{} → {}），跳过协议桥接",
                    connectorName, input, output);
            return delegate;
        }
        String baseUrl = delegate.getBaseUrl();
        if (StringUtils.isBlank(baseUrl)) {
            ChatClientSetting setting = delegate.getSetting();
            baseUrl = setting == null ? null : setting.getBaseUrl();
        }
        if (StringUtils.isBlank(baseUrl)) {
            log.warn("[TransferChatClient] 连接器 {} 需要上游地址，但客户端未配置 baseUrl，跳过协议桥接", connectorName);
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
        TransferFrame response = connector
                .transferOnce(context(), request(prompt))
                .block(timeout());
        return toSyncResponse(response);
    }

    @Override
    public void chat(String prompt, Consumer<ChatResponse> consumer, Runnable onComplete, Consumer<Throwable> onError) {
        try {
            ChatSyncResponse response = chatSyncWithResponse(prompt);
            String text = response == null ? null : response.getText();
            if (text != null) {
                consumer.accept(ChatResponse.builder()
                        .state(ChatResponse.State.STREAMING)
                        .content(text)
                        .build());
            }
            consumer.accept(ChatResponse.builder()
                    .state(ChatResponse.State.STOP)
                    .usage(response == null ? null : response.getUsage())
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
        delegate.addUserHistory(content);
        return this;
    }

    @Override
    public ChatClient addAssistantHistory(String content) {
        delegate.addAssistantHistory(content);
        return this;
    }

    @Override
    public ChatClient history(List<ChatMessage> messages) {
        delegate.history(messages);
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
                body.put("input", List.of(item("user", prompt)));
                if (maxTokens != null) {
                    body.put("max_output_tokens", maxTokens);
                }
            }
            case PROTOCOL_CHAT -> {
                List<Map<String, Object>> messages = new ArrayList<>();
                if (StringUtils.isNotBlank(systemPrompt)) {
                    messages.add(message("system", systemPrompt));
                }
                messages.add(message("user", prompt));
                body.put("messages", messages);
                if (maxTokens != null) {
                    body.put("max_tokens", maxTokens);
                }
            }
            case PROTOCOL_CLAUDE_CODE -> {
                if (StringUtils.isNotBlank(systemPrompt)) {
                    body.put("system", systemPrompt);
                }
                body.put("messages", List.of(message("user", prompt)));
                body.put("max_tokens", maxTokens != null ? maxTokens : DEFAULT_CLAUDE_MAX_TOKENS);
            }
            case PROTOCOL_GEMINI -> {
                body.put("model", getModel());
                if (StringUtils.isNotBlank(systemPrompt)) {
                    Map<String, Object> instruction = new LinkedHashMap<>();
                    instruction.put("parts", List.of(Map.of("text", systemPrompt)));
                    body.put("systemInstruction", instruction);
                }
                Map<String, Object> content = new LinkedHashMap<>();
                content.put("role", "user");
                content.put("parts", List.of(Map.of("text", prompt == null ? "" : prompt)));
                body.put("contents", List.of(content));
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

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("uri", endpoint());
        metadata.put("method", "POST");
        metadata.put("contentType", "application/json");
        return new TransferFrame(TransferFrame.Type.REQUEST,
                Json.toJsonByte(body), metadata);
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
     * 解析响应帧为同步结果。
     *
     * @param frame 响应帧
     * @return 同步结果
     */
    private ChatSyncResponse toSyncResponse(TransferFrame frame) {
        if (frame == null) {
            throw new IllegalStateException("协议转换连接器未返回响应帧: " + connector.capability().name());
        }
        Map<String, Object> body = parsePayload(frame.payload());
        String text = extractText(body);
        int status = frame.metadata().get("status") instanceof Number number ? number.intValue() : 200;
        if (status >= 400) {
            throw new IllegalStateException("协议转换请求失败: HTTP " + status
                    + (text.isEmpty() ? "" : " " + text));
        }
        return new ChatSyncResponse(text, usageOf(body));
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
