package com.chua.openai.support;

import com.chua.common.support.ai.AiUsage;
import com.chua.common.support.ai.chat.AuthHeaders;
import com.chua.common.support.ai.chat.ChatCall;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import com.chua.common.support.ai.chat.ChatClientType;
import com.chua.common.support.ai.chat.ChatMessage;
import com.chua.common.support.ai.chat.ChatResponse;
import com.chua.common.support.ai.chat.ChatSyncResponse;
import com.chua.common.support.ai.chat.ChatTool;
import com.chua.common.support.ai.chat.ChatToolCallData;
import com.chua.common.support.ai.chat.ModelDefinition;
import com.chua.common.support.ai.chat.ToolOutputContent;
import com.chua.common.support.ai.chat.ToolOutputImageHandler;
import com.chua.common.support.ai.skill.SkillManager;
import com.chua.common.support.ai.skill.SkillPrompt;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonNode;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.network.ip.pool.IpEntry;
import com.chua.common.support.network.ip.pool.IpPool;
import com.chua.common.support.utils.CollectionUtils;
import com.chua.common.support.utils.StringUtils;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * OpenAI Responses 协议客户端（{@code POST /v1/responses}）。
 *
 * <p>与 {@link OpenAiChatClient} 的 Chat Completions 协议并列：请求使用
 * {@code input} / {@code instructions} / {@code max_output_tokens}，响应与 SSE 事件使用
 * {@code response.output_text.delta}、{@code response.reasoning_*_delta}、
 * {@code response.function_call_arguments.delta} 与 {@code response.completed}。</p>
 *
 * <p>只负责协议适配与流式/非流式解析；认证、代理、额外头、超时沿用
 * {@link ChatClientSetting}，并发准入由账号模块的客户端装饰器统一负责。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Slf4j
@Spi({"openai-response", "openai-responses"})
public class OpenAiResponsesChatClient implements ChatClient {

    /**
     * 未配置地址时的 OpenAI 官方基础地址。
     */
    private static final String DEFAULT_URL = "https://api.openai.com/v1";

    /**
     * 单次请求缺省超时。
     */
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(120);

    /**
     * 客户端配置。
     */
    private final ChatClientSetting setting;

    /**
     * 当前模型。
     */
    private String model;

    /**
     * 系统提示词。
     */
    private String system;

    /**
     * 思考开关。
     */
    private boolean thinking;

    /**
     * 思考强度。
     */
    private String thinkingEffort;

    /**
     * 温度。
     */
    private Double temperature;

    /**
     * 最大输出 token。
     */
    private Integer maxTokens;

    /**
     * Top-P。
     */
    private Double topP;

    /**
     * 是否流式。
     */
    private boolean stream;

    /**
     * 历史消息。
     */
    private List<ChatMessage> history = new ArrayList<>();

    /**
     * 工具定义。
     */
    private List<ChatTool> tools = new ArrayList<>();

    /**
     * 工具选择策略。
     */
    private String toolChoice;

    /**
     * 额外请求体。
     */
    private final Map<String, Object> extraBody = new LinkedHashMap<>();

    /**
     * 额外请求头。
     */
    private final Map<String, String> extraHeaders = new LinkedHashMap<>();

    /**
     * 当前请求图片。
     */
    private final List<String> imageUrls = new ArrayList<>();

    /**
     * 技能管理器。
     */
    private SkillManager skillManager;

    /**
     * 已解析的技能提示块。
     */
    private String skillPrompt;

    /**
     * 停止序列。
     */
    private List<String> stop;

    /**
     * 随机种子。
     */
    private Long seed;

    /**
     * 响应格式。
     */
    private String responseFormat;

    /**
     * 是否启用联网搜索。
     */
    private boolean smartSearch;

    /**
     * 正在执行请求的线程，用于客户端级取消。
     */
    private final Set<Thread> actives = ConcurrentHashMap.newKeySet();

    /**
     * 复用的 HTTP 客户端。
     *
     * <p>{@link HttpClient} 线程安全且自管连接池，每次请求新建会丢掉连接复用
     * （每个流式请求都要重新 TCP/TLS 握手）。配置在构造期固定，惰性创建一次即可。</p>
     */
    private volatile HttpClient sharedHttpClient;

    /**
     * 构造客户端。
     *
     * @param setting 客户端配置
     */
    public OpenAiResponsesChatClient(ChatClientSetting setting) {
        this.setting = setting;
        this.model = setting == null ? null : setting.getModel();
        this.system = setting == null ? null : setting.getSystem();
        this.temperature = setting == null ? null : setting.getTemperature();
        this.maxTokens = setting == null ? null : setting.getMaxTokens();
        this.topP = setting == null ? null : setting.getTopP();
        this.toolChoice = setting == null ? null : setting.getToolChoice();
        this.stop = setting == null ? null : setting.getStop();
        this.seed = setting == null ? null : setting.getSeed();
        this.responseFormat = setting == null ? null : setting.getResponseFormat();
        if (setting != null && setting.getTools() != null) {
            this.tools = new ArrayList<>(setting.getTools());
        }
        if (setting != null && setting.getExtraHeaders() != null) {
            this.extraHeaders.putAll(setting.getExtraHeaders());
        }
    }

