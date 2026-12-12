package com.chua.openai.support;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.ai.AiUsage;
import com.chua.common.support.ai.chat.Attachment;
import com.chua.common.support.ai.chat.AuthHeaders;
import com.chua.common.support.ai.chat.ResponseHeaderCapture;
import com.chua.common.support.ai.skill.SkillManager;
import com.chua.common.support.ai.skill.SkillPrompt;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientIndicator;
import com.chua.common.support.ai.chat.ChatClientSetting;
import com.chua.common.support.ai.chat.ChatMessage;
import com.chua.common.support.ai.chat.ChatResponse;
import com.chua.common.support.ai.chat.ChatSyncResponse;
import com.chua.common.support.ai.chat.ChatTool;
import com.chua.common.support.ai.chat.ChatToolCallData;
import com.chua.common.support.ai.probe.ProbeReport;
import com.chua.common.support.network.ip.pool.IpEntry;
import com.chua.common.support.network.ip.pool.IpPool;
import com.chua.common.support.spi.annotations.Spi;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.JsonValue;
import com.openai.core.http.StreamResponse;
import com.openai.models.FunctionDefinition;
import com.openai.models.ReasoningEffort;
import com.openai.models.FunctionParameters;
import com.openai.models.ResponseFormatJsonObject;
import com.openai.models.ResponseFormatText;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionAssistantMessageParam;
import com.openai.models.chat.completions.ChatCompletionChunk;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionFunctionTool;
import com.openai.models.chat.completions.ChatCompletionMessage;
import com.openai.models.chat.completions.ChatCompletionMessageFunctionToolCall;
import com.openai.models.chat.completions.ChatCompletionMessageToolCall;
import com.openai.models.chat.completions.ChatCompletionNamedToolChoice;
import com.openai.models.chat.completions.ChatCompletionTool;
import com.openai.models.chat.completions.ChatCompletionToolChoiceOption;
import com.openai.models.chat.completions.ChatCompletionToolMessageParam;
import com.openai.models.chat.completions.ChatCompletionStreamOptions;
import com.openai.models.completions.CompletionUsage;
import com.openai.models.completions.CompletionUsage.PromptTokensDetails;
import lombok.extern.slf4j.Slf4j;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.time.Duration;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.CollectionUtils;