    @Override
    public ChatClient model(String model) {
        this.model = model;
        return this;
    }

    @Override
    public ChatClient system(String system) {
        this.system = system;
        return this;
    }

    @Override
    public ChatClient temperature(double temperature) {
        this.temperature = temperature;
        return this;
    }

    @Override
    public ChatClient maxTokens(int maxTokens) {
        this.maxTokens = maxTokens;
        return this;
    }

    @Override
    public ChatClient topP(Double topP) {
        this.topP = topP;
        return this;
    }

    @Override
    public ChatClient stream(boolean stream) {
        this.stream = stream;
        return this;
    }

    @Override
    public ChatClient thinking(boolean thinking) {
        this.thinking = thinking;
        return this;
    }

    @Override
    public ChatClient thinkingEffort(String effort) {
        this.thinkingEffort = effort;
        return this;
    }

    @Override
    public ChatClient smartSearch(boolean smartSearch) {
        this.smartSearch = smartSearch;
        return this;
    }

    @Override
    public ChatClient history(List<ChatMessage> messages) {
        this.history = messages == null ? new ArrayList<>() : new ArrayList<>(messages);
        return this;
    }

    @Override
    public ChatClient addUserHistory(String content) {
        if (content != null) {
            history.add(ChatMessage.builder().role("user").content(content).build());
        }
        return this;
    }

    @Override
    public ChatClient addAssistantHistory(String content) {
        if (content != null) {
            history.add(ChatMessage.builder().role("assistant").content(content).build());
        }
        return this;
    }

    @Override
    public ChatClient addImage(String imageUrl) {
        if (StringUtils.isNotBlank(imageUrl)) {
            imageUrls.add(imageUrl);
        }
        return this;
    }

    @Override
    public ChatClient tools(List<ChatTool> tools) {
        this.tools = tools == null ? new ArrayList<>() : new ArrayList<>(tools);
        return this;
    }

    @Override
    public ChatClient tool(ChatTool tool) {
        if (tool != null) {
            tools.add(tool);
        }
        return this;
    }

    @Override
    public ChatClient toolChoice(String toolChoice) {
        this.toolChoice = toolChoice;
        return this;
    }

    @Override
    public ChatClient skill(SkillManager skillManager) {
        this.skillManager = skillManager;
        return this;
    }

    @Override
    public ChatClient skillPrompt(String block) {
        this.skillPrompt = block;
        return this;
    }

    @Override
    public ChatClient extraBody(Map<String, Object> extraBody) {
        if (extraBody != null) {
            this.extraBody.putAll(extraBody);
        }
        return this;
    }

    @Override
    public ChatClient extraHeaders(Map<String, String> headers) {
        if (headers != null) {
            this.extraHeaders.putAll(headers);
        }
        return this;
    }

    @Override
    public ChatClient authScheme(String authScheme) {
        if (setting != null) {
            setting.setAuthScheme(authScheme);
        }
        return this;
    }

    @Override
    public ChatClient stop(List<String> stop) {
        this.stop = stop == null ? null : new ArrayList<>(stop);
        return this;
    }

    @Override
    public ChatClient seed(Long seed) {
        this.seed = seed;
        return this;
    }

    @Override
    public ChatClient responseFormat(String responseFormat) {
        this.responseFormat = responseFormat;
        return this;
    }

    @Override
    public String chatSync(String prompt) {
        return chatSyncWithResponse(prompt).getText();
    }

    @Override
    public ChatSyncResponse chatSyncWithResponse(String prompt) {
        try {
            Result result = call(prompt, false);
            return ChatSyncResponse.builder().text(result.text()).usage(result.usage()).build();
        } catch (RuntimeException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalStateException("OpenAI Responses 调用失败", failure);
        }
    }

    @Override
    public void chat(String prompt, Consumer<ChatResponse> consumer, Runnable onComplete, Consumer<Throwable> onError) {
        chat(prompt, consumer, onComplete, onError, null);
    }