/**
 * 打开AI 大模型对话客户端
 *
 * <p>基于 OpenAI Java SDK 的 {@link ChatClient} 实现，支持 OpenAI 兼容接口的
 * 所有服务商（如 打开AI、silicon流、sense时间 等）。
 *
 * <p>通过 SPI 机制注册以下别名：
 * <ul>
 *   <li>openai — OpenAI 官方</li>
 *   <li>siliconflow — 硅基流动</li>
 *   <li>sensetime — 商汤科技</li>
 *   <li>github — GitHub Models</li>
 *   <li>gitee — Gitee AI</li>
 * </ul>
 *
 * <p>流式调用示例：
 * <pre>{@code
 *   ChatClient.create("openai", "sk-xxx")
 *       .model("gpt-4")
 *       .system("你是一名助手")
 *       .chat("你好", response -> {
 *           if (response.getState() == ChatResponse.State.STREAMING) {
 *               System.out.print(response.getContent());
 *           }
 *       });
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi({"openai", "siliconflow", "sensetime", "sensenova", "github", "gitee", "dots", "kilo", "opencode", "pollinations", "custom", "qianfan", "groq"})
public class OpenAiChatClient implements ChatClient {

    /**
     * 打开AI 默认 API 地址
     */
    private static final String DEFAULT_URL = "https://api.openai.com/v1";

    /**
     * Kilo 免费模型网关默认 API 地址（provider=kilo 且未配置 baseUrl 时使用）
     */
    private static final String KILO_DEFAULT_URL = "https://api.kilo.ai/api/gateway";

    /**
     * OpenCode Zen 推理网关默认 API 地址（provider=opencode 且未配置 baseUrl 时使用）。
     *
     * <p>与账号模块 {@code OpencodeAccountChannelAuthManager} 的 {@code toRouteTarget}
     * 保持同一口径：它把渠道转成 OpenAI 兼容路由时用的就是
     * {@code https://opencode.ai/inference/v1}。渠道行走的是直连（账号绑定在本人名下），
     * 这里缺了默认地址会落到 OpenAI 官方域名，报 401/404。</p>
     */
    private static final String OPENCODE_DEFAULT_URL = "https://opencode.ai/inference/v1";

    /**
     * Pollinations 文本网关默认 API 地址（provider=pollinations 且未配置 baseUrl 时使用）。
     *
     * <p>Pollinations 匿名层免登录、免 API Key（模型目录 {@code openai-fast} 的
     * {@code tier=anonymous}），OpenAI 兼容入口挂在 {@code https://text.pollinations.ai/openai}
     * （SDK 在其后拼 {@code /chat/completions}）。免登录渠道（{@code chat-pollinations}）
     * 的路由 baseUrl 恒为空，靠这里的兜底地址落到正确网关，缺了会落到 OpenAI 官方域名报 401/404。</p>
     */
    private static final String POLLINATIONS_DEFAULT_URL = "https://text.pollinations.ai/openai";

    /**
     * 客户端配置
     */
    private final ChatClientSetting setting;

    /**
     * 当前使用的模型名称
     */
    private String model;

    /**
     * 当前温度参数
     */
    private Double temperature;

    /**
     * 当前最大 令牌 数
     */
    private Integer maxTokens;

    /**
     * 当前系统提示词
     */
    private String system;

    /**
     * 当前会话 标识
     */
    private String sessionId;

    /**
     * 对话历史消息列表
     */
    private final List<ChatMessage> history = Wraps.list();

    /**
     * 外部传入的完整历史记录
     */
    private List<ChatMessage> externalHistory;

    /**
     * 工具（函数调用）定义列表
     */
    private final List<ChatTool> tools = Wraps.list();

    /**
     * 工具选择策略（tool_choice）：auto / 无 / required / 指定工具名称
     */
    private String toolChoice;

    /**
     * Top-P 采样参数
     */
    private Double topP;

    /**
     * 停止序列
     */
    private List<String> stop;

    /**
     * 随机种子
     */
    private Long seed;

    /**
     * 响应格式：文本 / json_对象
     */
    private String responseFormat;

    /**
     * 额外请求体参数
     */
    private Map<String, Object> extraBody = Wraps.map();

    /**
     * 自定义 HTTP 请求头
     */
    private Map<String, String> extraHeaders;

    /**
     * 是否启用深度思考
     */
    private boolean thinking;

    /**
     * 深度思考力度
     */
    private String thinkingEffort;

    /**
     * 是否使用流式请求（默认 true：异步 chat() 走流式；chatSync() 内部临时强制为 false）
     */
    private boolean stream = true;

    /**
     * 是否启用智能搜索
     */
    private boolean smartSearch;

    /**
     * 技能管理器
     */
    private SkillManager skillManager;

    /**
     * 已解析的技能正文块（调用方解析后传入，构建请求时内部并入 system）
     */
    private String skillPromptBlock;

    /**
     * 图片附件 URL 列表
     */
    private final List<String> imageUrls = Wraps.list();
    /**
     * 附件列表
     */
    private final List<Attachment> attachments = Wraps.list();

    /**
     * 真伪探测器实例（延迟初始化）
     */
    private OpenAiProbeStation probeStation;

    /**
     * 构造 打开AI 对话客户端
     *
     * @param setting 客户端配置
     */
    public OpenAiChatClient(ChatClientSetting setting) {
        this.setting = setting;
        // 网关缺省地址写回配置：Agent 运行时按 setting.baseUrl 生成 opencode 的 provider 定义，
        // 为空会跳过定义，模型在 CLI 侧就成了「Model unavailable」。kilo / opencode / pollinations
        // 的地址本来就由本类兜底，这里只是把「实际要用的地址」同步进配置，避免两处口径不一致。
        if (setting != null && StringUtils.isBlank(setting.getBaseUrl())) {
            String provider = setting.getProvider();
            if ("kilo".equalsIgnoreCase(provider) || "opencode".equalsIgnoreCase(provider)
                    || "pollinations".equalsIgnoreCase(provider)) {
                setting.setBaseUrl(defaultBaseUrlForProvider());
            }
        }
        this.model = setting.getModel();
        this.temperature = setting.getTemperature();
        this.maxTokens = setting.getMaxTokens();
        this.system = setting.getSystem();
        this.topP = setting.getTopP();
        this.toolChoice = setting.getToolChoice();
        this.stop = setting.getStop() != null ? Wraps.list(setting.getStop()) : null;
        this.seed = setting.getSeed();
        this.responseFormat = setting.getResponseFormat();
        if (setting.getTools() != null) {
            this.tools.addAll(setting.getTools());
        }
    }

    /**
     * 模型
    */
    @Override
    public ChatClient model(String model) {
        this.model = model;
        return this;
    }

    /**
     * Temperature
    */
    @Override
    public ChatClient temperature(double temperature) {
        this.temperature = temperature;
        return this;
    }

    /**
     * 最大值令牌
    */
    @Override
    public ChatClient maxTokens(int maxTokens) {
        this.maxTokens = maxTokens;
        return this;
    }

    /**
     * 系统
    */
    @Override
    public ChatClient system(String system) {
        this.system = system;
        return this;
    }

    /**
     * 添加镜像
    */
    @Override
    public ChatClient addImage(String imageUrl) {
        this.imageUrls.add(imageUrl);
        return this;
    }

    /**
     * 添加Attachment
    */
    @Override
    public ChatClient addAttachment(String name, byte[] data, String mimeType) {
        this.attachments.add(Attachment.builder().name(name).data(data).mimeType(mimeType).build());
        return this;
    }

    /**
     * 添加attachmenturl
    */
    @Override
    public ChatClient addAttachmentUrl(String name, String url, String mimeType) {
        this.attachments.add(Attachment.builder().name(name).url(url).mimeType(mimeType).build());
        return this;
    }

    /**
     * 添加用户历史
    */
    @Override
    public ChatClient addUserHistory(String content) {
        history.add(ChatMessage.builder().role("user").content(content).build());
        return this;
    }

    /**
     * 添加assistant历史
    */
    @Override
    public ChatClient addAssistantHistory(String content) {
        history.add(ChatMessage.builder().role("assistant").content(content).build());
        return this;
    }

    /**
     * 历史
    */
    @Override
    public ChatClient history(List<ChatMessage> messages) {
        this.externalHistory = messages;
        return this;
    }

    /**
     * 会话
    */
    @Override
    public ChatClient session(String sessionId) {
        this.sessionId = sessionId;
        return this;
    }

    /**
     * 新对话
    */
    @Override
    public ChatClient newChat() {
        this.history.clear();
        this.imageUrls.clear();
        this.attachments.clear();
        this.externalHistory = null;
        return this;
    }

    /**
     * Tools
    */
    @Override
    public ChatClient tools(List<ChatTool> tools) {
        this.tools.clear();
        if (tools != null) {
            this.tools.addAll(tools);
        }
        return this;
    }

    /**
     * Tool
    */
    @Override
    public ChatClient tool(ChatTool tool) {
        if (tool != null) {
            this.tools.add(tool);
        }
        return this;
    }

    /**
     * toolchoice
    */
    @Override
    public ChatClient toolChoice(String toolChoice) {
        this.toolChoice = toolChoice;
        return this;
    }

    /**
     * topp
    */
    @Override
    public ChatClient topP(Double topP) {
        this.topP = topP;
        return this;
    }

    /**
     * 停止
    */
    @Override
    public ChatClient stop(List<String> stop) {
        this.stop = stop != null ? Wraps.list(stop) : null;
        return this;
    }

    /**
     * Seed
    */
    @Override
    public ChatClient seed(Long seed) {
        this.seed = seed;
        return this;
    }

    /**
     * 响应格式化
    */
    @Override
    public ChatClient responseFormat(String responseFormat) {
        this.responseFormat = responseFormat;
        return this;
    }

    /**
     * extra主体
    */
    @Override
    public ChatClient extraBody(Map<String, Object> extraBody) {
        this.extraBody = extraBody != null ? extraBody : Wraps.map();
        return this;
    }

    /**
     * extra头部
    */
    @Override
    public ChatClient extraHeaders(Map<String, String> headers) {
        this.extraHeaders = headers;
        return this;
    }

    /**
     * Thinking
    */
    @Override
    public ChatClient thinking(boolean thinking) {
        this.thinking = thinking;
        return this;
    }

    /**
     * thinkingeffort
    */
    @Override
    public ChatClient thinkingEffort(String effort) {
        this.thinkingEffort = effort;
        return this;
    }

    /**
     * 流
    */
    @Override
    public ChatClient stream(boolean stream) {
        this.stream = stream;
        return this;
    }

    /**
     * Smart搜索
    */
    @Override
    public ChatClient smartSearch(boolean smartSearch) {
        this.smartSearch = smartSearch;
        return this;
    }

    /**
     * Skill
    */
    @Override
    public ChatClient skill(SkillManager skillManager) {
        this.skillManager = skillManager;
        return this;
    }

    @Override
    public ChatClient skillPrompt(String block) {
        this.skillPromptBlock = block;
        return this;
    }

    /**
     * 对话同步
    */
    @Override
    public String chatSync(String prompt) {
        ChatSyncResponse response = chatSyncWithResponse(prompt);
        return response == null ? null : response.getText();
    }

    /**
     * 对话同步（携带用量信息）
     * @param prompt 提示词
     * @return 同步响应
    */
    @Override
    public ChatSyncResponse chatSyncWithResponse(String prompt) {
        // 同步方法强制使用非流式：以参数下传而不是改写共享字段，
        // 否则多个线程并发调用同一客户端时会互相覆盖 stream，导致偶发走流式分支。
        var result = new StringBuilder();
        var reasoning = new StringBuilder();
        final AiUsage[] usage = new AiUsage[1];
        doChat(prompt, response -> {
            if (response.getState() == ChatResponse.State.STOP) {
                if (response.getUsage() != null) {
                    usage[0] = response.getUsage();
                }
                return;
            }
            if (response.getState() == ChatResponse.State.STREAMING) {
                if (response.getContent() != null) {
                    result.append(response.getContent());
                }
                if (response.getReasoningContent() != null) {
                    reasoning.append(response.getReasoningContent());
                }
            }
        }, () -> {
        }, failure -> {
            throw new RuntimeException("对话请求失败: " + failure.getMessage(), failure);
        }, false);
        // 只返回正式回答；思维链（reasoning_content）绝不混入返回文本 ——
        // 推理模型思考过程中可能输出含花括号的 JSON 片段，下游结构化解析（extractJson）
        // 会误抓为最终结果（实测补题干因此拿到无 stems 的 JSON 而被判定「数量不符」）。
        String text = result.toString();
        return ChatSyncResponse.builder().text(text).usage(usage[0]).build();
    }

    /**
     * 对话
    */
    @Override
    public void chat(String prompt, Consumer<ChatResponse> consumer) {
        chat(prompt, consumer, () -> {
        }, e -> {
            throw new RuntimeException("对话请求失败: " + e.getMessage(), e);
        });
    }

    /**
     * 对话
     * @param prompt 提示符
     * @param consumer consumer
     * @param onComplete on完成
     * @param onError on错误
     */
    @Override
    public void chat(String prompt, Consumer<ChatResponse> consumer,
                     Runnable onComplete, Consumer<Throwable> onError) {
        doChat(prompt, consumer, onComplete, onError, stream);
    }

    /**
     * 对话实现。本次是否流式以参数传入，不读取可变字段，
     * 因此同一客户端可被多个线程并发调用（同步接口固定传 false）。
     *
     * @param prompt     提示符
     * @param consumer   响应消费者
     * @param onComplete 完成回调
     * @param onError    异常回调
     * @param streaming  本次是否使用流式请求
     */
    private void doChat(String prompt, Consumer<ChatResponse> consumer,
                        Runnable onComplete, Consumer<Throwable> onError, boolean streaming) {
        String actualBaseUrl = normalizeBaseUrl();
        String actualApiKey = setting.getAppKey();

        // 认证方式显式要求凭据（bearer / api_key / oauth）却没给 Key 时快速失败：
        // 否则会发出不带认证头的请求，只在上游得到 401，排查成本高。
        // authScheme 为空或 none 属免鉴权渠道（如 pollinations 匿名层、本地网关），照常放行。
        if (StringUtils.isBlank(actualApiKey) && requiresApiKey(setting.getAuthScheme())) {
            IllegalStateException failure = new IllegalStateException(
                    "未配置 API Key：authScheme=" + setting.getAuthScheme()
                            + " 需要凭据，请在渠道配置中绑定 appKey");
            consumer.accept(ChatResponse.builder()
                    .state(ChatResponse.State.ERROR)
                    .errorMessage(failure.getMessage())
                    .build());
            onError.accept(failure);
            return;
        }

 // 构建 打开AI 请求参数
        ChatCompletionCreateParams.Builder paramsBuilder = ChatCompletionCreateParams.builder()
                .model(model != null ? model : "gpt-3.5-turbo")
                .temperature(temperature != null ? temperature : 0.3)
                .maxTokens(maxTokens != null ? (long) maxTokens : 2048L);

        // 技能注入系统提示词
        String actualSystem = system;
        if (skillManager != null) {
            actualSystem = SkillPrompt.inject(system, skillManager);
        }
        // 调用方解析好的技能正文块：内部并入 system，无需调用方手动拼接
        if (StringUtils.isNotEmpty(skillPromptBlock)) {
            actualSystem = StringUtils.isEmpty(actualSystem)
                    ? skillPromptBlock
                    : actualSystem + "\n\n" + skillPromptBlock;
        }
        if (StringUtils.isNotEmpty(actualSystem)) {
            paramsBuilder.addSystemMessage(actualSystem);
        }

        // 添加对话历史（优先使用外部传入的历史）
        List<ChatMessage> messages = externalHistory != null ? externalHistory : history;
        for (ChatMessage msg : messages) {
            String role = msg.getRole();
            if ("user".equals(role)) {
                paramsBuilder.addUserMessage(msg.getContent());
            } else if ("system".equals(role)) {
                // 摘要上下文等指令性内容必须以 system 下发，降级成 assistant 会被模型当作自己的历史发言
                paramsBuilder.addSystemMessage(msg.getContent());
            } else if ("tool".equals(role)) {
                // 工具执行结果：以 tool 角色回传并关联 tool_call_id
                paramsBuilder.addMessage(ChatCompletionToolMessageParam.builder()
                        .toolCallId(msg.getToolCallId())
                        .content(msg.getContent() == null ? "" : msg.getContent())
                        .build());
            } else if (msg.getToolCalls() != null && !msg.getToolCalls().isEmpty()) {
                // assistant 发起工具调用：携带 tool_calls（正文可空）
                ChatCompletionAssistantMessageParam.Builder assistantBuilder =
                        ChatCompletionAssistantMessageParam.builder();
                if (msg.getContent() != null && !msg.getContent().isEmpty()) {
                    assistantBuilder.content(msg.getContent());
                }
                for (ChatToolCallData toolCall : msg.getToolCalls()) {
                    assistantBuilder.addToolCall(ChatCompletionMessageFunctionToolCall.builder()
                            .id(toolCall.getId())
                            .function(ChatCompletionMessageFunctionToolCall.Function.builder()
                                    .name(toolCall.getName())
                                    .arguments(toolCall.getArguments() == null
                                            ? "{}" : toolCall.getArguments())
                                    .build())
                            .build());
                }
                paramsBuilder.addMessage(assistantBuilder.build());
            } else {
                paramsBuilder.addAssistantMessage(msg.getContent());
            }
        }

        // 添加当前用户输入
        if (StringUtils.isNotEmpty(prompt)) {
            paramsBuilder.addUserMessage(prompt);
        }

        // 工具（函数调用）定义
        if (CollectionUtils.isNotEmpty(tools)) {
            List<ChatCompletionTool> toolDefs = Wraps.list();
            for (ChatTool tool : tools) {
                ChatCompletionTool def = toOpenAiTool(tool);
                if (def != null) {
                    toolDefs.add(def);
                }
            }
            if (!toolDefs.isEmpty()) {
                paramsBuilder.tools(toolDefs);
            }
        }

        // 工具选择策略（tool_choice）
        if (StringUtils.isNotBlank(toolChoice)) {
            ChatCompletionToolChoiceOption choice = toToolChoice(toolChoice);
            if (choice != null) {
                paramsBuilder.toolChoice(choice);
            }
        }

        // 采样与生成参数
        if (topP != null) {
            paramsBuilder.topP(topP);
        }
        if (CollectionUtils.isNotEmpty(stop)) {
            paramsBuilder.stopOfStrings(stop);
        }
        if (seed != null) {
            paramsBuilder.seed(seed);
        }
        applyResponseFormat(paramsBuilder, responseFormat);
        applyExtraBody(paramsBuilder, extraBody);

        // 思考模式与联网搜索
        if (thinking) {
            String effort = thinkingEffort != null ? thinkingEffort : "high";
            paramsBuilder.reasoningEffort(switch (effort) {
                case "low" -> ReasoningEffort.LOW;
                case "medium" -> ReasoningEffort.MEDIUM;
                default -> ReasoningEffort.HIGH;
            });
        }
        if (smartSearch) {
            paramsBuilder.webSearchOptions(ChatCompletionCreateParams.WebSearchOptions.builder()
                    .searchContextSize(ChatCompletionCreateParams.WebSearchOptions.SearchContextSize.MEDIUM)
                    .build());
        }
        if (streaming) {
            // OpenAI 兼容协议默认不在流式分片回 usage，须显式声明后末帧才带 token 统计，
            // 否则下游计量只能记到 0
            paramsBuilder.streamOptions(ChatCompletionStreamOptions.builder()
                    .includeUsage(true)
                    .build());
        }

        ChatCompletionCreateParams params = paramsBuilder.build();

        OpenAIClient client = null;
        StreamResponse<ChatCompletionChunk> streamResponse = null;
        // IP 轮换：从池中借出的出口条目，finally 中按成败归还
        IpEntry ipEntry = null;
        IpPool ipPool = setting == null ? null : setting.getIpPool();
        boolean ipFailed = false;
        try {
 // 构建 打开AI HTTP 客户端
            OpenAIOkHttpClient.Builder clientBuilder = OpenAIOkHttpClient.builder()
                    .baseUrl(actualBaseUrl)
                    .timeout((setting != null && setting.getTimeoutMillis() != null && setting.getTimeoutMillis() > 0L)
                            ? Duration.ofMillis(setting.getTimeoutMillis())
                            : Duration.ofSeconds(90));

            // 认证头解析：SDK 的 apiKey() 恒产生 Authorization: Bearer <key>，
            // 无法表达「api-key: <key>」这类非标准方案（如 Dots Studio 只认 api-key 头）。
            //
            // 标准方案交给 SDK 原生通道；非标准方案改用 SDK 的 provider-authentication
            // 通道（见 OpenAiProviderAuth）——它会抑制 SDK 自动写入的认证头，
            // 目标认证头再由下面的 putHeader 承载。
            Map.Entry<String, String> auth = resolveAuthHeader();
            boolean customAuth = false;
            if (!AuthHeaders.isDefault(auth)) {
                customAuth = OpenAiProviderAuth.apply(clientBuilder);
                if (!customAuth) {
                    // 反射不可用（SDK 升级改名等）时的降级：退回标准 Bearer，保证请求能发出去
                    clientBuilder.apiKey(actualApiKey);
                } else if (auth != null) {
                    clientBuilder.putHeader(auth.getKey(), auth.getValue());
                }
            } else {
                clientBuilder.apiKey(actualApiKey);
            }

            // 配置 HTTP 代理：IP 池轮换优先，其次静态 proxy，最后直连
            if (ipPool != null) {
                ipEntry = ipPool.borrow();
            }
            if (ipEntry != null) {
                clientBuilder.proxy(resolveProxy(ipEntry.proxyString()));
            } else {
                String proxyStr = setting.getProxy();
                if (StringUtils.isNotBlank(proxyStr)) {
                    clientBuilder.proxy(resolveProxy(proxyStr));
                }
            }
            // 配置自定义请求头（认证头由上面统一处理，同名键跳过以免重复）
            Map<String, String> headers = this.extraHeaders != null ? this.extraHeaders
                    : (setting.getExtraHeaders() != null ? setting.getExtraHeaders() : null);
            if (headers != null) {
                String authName = customAuth && auth != null ? auth.getKey() : null;
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    if (StringUtils.equalsIgnoreCase(authName, entry.getKey())) {
                        continue;
                    }
                    clientBuilder.putHeader(entry.getKey(), entry.getValue());
                }
            }
            configureClientBuilder(clientBuilder);
            client = clientBuilder.build();

            // 发送开始事件
            consumer.accept(ChatResponse.builder()
                    .state(ChatResponse.State.START)
                    .build());

            long startTime = System.currentTimeMillis();

            AiUsage.AiUsageBuilder usageBuilder = AiUsage.builder()
                    .model(model)
                    // 用量归属取实际 provider（本客户端同时承载 openai/siliconflow/dots 等
                    // 多个 OpenAI 兼容服务商，写死 openai 会让统计串味）
                    .provider(setting.getProvider() != null ? setting.getProvider() : "openai")
                    .startTime(startTime);

            /**
             * 流式首包时间戳（首个内容 chunk 到达时刻），用于计算首字延迟
            */
            long firstTokenAt = 0;

            if (streaming) {
                // 进行流式请求
                streamResponse = client.chat().completions().createStreaming(params);
                Iterator<ChatCompletionChunk> it = streamResponse.stream().iterator();

                while (it.hasNext()) {
                    ChatCompletionChunk chunk = it.next();
                    // include_usage 时 usage 只在末帧给出，且该帧 choices 为空，必须先于 choices 判空读取
                    if (chunk.usage().isPresent()) {
                        CompletionUsage usage = chunk.usage().get();
                        usageBuilder
                                .inputTokens(usage.promptTokens().map(Long::intValue).orElse(null))
                                .outputTokens(usage.completionTokens().map(Long::intValue).orElse(null))
                                .totalTokens(usage.totalTokens().map(Long::intValue).orElse(null))
                                .cacheTokens(extractCacheTokens(usage));
                        // 流式末帧仍可能带 usage.cost_micros；routing 单价拿不到（chunk 不回）就跳过
                        AiUsageCostSupport.apply(usageBuilder, usage, null, model);
                    }
                    List<ChatCompletionChunk.Choice> choices = chunk.choices().orElse(java.util.Collections.emptyList());
                    if (CollectionUtils.isNotEmpty(choices)) {
                        ChatCompletionChunk.Choice choice = choices.getFirst();

                        // 检查是否完成：不提前 break，末尾还有 usage 帧要读
                        Optional<ChatCompletionChunk.Choice.FinishReason> finishReason = choice.finishReason();
                        if (finishReason.isPresent()) {
                            usageBuilder.finishReason(finishReason.get().toString());
                        }

                        // 提取内容片段
                        Optional<ChatCompletionChunk.Choice.Delta> deltaOpt = choice.delta();
                        if (deltaOpt.isPresent()) {
                            ChatCompletionChunk.Choice.Delta delta = deltaOpt.get();
                            Optional<String> content = delta.content();
                            @SuppressWarnings("unchecked")
                            Map<String, JsonValue> deltaExtra = (Map<String, JsonValue>) ReflectUtils.invoke(
                                    delta, "_additionalProperties", Map.class);
                            String reasoning = extractReasoning(deltaExtra);
                            if (content.isPresent() || reasoning != null) {
                                if (firstTokenAt == 0) {
                                    firstTokenAt = System.currentTimeMillis();
                                }
                            }
                            if (content.isPresent()) {
                                consumer.accept(ChatResponse.builder()
                                        .state(ChatResponse.State.STREAMING)
                                        .content(content.get())
                                        .reasoningContent(reasoning)
                                        .build());
                            } else if (reasoning != null) {
                                consumer.accept(ChatResponse.builder()
                                        .state(ChatResponse.State.STREAMING)
                                        .reasoningContent(reasoning)
                                        .build());
                            }
                            // 工具调用增量（tool_calls）
                            Optional<List<ChatCompletionChunk.Choice.Delta.ToolCall>> rawToolCalls =
                                    delta.toolCalls();
                            if (rawToolCalls.isPresent() && !rawToolCalls.get().isEmpty()) {
                                if (firstTokenAt == 0) {
                                    firstTokenAt = System.currentTimeMillis();
                                }
                                List<ChatToolCallData> toolCallData = Wraps.list();
                                for (ChatCompletionChunk.Choice.Delta.ToolCall raw : rawToolCalls.get()) {
                                    ChatToolCallData.ChatToolCallDataBuilder dataBuilder =
                                            ChatToolCallData.builder().index(raw.index().map(Long::intValue).orElse(0));
                                    raw.id().ifPresent(dataBuilder::id);
                                    raw.function().ifPresent(fn -> {
                                        fn.name().ifPresent(dataBuilder::name);
                                        fn.arguments().ifPresent(dataBuilder::arguments);
                                    });
                                    toolCallData.add(dataBuilder.build());
                                }
                                consumer.accept(ChatResponse.builder()
                                        .state(ChatResponse.State.STREAMING)
                                        .toolCalls(toolCallData)
                                        .build());
                            }
                        }
                    }
                }
            } else {
                // 非流式请求：一次返回完整结果，避免部分中转服务商流式长连接挂起
                ChatCompletion completion;
                List<String> passthrough = setting == null ? null : setting.getPassthroughResponseHeaders();
                if (CollectionUtils.isNotEmpty(passthrough)) {
                    // 透传响应头：只有非流式能拿到上游响应头（SSE 开流后头已发出）
                    ResponseHeaderCapture.begin();
                    try (com.openai.core.http.HttpResponseFor<ChatCompletion> raw =
                                 client.chat().completions().withRawResponse().create(params)) {
                        completion = raw.parse();
                        for (String name : passthrough) {
                            List<String> values = raw.headers().values(name);
                            if (CollectionUtils.isNotEmpty(values)) {
                                ResponseHeaderCapture.put(name, String.join(", ", values));
                            }
                        }
                    }
                } else {
                    completion = client.chat().completions().create(params);
                }
                if (completion.choices().isPresent() && !completion.choices().get().isEmpty()) {
                    ChatCompletion.Choice choice = completion.choices().get().getFirst();
                    Optional<ChatCompletionMessage> messageOpt = choice.message();
                    if (messageOpt.isPresent()) {
                        ChatCompletionMessage message = messageOpt.get();
                        @SuppressWarnings("unchecked")
                        Map<String, JsonValue> messageExtra = (Map<String, JsonValue>) ReflectUtils.invoke(
                                message, "_additionalProperties", Map.class);
                        String reasoning = extractReasoning(messageExtra);
                        message.content().ifPresent(content -> consumer.accept(ChatResponse.builder()
                                .state(ChatResponse.State.STREAMING)
                                .content(content)
                                .reasoningContent(reasoning)
                                .build()));
                        // 非流式工具调用：一次性转换为完整工具数据下发
                        message.toolCalls().ifPresent(rawToolCalls -> {
                            if (!rawToolCalls.isEmpty()) {
                                List<ChatToolCallData> toolCallData = Wraps.list();
                                int idx = 0;
                                for (ChatCompletionMessageToolCall raw : rawToolCalls) {
                                    if (raw.isFunction()) {
                                        ChatCompletionMessageFunctionToolCall fn = raw.asFunction();
                                        ChatToolCallData.ChatToolCallDataBuilder dataBuilder =
                                                ChatToolCallData.builder().index(idx++);
                                        fn.id().ifPresent(dataBuilder::id);
                                        fn.function().ifPresent(fnDef -> {
                                            fnDef.name().ifPresent(dataBuilder::name);
                                            fnDef.arguments().ifPresent(dataBuilder::arguments);
                                        });
                                        toolCallData.add(dataBuilder.build());
                                    }
                                }
                                if (!toolCallData.isEmpty()) {
                                    consumer.accept(ChatResponse.builder()
                                            .state(ChatResponse.State.STREAMING)
                                            .toolCalls(toolCallData)
                                            .build());
                                }
                            }
                        });
                        choice.finishReason().ifPresent(fr -> usageBuilder.finishReason(fr.toString()));
                    }
                }
                if (completion.usage().isPresent()) {
                    CompletionUsage usage = completion.usage().get();
                    usageBuilder
                            .inputTokens(usage.promptTokens().map(Long::intValue).orElse(null))
                            .outputTokens(usage.completionTokens().map(Long::intValue).orElse(null))
                            .totalTokens(usage.totalTokens().map(Long::intValue).orElse(null))
                            .cacheTokens(extractCacheTokens(usage));
                    // 上游自报花费 / 路由观测单价（中转网关常无价目表，见 AiUsageCostSupport）
                    @SuppressWarnings("unchecked")
                    Map<String, JsonValue> completionExtra = (Map<String, JsonValue>) ReflectUtils.invoke(
                            completion, "_additionalProperties", Map.class);
                    AiUsageCostSupport.apply(usageBuilder, usage, completionExtra, model);
                }
            }

            long duration = System.currentTimeMillis() - startTime;
            usageBuilder.durationMillis(duration);
            if (firstTokenAt > 0) {
                usageBuilder.firstTokenLatencyMillis(firstTokenAt - startTime);
            } else if (!streaming) {
                // 非流式请求无法观测首包，用户看到首字的时间即完整响应到达时间
                usageBuilder.firstTokenLatencyMillis(duration);
            }

            // 发送结束事件
            consumer.accept(ChatResponse.builder()
                    .state(ChatResponse.State.STOP)
                    .usage(usageBuilder.build())
                    .build());
            onComplete.run();

        } catch (Exception e) {
            ipFailed = true;
            log.error("OpenAI 对话请求失败: {}", e.getMessage(), e);
            // 发送错误事件
            consumer.accept(ChatResponse.builder()
                    .state(ChatResponse.State.ERROR)
                    .errorMessage(e.getMessage())
                    .build());
            onError.accept(e);
        } finally {
            // 释放资源
            if (streamResponse != null) {
                try {
                    streamResponse.close();
                } catch (Exception e) {
                    log.debug("关闭流式响应失败", e);
                }
            }
            if (client != null) {
                try {
                    client.close();
                } catch (Exception e) {
                    log.debug("关闭 OpenAI 客户端失败", e);
                }
            }
            // 归还轮换 IP（失败累计达阈值时由池剔除）
            if (ipEntry != null && ipPool != null) {
                ipPool.release(ipEntry, !ipFailed);
            }
        }
    }

    /**
     * 将统一的 {@link ChatTool} 定义转换为 打开AI 的 {@link ChatCompletionTool}。
     *
     * @param tool 工具定义
     * @return OpenAI 工具对象，工具名称为空时返回 空
     */
    private static ChatCompletionTool toOpenAiTool(ChatTool tool) {
        if (tool == null || tool.getName() == null || tool.getName().isBlank()) {
            return null;
        }
        FunctionDefinition.Builder functionBuilder = FunctionDefinition.builder().name(tool.getName());
        if (tool.getDescription() != null && !tool.getDescription().isBlank()) {
            functionBuilder.description(tool.getDescription());
        }
        if (tool.getParameters() != null && !tool.getParameters().isEmpty()) {
            functionBuilder.parameters(FunctionParameters.builder()
                    .additionalProperties(toJsonValueMap(tool.getParameters()))
                    .build());
        }
        return ChatCompletionTool.ofFunction(ChatCompletionFunctionTool.builder()
                .function(functionBuilder.build())
                .build());
    }

    /**
     * 将字符串形式的 tool_choice 转换为 打开AI 工具选择对象。
     *
     * @param toolChoice tool_choice 取值
     * @return OpenAI 工具选择对象，无法识别时返回 空
     */
    private static ChatCompletionToolChoiceOption toToolChoice(String toolChoice) {
        if (StringUtils.isBlank(toolChoice)) {
            return null;
        }
        String value = toolChoice.trim().toLowerCase();
        return switch (value) {
            case "none" -> ChatCompletionToolChoiceOption.ofAuto(ChatCompletionToolChoiceOption.Auto.NONE);
            case "auto" -> ChatCompletionToolChoiceOption.ofAuto(ChatCompletionToolChoiceOption.Auto.AUTO);
            case "required" -> ChatCompletionToolChoiceOption.ofAuto(ChatCompletionToolChoiceOption.Auto.REQUIRED);
            default -> ChatCompletionToolChoiceOption.ofNamedToolChoice(
                    ChatCompletionNamedToolChoice.builder()
                            .function(ChatCompletionNamedToolChoice.Function.builder().name(toolChoice.trim()).build())
                            .build());
        };
    }

    /**
     * 将统一 JSON 模式（映射 形式）转换为 打开AI json值 映射。
     *
     * @param params 参数 模式
     * @return JsonValue 映射
     */
    private static Map<String, JsonValue> toJsonValueMap(Map<String, Object> params) {
        Map<String, JsonValue> result = Wraps.map();
        if (params != null) {
            for (Map.Entry<String, Object> entry : params.entrySet()) {
                if (entry.getValue() != null) {
                    result.put(entry.getKey(), JsonValue.from(entry.getValue()));
                }
            }
        }
        return result;
    }

    /**
     * 应用响应格式（响应_格式化）。
     *
     * <p>当前支持 text 与 json_object，json_schema 需要额外 schema 定义，暂不自动生成。
     *
     * @param builder        打开AI 请求参数构建器
     * @param responseFormat 响应格式取值
     */
    private static void applyResponseFormat(ChatCompletionCreateParams.Builder builder, String responseFormat) {
        if (StringUtils.isBlank(responseFormat)) {
            return;
        }
        String value = responseFormat.trim().toLowerCase();
        if ("json_object".equals(value)) {
            builder.responseFormat(ResponseFormatJsonObject.builder().build());
        } else if ("json_schema".equals(value)) {
            log.debug("response_format=json_schema 需要额外 schema 定义，OpenAiChatClient 暂不自动构建");
        } else {
            builder.responseFormat(ResponseFormatText.builder().build());
        }
    }

    /**
     * 应用额外请求体参数，将通用 键 映射到 打开AI 标准字段。
     *
     * <p>常用的 key（frequency_penalty、presence_penalty、max_completion_tokens、user）
     * 走 SDK 的类型化入口；其余 key 原样透传到请求体，用于供应商私有开关，
     * 例如通义/蚂蚁百灵系的 {@code enable_thinking=false}、本地引擎的 {@code top_k}。
     * 调用方显式设置的 key 才会透传，未设置时请求体与历史行为一致。
     *
     * @param builder   打开AI 请求参数构建器
     * @param extraBody 额外请求体参数
     */
    private static void applyExtraBody(ChatCompletionCreateParams.Builder builder, Map<String, Object> extraBody) {
        if (CollectionUtils.isEmpty(extraBody)) {
            return;
        }
        for (Map.Entry<String, Object> entry : extraBody.entrySet()) {
            Object value = entry.getValue();
            if (value == null) {
                continue;
            }
            switch (entry.getKey()) {
                case "frequency_penalty" -> {
                    if (value instanceof Number number) {
                        builder.frequencyPenalty(number.doubleValue());
                    }
                }
                case "presence_penalty" -> {
                    if (value instanceof Number number) {
                        builder.presencePenalty(number.doubleValue());
                    }
                }
                case "max_completion_tokens" -> {
                    if (value instanceof Number number) {
                        builder.maxCompletionTokens(number.longValue());
                    }
                }
                case "user" -> builder.user(String.valueOf(value));
                default -> builder.putAdditionalBodyProperty(entry.getKey(), JsonValue.from(value));
            }
        }
    }

    /**
     * 规范化 API 基础地址
     *
     * <p>移除末尾多余的斜杠，若未配置则使用默认地址。
     *
     * @return 规范化后的 URL
     */
    private String normalizeBaseUrl() {
        String url = setting.getBaseUrl();
        if (StringUtils.isBlank(url)) {
            url = defaultBaseUrlForProvider();
        }
        if (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    /**
     * 认证方案是否要求凭据
     *
     * <p>{@code authScheme} 为空或 {@code none} 属免鉴权渠道（如 pollinations 匿名层、
     * 本地网关），无 Key 也照常放行；显式声明 {@code bearer / api_key / oauth} 却
     * 没有 Key 时属于配置缺失，应在本地快速失败而不是等上游回 401。</p>
     *
     * @param authScheme 认证方案
     * @return true 表示必须提供 API Key
     */
    private static boolean requiresApiKey(String authScheme) {
        return StringUtils.isNotBlank(authScheme) && !AuthHeaders.isNone(authScheme);
    }

    /**
     * 按 provider 返回缺省 API 基础地址
     *
     * <p>baseUrl 未配置时按 provider 路由到对应的官方网关；
     * 未知 provider 回退到 OpenAI 官方地址。
     *
     * @return 缺省基础地址
     */
    private String defaultBaseUrlForProvider() {
        String provider = setting.getProvider();
        // 渠道行的 platform 是大写（KILO / OPENCODE），ChatClient SPI 名是小写，
        // 这里必须忽略大小写，否则取不到网关地址会落到 OpenAI 官方域名。
        if ("kilo".equalsIgnoreCase(provider)) {
            return KILO_DEFAULT_URL;
        }
        if ("opencode".equalsIgnoreCase(provider)) {
            return OPENCODE_DEFAULT_URL;
        }
        if ("pollinations".equalsIgnoreCase(provider)) {
            return POLLINATIONS_DEFAULT_URL;
        }
        return DEFAULT_URL;
    }

    /**
     * 解析代理地址字符串
     *
     * @param proxyStr 代理地址字符串，支持 http://、socks5:// 格式
     * @return Proxy 对象，解析失败时返回 空
     */
    private static Proxy resolveProxy(String proxyStr) {
        if (StringUtils.isBlank(proxyStr)) {
            return null;
        }
        Proxy.Type proxyType;
        String hostPort;
        if (proxyStr.startsWith("socks5://") || proxyStr.startsWith("socks://")) {
            proxyType = Proxy.Type.SOCKS;
            hostPort = proxyStr.substring(proxyStr.indexOf("://") + 3);
        } else if (proxyStr.startsWith("http://")) {
            proxyType = Proxy.Type.HTTP;
            hostPort = proxyStr.substring(7);
        } else {
            proxyType = Proxy.Type.HTTP;
            hostPort = proxyStr;
        }
        String[] parts = hostPort.split(":");
        String host = parts[0];
        int port = parts.length > 1 ? Integer.parseInt(parts[1]) : 80;
        return new Proxy(proxyType, new InetSocketAddress(host, port));
    }

    /**
     * 附加
     * @param additionalProps additionalprops
     * @return extractReasonML的结果
     */
    private static String extractReasoning(Map<String, JsonValue> additionalProps) {
        if (CollectionUtils.isEmpty(additionalProps)) {
            return null;
        }
        for (String key : new String[]{"reasoning_content", "reasoning"}) {
            JsonValue rv = additionalProps.get(key);
            if (rv != null) {
                Optional<String> val = rv.asString();
                if (val.isPresent()) {
                    return val.get();
                }
            }
        }
        return null;
    }

    /**
     * 从 {@link CompletionUsage} 中提取缓存命中 令牌 数。
     *
     * <p>OpenAI Prompt Caching 功能会在 {@code prompt_tokens_details.cached_tokens} 中返回缓存命中的 Token 数。
     *
     * @param usage 完成用量
     * @return 缓存命中 令牌 数，不可用时返回 0
     */
    private static int extractCacheTokens(CompletionUsage usage) {
        if (usage == null) {
            return 0;
        }
        try {
            return usage.promptTokensDetails()
                    .map(PromptTokensDetails::cachedTokens)
                    .filter(java.util.Optional::isPresent)
                    .map(opt -> opt.get().intValue())
                    .orElse(0);
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * 探针
    */
    @Override
    public ProbeReport probe() {
        if (probeStation == null) {
            probeStation = new OpenAiProbeStation(setting);
        }
        return probeStation.probe();
    }

    @Override
    public ChatClientSetting getSetting() {
        return setting;
    }

    /**
     * 指标能力（价格 / 上下文窗口 / 能力标志）
     *
     * <p>OpenAI 兼容协议由本客户端承载多家提供商（deepseek / moonshot / groq /
     * xai / mistral / siliconflow / qwen 等）。指标来源统一委托给
     * {@link com.chua.common.support.ai.chat.indicator.ChatClientIndicators}：
     * 优先使用 {@code metrics_url}，否则按 {@code provider} 路由到官方端点、
     * Models.dev 或 Vercel AI Gateway。无法识别的提供商返回 {@code null}，
     * 上层回退指标库快照。</p>
     */
    @Override
    public ChatClientIndicator indicator() {
        return ChatClient.super.indicator();
    }

    @Override
    public String getModel() {
        return model;
    }

    /**
     * 子类钩子：在构建 OpenAI HTTP 客户端之前自定义 builder。
     *
     * <p>默认空实现。EacChatClient 覆写此方法注入 HMAC 签名拦截器，
     * 其余子类（如 Kilo keyless）无需干预。</p>
     *
     * @param builder OpenAI OkHttp 客户端构建器
     */
    protected void configureClientBuilder(OpenAIOkHttpClient.Builder builder) {
        // 默认空实现，子类可覆写
    }}