    @Override
    public void chat(String prompt, Consumer<ChatResponse> consumer, Runnable onComplete,
                     Consumer<Throwable> onError, ChatCall call) {
        if (call != null && call.isFinished()) {
            return;
        }
        Thread worker = Thread.currentThread();
        actives.add(worker);
        AtomicBoolean running = new AtomicBoolean(true);
        if (call != null) {
            call.onCancel(() -> {
                if (running.get()) {
                    worker.interrupt();
                }
            });
        }
        try {
            consumer.accept(ChatResponse.builder().state(ChatResponse.State.START).build());
            Result result;
            if (stream) {
                result = call(prompt, true, consumer);
            } else {
                result = call(prompt, false);
                emit(consumer, result);
            }
            if (call != null && call.isFinished()) {
                return;
            }
            consumer.accept(ChatResponse.builder()
                    .state(ChatResponse.State.STOP)
                    .usage(result.usage())
                    .build());
            onComplete.run();
            if (call != null) {
                call.close();
            }
        } catch (Throwable failure) {
            if (call != null && call.isFinished()) {
                return;
            }
            if (call != null) {
                call.fail(failure);
            }
            consumer.accept(ChatResponse.builder()
                    .state(ChatResponse.State.ERROR)
                    .errorMessage(failure.getMessage())
                    .build());
            onError.accept(failure);
        } finally {
            running.set(false);
            actives.remove(worker);
        }
    }

    @Override
    public List<ModelDefinition> models() {
        try {
            return new OpenAiChatClient(setting).models();
        } catch (Exception failure) {
            log.debug("[OpenAiResponses] 读取模型清单失败: {}", failure.getMessage());
            return List.of();
        }
    }

    @Override
    public ChatClientSetting getSetting() {
        return setting;
    }

    @Override
    public String getModel() {
        return model;
    }

    @Override
    public ChatClientType type() {
        return ChatClientType.OPENAI_RESPONSES;
    }

    @Override
    public void cancel() {
        actives.forEach(Thread::interrupt);
    }

    /**
     * 关闭客户端：释放复用的 HTTP 连接池与内部线程。
     */
    @Override
    public void close() {
        HttpClient current = sharedHttpClient;
        sharedHttpClient = null;
        if (current != null) {
            current.shutdownNow();
        }
    }

    /**
     * 发送一次请求。
     *
     * @param prompt    用户输入
     * @param streaming 是否流式
     * @return 文本、工具调用与用量
     * @throws Exception 网络或协议错误
     */
    private Result call(String prompt, boolean streaming) throws Exception {
        return call(prompt, streaming, null);
    }

    /**
     * 发送一次请求，流式时把增量事件交给 consumer。
     *
     * @param prompt    用户输入
     * @param streaming 是否流式
     * @param consumer  流式回调，非流式可为 null
     * @return 文本、工具调用与用量
     * @throws Exception 网络或协议错误
     */
    private Result call(String prompt, boolean streaming, Consumer<ChatResponse> consumer) throws Exception {
        long start = System.currentTimeMillis();
        HttpRequest request = request(prompt, streaming);
        // IP 轮换：从池中借出出口条目时按该条目临时构建客户端（共享客户端代理固化，无法按调用轮换）
        IpPool ipPool = setting == null ? null : setting.getIpPool();
        IpEntry ipEntry = ipPool == null ? null : ipPool.borrow();
        boolean healthy = false;
        try {
            HttpClient client = ipEntry != null ? buildHttpClient(ipEntry.proxyString()) : httpClient();
            if (streaming) {
                HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    throw new IllegalStateException("OpenAI Responses 流式请求失败: HTTP " + response.statusCode()
                            + " " + readBody(response.body()));
                }
                healthy = true;
                return readStream(response.body(), start, consumer);
            }
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("OpenAI Responses 请求失败: HTTP " + response.statusCode()
                        + " " + response.body());
            }
            healthy = true;
            return readResponse(Json.parse(response.body()), start);
        } finally {
            // 归还轮换 IP（失败累计达阈值时由池剔除）
            if (ipEntry != null && ipPool != null) {
                ipPool.release(ipEntry, healthy);
            }
        }
    }

    /**
     * 构造 Responses 请求。
     *
     * @param prompt    用户输入
     * @param streaming 是否流式
     * @return HTTP 请求
     */
    protected HttpRequest request(String prompt, boolean streaming) {
        // 认证方案显式要求凭据（bearer / api_key / oauth）却没给 Key 时快速失败，
        // 避免发出无认证头的请求只拿到上游 401；空方案或 none 视为免鉴权。
        if (setting != null
                && StringUtils.isBlank(setting.getAppKey())
                && StringUtils.isNotBlank(setting.getAuthScheme())
                && !AuthHeaders.isNone(setting.getAuthScheme())) {
            throw new IllegalStateException("未配置 API Key：authScheme=" + setting.getAuthScheme()
                    + " 需要凭据，请在渠道配置中绑定 appKey");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", StringUtils.isBlank(model) ? defaultModel() : model);
        String instructions = instructions();
        if (StringUtils.isNotBlank(instructions)) {
            body.put("instructions", instructions);
        }
        List<Object> input = input(prompt);
        if (!input.isEmpty()) {
            body.put("input", input);
        }
        body.put("stream", streaming);
        if (temperature != null) {
            body.put("temperature", temperature);
        }
        if (maxTokens != null && maxTokens > 0) {
            body.put("max_output_tokens", maxTokens);
        }
        if (topP != null) {
            body.put("top_p", topP);
        }
        if (thinking) {
            Map<String, Object> reasoning = new LinkedHashMap<>();
            reasoning.put("effort", StringUtils.isBlank(thinkingEffort) ? "medium" : thinkingEffort);
            body.put("reasoning", reasoning);
        }
        List<Object> toolDefs = toolDefs();
        if (!toolDefs.isEmpty()) {
            body.put("tools", toolDefs);
        }
        Object choice = toolChoice();
        if (choice != null) {
            body.put("tool_choice", choice);
        }
        if (CollectionUtils.isNotEmpty(stop)) {
            body.put("stop", stop);
        }
        if (seed != null) {
            body.put("seed", seed);
        }
        if (StringUtils.isNotBlank(responseFormat)) {
            body.put("text", Map.of("format", Map.of("type", responseFormat)));
        }
        body.putAll(extraBody);
        decorateBody(body);
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(endpoint()))
                .timeout(timeout())
                .header("Content-Type", "application/json")
                .header("Accept", streaming ? "text/event-stream" : "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.toJson(body), StandardCharsets.UTF_8));
        Map.Entry<String, String> auth = resolveAuthHeader();
        if (auth != null) {
            builder.header(auth.getKey(), auth.getValue());
        }
        extraHeaders.forEach(builder::header);
        decorate(builder);
        return builder.build();
    }

    /**
     * 默认模型。
     *
     * <p>未显式配置模型时使用；子类可覆盖为自身协议或账号体系的默认模型。</p>
     *
     * @return 默认模型名
     */
    protected String defaultModel() {
        return "gpt-4o";
    }

    /**
     * 请求体装饰钩子。
     *
     * <p>在请求体序列化前调用，子类可追加或覆盖协议字段（如强制
     * {@code store=false}）。默认不做任何处理。</p>
     *
     * @param body 待序列化的请求体
     */
    protected void decorateBody(Map<String, Object> body) {
    }

    /**
     * 请求装饰钩子。
     *
     * <p>在认证头与自定义头写入后调用，子类可追加传输层要求的头
     * （如账号标识、协议 Beta 头）。默认不做任何处理。</p>
     *
     * @param builder 请求构建器
     */
    protected void decorate(HttpRequest.Builder builder) {
    }

    /**
     * 组装 instructions：system + 技能正文。
     *
     * @return 指令文本
     */
    private String instructions() {
        StringBuilder value = new StringBuilder();
        List<ChatMessage> messages = history == null ? List.of() : history;
        for (ChatMessage message : messages) {
            if (message != null && "system".equalsIgnoreCase(message.getRole())
                    && StringUtils.isNotBlank(message.getContent())) {
                if (value.length() > 0) {
                    value.append('\n');
                }
                value.append(message.getContent());
            }
        }
        if (StringUtils.isNotBlank(system)) {
            if (value.length() > 0) {
                value.append('\n');
            }
            value.append(system);
        }
        if (skillManager != null) {
            String injected = SkillPrompt.inject(value.toString(), skillManager);
            value.setLength(0);
            value.append(injected == null ? "" : injected);
        }
        if (StringUtils.isNotBlank(skillPrompt)) {
            if (value.length() > 0) {
                value.append("\n\n");
            }
            value.append(skillPrompt);
        }
        return value.toString();
    }

    /**
     * 组装 Responses input item 数组。
     *
     * @param prompt 当前用户输入
     * @return input 数组
     */
    private List<Object> input(String prompt) {
        List<Object> items = new ArrayList<>();
        List<ToolOutputImageHandler.Image> followUpImages = new ArrayList<>();
        List<ChatMessage> messages = history == null ? List.of() : history;
        for (ChatMessage message : messages) {
            if (message == null) {
                continue;
            }
            String role = message.getRole() == null ? "user" : message.getRole();
            if ("system".equalsIgnoreCase(role)) {
                continue;
            }
            if ("tool".equalsIgnoreCase(role)) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("type", "function_call_output");
                String callId = message.getToolCallId() == null ? "" : message.getToolCallId();
                item.put("call_id", callId);
                item.put("output", toolOutput(callId, message.getContent(), followUpImages));
                items.add(item);
                continue;
            }
            if (message.getToolCalls() != null && !message.getToolCalls().isEmpty()) {
                if (StringUtils.isNotBlank(message.getContent())) {
                    items.add(message(role, message.getContent(), List.of()));
                }
                for (ChatToolCallData toolCall : message.getToolCalls()) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("type", "function_call");
                    item.put("call_id", toolCall.getId() == null ? "" : toolCall.getId());
                    item.put("name", toolCall.getName() == null ? "" : toolCall.getName());
                    item.put("arguments", toolCall.getArguments() == null ? "{}" : toolCall.getArguments());
                    items.add(item);
                }
                continue;
            }
            if (StringUtils.isNotBlank(message.getContent())) {
                items.add(message(role, message.getContent(), List.of()));
            }
        }
        if (!followUpImages.isEmpty()) {
            items.add(message("user", "", ToolOutputContent.imageParts(followUpImages)));
        }
        List<Map<String, Object>> images = new ArrayList<>();
        for (String imageUrl : imageUrls) {
            Map<String, Object> image = new LinkedHashMap<>();
            image.put("type", "input_image");
            image.put("image_url", imageUrl);
            images.add(image);
        }
        if (StringUtils.isNotBlank(prompt) || !images.isEmpty()) {
            items.add(message("user", prompt == null ? "" : prompt, images));
        }
        return items;
    }

    /**
     * 归一化工具结果：模型不支持内联图片时按门户改写，图片不丢也不触发上游校验。
     *
     * <p>默认实现把图片改写成文字占位（部分网关只接受文本 {@code function_call_output}）；
     * 配置 {@code -Dplugin.ai.tool-output-image.handler=follow-up-user} 时图片改由紧随的
     * user 消息携带；{@code inline} 则保留结构化 content parts。</p>
     *
     * @param callId         工具调用标识
     * @param content        工具结果原文
     * @param followUpImages 收集需要另行附加的图片
     * @return 写入 {@code function_call_output.output} 的值
     */
    private Object toolOutput(String callId, String content, List<ToolOutputImageHandler.Image> followUpImages) {
        ToolOutputContent.Parsed parsed = ToolOutputContent.parse(content);
        if (!parsed.hasImages()) {
            return content == null ? "" : content;
        }
        ToolOutputImageHandler handler = ToolOutputImageHandler.create();
        if (handler.supportsInlineImage()) {
            return ToolOutputContent.parts(parsed);
        }
        ToolOutputImageHandler.Result result = handler.adapt(new ToolOutputImageHandler.Context(
                null, callId, parsed.text(), parsed.images(), null));
        followUpImages.addAll(result.followUpImages());
        return result.text();
    }

    /**
     * 构造一条 Responses message。
     *
     * @param role   角色
     * @param text   文本
     * @param images 图片内容块
     * @return message item
     */
    private Map<String, Object> message(String role, String text, List<Map<String, Object>> images) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("role", role == null ? "user" : role);
        List<Object> content = new ArrayList<>();
        if (StringUtils.isNotBlank(text)) {
            Map<String, Object> block = new LinkedHashMap<>();
            block.put("type", "assistant".equalsIgnoreCase(role) ? "output_text" : "input_text");
            block.put("text", text);
            content.add(block);
        }
        content.addAll(images);
        item.put("content", content);
        return item;
    }

    /**
     * 构造工具定义。
     *
     * @return Responses tools 数组
     */
    private List<Object> toolDefs() {
        List<Object> result = new ArrayList<>();
        for (ChatTool tool : tools) {
            if (tool == null || StringUtils.isBlank(tool.getName())) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", "function");
            item.put("name", tool.getName());
            if (StringUtils.isNotBlank(tool.getDescription())) {
                item.put("description", tool.getDescription());
            }
            item.put("parameters", tool.getParameters() == null ? Map.of("type", "object") : tool.getParameters());
            result.add(item);
        }
        if (smartSearch) {
            result.add(Map.of("type", "web_search_preview"));
        }
        return result;
    }

    /**
     * 构造 tool_choice。
     *
     * @return 字符串或 function 对象；未配置返回 null
     */
    private Object toolChoice() {
        if (StringUtils.isBlank(toolChoice)) {
            return null;
        }
        String value = toolChoice.trim();
        if ("auto".equalsIgnoreCase(value) || "none".equalsIgnoreCase(value) || "required".equalsIgnoreCase(value)) {
            return value.toLowerCase();
        }
        return Map.of("type", "function", "name", value);
    }

    /**
     * 解析非流式响应。
     *
     * @param root  响应 JSON
     * @param start 请求开始时间
     * @return 结果
     */
    private Result readResponse(JsonNode root, long start) {
        JsonNode error = root.get("error");
        if (!error.isMissingValue() && !error.isNull()) {
            throw new IllegalStateException("OpenAI Responses 返回错误: " + textOf(error));
        }
        Output output = output(root);
        AiUsage usage = usage(root.get("usage"), start);
        return new Result(output.text, output.reasoning, output.tools, usage);
    }

    /**
     * 读取 SSE 流。
     *
     * @param stream   响应体
     * @param start    请求开始时间
     * @param consumer 增量回调
     * @return 结果
     * @throws Exception 读取失败
     */
    private Result readStream(InputStream stream, long start, Consumer<ChatResponse> consumer) throws Exception {
        StringBuilder text = new StringBuilder();
        StringBuilder reasoning = new StringBuilder();
        List<ChatToolCallData> toolCalls = new ArrayList<>();
        Map<String, ToolAcc> accumulators = new LinkedHashMap<>();
        AiUsage[] usage = {null};
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            StringBuilder data = new StringBuilder();
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("data:")) {
                    data.append(line.substring(5).trim());
                    continue;
                }
                if (line.isBlank()) {
                    if (data.length() > 0) {
                        handleEvent(data.toString(), text, reasoning, toolCalls, accumulators, usage, start, consumer);
                        data.setLength(0);
                    }
                }
            }
            if (data.length() > 0) {
                handleEvent(data.toString(), text, reasoning, toolCalls, accumulators, usage, start, consumer);
            }
        }
        return new Result(text.toString(), reasoning.toString(), toolCalls, usage[0]);
    }

    /**
     * 处理一条 SSE 事件。
     *
     * @param json         事件 JSON
     * @param text         正文累积
     * @param reasoning    思考累积
     * @param toolCalls    工具调用累积
     * @param accumulators 工具参数累积
     * @param usage        用量容器
     * @param start        请求开始时间
     * @param consumer     增量回调
     */
    private void handleEvent(String json, StringBuilder text, StringBuilder reasoning,
                             List<ChatToolCallData> toolCalls, Map<String, ToolAcc> accumulators,
                             AiUsage[] usage, long start, Consumer<ChatResponse> consumer) {
        JsonNode event = Json.parse(json);
        String type = event.get("type").toStringValue();
        if (StringUtils.isBlank(type)) {
            return;
        }
        switch (type) {
            case "response.output_text.delta" -> {
                String delta = event.get("delta").toStringValue();
                if (StringUtils.isNotEmpty(delta)) {
                    text.append(delta);
                    emit(consumer, ChatResponse.builder().state(ChatResponse.State.STREAMING).content(delta).build());
                }
            }
            case "response.reasoning_summary_text.delta", "response.reasoning_text.delta" -> {
                String delta = event.get("delta").toStringValue();
                if (StringUtils.isNotEmpty(delta)) {
                    reasoning.append(delta);
                    emit(consumer, ChatResponse.builder().state(ChatResponse.State.STREAMING)
                            .reasoningContent(delta).build());
                }
            }
            case "response.output_item.added" -> {
                JsonNode item = event.get("item");
                if ("function_call".equals(item.get("type").toStringValue())) {
                    String itemId = first(item, "id", "item_id");
                    ToolAcc acc = accumulators.computeIfAbsent(itemId, key -> new ToolAcc());
                    acc.id = first(item, "call_id", "id");
                    acc.name = item.get("name").toStringValue();
                    acc.index = accumulators.size() - 1;
                }
            }
            case "response.function_call_arguments.delta" -> {
                String itemId = first(event, "item_id", "id");
                ToolAcc acc = accumulators.get(itemId);
                if (acc == null) {
                    acc = new ToolAcc();
                    acc.index = accumulators.size();
                    accumulators.put(itemId, acc);
                }
                if (StringUtils.isBlank(acc.name)) {
                    String name = event.get("name").toStringValue();
                    if (StringUtils.isNotBlank(name)) {
                        acc.name = name;
                    }
                }
                String delta = event.get("delta").toStringValue();
                if (StringUtils.isNotEmpty(delta)) {
                    acc.arguments.append(delta);
                    ChatToolCallData data = ChatToolCallData.builder()
                            .index(acc.index)
                            .id(acc.id)
                            .name(acc.name)
                            .arguments(delta)
                            .build();
                    toolCalls.add(data);
                    emit(consumer, ChatResponse.builder().state(ChatResponse.State.STREAMING)
                            .toolCalls(List.of(data)).build());
                }
            }
            case "response.completed" -> {
                JsonNode response = event.get("response");
                if (response != null) {
                    usage[0] = usage(response.get("usage"), start);
                    Output output = output(response);
                    if (text.length() == 0 && StringUtils.isNotEmpty(output.text)) {
                        text.append(output.text);
                        emit(consumer, ChatResponse.builder().state(ChatResponse.State.STREAMING)
                                .content(output.text).build());
                    }
                    if (reasoning.length() == 0 && StringUtils.isNotEmpty(output.reasoning)) {
                        reasoning.append(output.reasoning);
                        emit(consumer, ChatResponse.builder().state(ChatResponse.State.STREAMING)
                                .reasoningContent(output.reasoning).build());
                    }
                    for (ChatToolCallData data : output.tools) {
                        if (toolCalls.stream().noneMatch(existing -> existing.getId() != null
                                && existing.getId().equals(data.getId()))) {
                            toolCalls.add(data);
                            emit(consumer, ChatResponse.builder().state(ChatResponse.State.STREAMING)
                                    .toolCalls(List.of(data)).build());
                        }
                    }
                }
            }
            case "response.failed" -> {
                JsonNode response = event.get("response");
                JsonNode error = response == null ? event.get("error") : response.get("error");
                throw new IllegalStateException("OpenAI Responses 流式失败: " + textOf(error));
            }
            case "error" -> throw new IllegalStateException("OpenAI Responses 流错误: " + textOf(event.get("error")));
            default -> {
                // 忽略 response.created / in_progress 等状态事件
            }
        }
    }

    /**
     * 把非流式结果一次性转为流式帧。
     *
     * @param consumer 回调
     * @param result   结果
     */
    private void emit(Consumer<ChatResponse> consumer, Result result) {
        if (StringUtils.isNotEmpty(result.text)) {
            consumer.accept(ChatResponse.builder().state(ChatResponse.State.STREAMING)
                    .content(result.text).build());
        }
        if (StringUtils.isNotEmpty(result.reasoning)) {
            consumer.accept(ChatResponse.builder().state(ChatResponse.State.STREAMING)
                    .reasoningContent(result.reasoning).build());
        }
        if (result.tools != null && !result.tools.isEmpty()) {
            consumer.accept(ChatResponse.builder().state(ChatResponse.State.STREAMING)
                    .toolCalls(result.tools).build());
        }
    }

    /**
     * 安全回调。
     *
     * @param consumer 回调
     * @param response 帧
     */
    private static void emit(Consumer<ChatResponse> consumer, ChatResponse response) {
        if (consumer != null) {
            consumer.accept(response);
        }
    }

    /**
     * 解析响应 output。
     *
     * @param root 响应 JSON
     * @return 文本、思考与工具调用
     */
    private Output output(JsonNode root) {
        StringBuilder text = new StringBuilder();
        StringBuilder reasoning = new StringBuilder();
        List<ChatToolCallData> tools = new ArrayList<>();
        String topText = root.get("output_text").toStringValue();
        if (StringUtils.isNotEmpty(topText)) {
            text.append(topText);
        }
        JsonNode output = root.get("output");
        for (int i = 0; i < output.size(); i++) {
            JsonNode item = output.get(i);
            String type = item.get("type").toStringValue();
            if ("message".equals(type)) {
                JsonNode content = item.get("content");
                for (int j = 0; j < content.size(); j++) {
                    JsonNode block = content.get(j);
                    if ("output_text".equals(block.get("type").toStringValue())
                            || "text".equals(block.get("type").toStringValue())) {
                        text.append(block.get("text").toStringValue());
                    }
                }
            } else if ("reasoning".equals(type)) {
                JsonNode summary = item.get("summary");
                for (int j = 0; j < summary.size(); j++) {
                    reasoning.append(summary.get(j).get("text").toStringValue());
                }
                JsonNode content = item.get("content");
                for (int j = 0; j < content.size(); j++) {
                    reasoning.append(content.get(j).get("text").toStringValue());
                }
            } else if ("function_call".equals(type)) {
                tools.add(ChatToolCallData.builder()
                        .index(i)
                        .id(first(item, "call_id", "id"))
                        .name(item.get("name").toStringValue())
                        .arguments(item.get("arguments").toStringValue())
                        .build());
            }
        }
        return new Output(text.toString(), reasoning.toString(), tools);
    }

    /**
     * 解析 usage。
     *
     * @param usage 用量节点
     * @param start 请求开始时间
     * @return 用量；缺失返回 null
     */
    private AiUsage usage(JsonNode usage, long start) {
        if (usage == null || usage.isMissingValue() || usage.isNull()) {
            return null;
        }
        AiUsage.AiUsageBuilder builder = AiUsage.builder()
                .model(model)
                .provider(setting == null ? "openai-response" : setting.getProvider())
                .startTime(start)
                .durationMillis(System.currentTimeMillis() - start)
                .finishReason("stop");
        int input = usage.get("input_tokens").toIntValue();
        int output = usage.get("output_tokens").toIntValue();
        int total = usage.get("total_tokens").toIntValue();
        if (input > 0) {
            builder.inputTokens(input);
        }
        if (output > 0) {
            builder.outputTokens(output);
        }
        if (total > 0) {
            builder.totalTokens(total);
        }
        int cached = usage.get("input_tokens_details").get("cached_tokens").toIntValue();
        if (cached > 0) {
            builder.cacheTokens(cached);
        }
        return builder.build();
    }

    /**
     * 返回复用的 HTTP 客户端。
     *
     * @return HTTP 客户端
     */
    private HttpClient httpClient() {
        HttpClient current = sharedHttpClient;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (sharedHttpClient == null) {
                sharedHttpClient = buildHttpClient();
            }
            return sharedHttpClient;
        }
    }

    /**
     * 按当前配置构造 HTTP 客户端（仅首次调用）。
     *
     * @return HTTP 客户端
     */
    /**
     * 按当前配置构造 HTTP 客户端（仅首次调用）。
     *
     * @return HTTP 客户端
     */
    private HttpClient buildHttpClient() {
        return buildHttpClient(null);
    }

    /**
     * 构造 HTTP 客户端；轮换条目非空时按该条目代理构建一次性客户端。
     *
     * @param proxyOverride 轮换借出的代理地址（http://host:port / socks5://host:port），
     *                      非空时优先于 {@code setting.getProxy()}；为 null 用静态配置
     * @return HTTP 客户端
     */
    private HttpClient buildHttpClient(String proxyOverride) {
        HttpClient.Builder builder = HttpClient.newBuilder().connectTimeout(timeout());
        String value = StringUtils.isNotBlank(proxyOverride) ? proxyOverride.trim()
                : (setting != null ? setting.getProxy() : null);
        if (StringUtils.isNotBlank(value)) {
            String hostPort = value.trim().replaceFirst("^[a-zA-Z0-9+.-]+://", "");
            int index = hostPort.lastIndexOf(':');
            if (index > 0) {
                try {
                    String scheme = value.trim().toLowerCase();
                    if (scheme.startsWith("socks")) {
                        final String socksHost = hostPort.substring(0, index);
                        final int socksPort = Integer.parseInt(hostPort.substring(index + 1));
                        builder.proxy(new ProxySelector() {
                            @Override
                            public List<java.net.Proxy> select(URI uri) {
                                return List.of(new java.net.Proxy(java.net.Proxy.Type.SOCKS,
                                        new InetSocketAddress(socksHost, socksPort)));
                            }

                            @Override
                            public void connectFailed(URI uri, java.net.SocketAddress sa, IOException e) {
                                // 连接失败由 send() 抛出，这里不处理
                            }
                        });
                    } else {
                        builder.proxy(ProxySelector.of(new InetSocketAddress(hostPort.substring(0, index),
                                Integer.parseInt(hostPort.substring(index + 1)))));
                    }
                } catch (RuntimeException failure) {
                    log.warn("[OpenAiResponses] 代理配置无效，按直连处理: {}", value);
                }
            }
        }
        return builder.build();
    }

    /**
     * 请求超时。
     *
     * @return 超时
     */
    private Duration timeout() {
        Long millis = setting == null ? null : setting.getTimeoutMillis();
        return millis != null && millis > 0 ? Duration.ofMillis(millis) : DEFAULT_TIMEOUT;
    }

    /**
     * 解析 Responses 端点。
     *
     * @return 完整 URL
     */
    protected String endpoint() {
        String base = setting == null ? null : setting.getBaseUrl();
        if (StringUtils.isBlank(base)) {
            base = DEFAULT_URL;
        }
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (base.endsWith("/responses")) {
            return base;
        }
        if (base.endsWith("/v1")) {
            return base + "/responses";
        }
        return base + "/v1/responses";
    }

    /**
     * 读取错误响应体。
     *
     * @param stream 响应体
     * @return 文本
     */
    private static String readBody(InputStream stream) {
        try (InputStream input = stream) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return "";
        }
    }

    /**
     * 提取节点的文本。
     *
     * @param node 节点
     * @return 文本
     */
    private static String textOf(JsonNode node) {
        if (node == null || node.isMissingValue() || node.isNull()) {
            return "unknown";
        }
        String message = node.get("message").toStringValue();
        return StringUtils.isNotBlank(message) ? message : node.toStringValue("unknown");
    }

    /**
     * 按顺序取第一个非空字符串字段。
     *
     * @param node 节点
     * @param keys 键
     * @return 值
     */
    private static String first(JsonNode node, String... keys) {
        for (String key : keys) {
            String value = node.get(key).toStringValue();
            if (StringUtils.isNotBlank(value)) {
                return value;
            }
        }
        return null;
    }

    /**
     * 一次调用结果。
     *
     * @param text      正文
     * @param reasoning 思考
     * @param tools     工具调用
     * @param usage     用量
     */
    private record Result(String text, String reasoning, List<ChatToolCallData> tools, AiUsage usage) {
    }

    /**
     * 输出解析结果。
     *
     * @param text      正文
     * @param reasoning 思考
     * @param tools     工具调用
     */
    private record Output(String text, String reasoning, List<ChatToolCallData> tools) {
    }

    /**
     * 流式工具参数累积。
     */
    private static final class ToolAcc {
        /**
         * 工具序号。
         */
        private int index;

        /**
         * 调用 ID。
         */
        private String id;

        /**
         * 工具名。
         */
        private String name;

        /**
         * 参数增量。
         */
        private final StringBuilder arguments = new StringBuilder();
    }
}
