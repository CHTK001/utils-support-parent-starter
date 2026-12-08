package com.chua.openai.support;

import com.chua.common.support.ai.AiUsage;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import com.chua.common.support.ai.chat.ChatResponse;
import com.chua.common.support.ai.chat.ChatSyncResponse;
import com.chua.common.support.ai.chat.ModelDefinition;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonNode;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import lombok.extern.slf4j.Slf4j;

import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Codex 账号 accessToken 对话客户端（Responses 语义）。
 *
 * <p>与 {@link OpenAiResponsesChatClient} 的区别只在传输层：</p>
 * <ul>
 *   <li>认证凭据是 Codex 账号的 {@code access_token}（不是 {@code sk-} API Key），
 *       放在 {@link ChatClientSetting#getAppKey()}；</li>
 *   <li>端点默认 {@code https://chatgpt.com/backend-api/codex/responses}，
 *       可用 {@code baseUrl} 覆盖（写 {@code .../codex} 或完整 {@code .../responses} 均可）；</li>
 *   <li>请求头补充 {@code chatgpt-account-id}、{@code OpenAI-Beta}、{@code originator}、
 *       {@code session_id}；请求体强制 {@code store=false}、{@code stream=true} 与
 *       {@code include=["reasoning.encrypted_content"]}。</li>
 * </ul>
 *
 * <p>账号标识取值顺序：{@code extraHeaders.chatgpt-account-id} →
 * {@code extraHeaders.account_id} → {@link ChatClientSetting#getAppSecret()}。</p>
 *
 * <p><b>能力边界：</b>ChatGPT/Codex 账号 token 没有 Chat Completions 端点，
 * 本客户端只实现 Responses 协议；{@link #chatSync(String)} 通过聚合 SSE 流实现，
 * 不发送非流式请求。Token 有效期由调用方负责刷新，本类不做续期。</p>
 *
 * <p><b>未验证声明：</b>Codex 后端属于非 OpenAI 公开 API，端点与必需头可能随
 * 客户端版本变化；本实现按 Codex CLI 的既有调用约定编写，未接入真实账号验证。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
@Slf4j
@Spi({"chatgpt", "openai-access-token"})
public class OpenAiAccessTokenChatClient extends OpenAiResponsesChatClient {

    /**
     * Codex 后端默认基础地址（其后再拼 {@code /responses}）。
     */
    private static final String DEFAULT_BASE_URL = "https://chatgpt.com/backend-api/codex";

    /**
     * Codex 账号默认模型；账号可用模型随订阅变化，渠道应显式配置模型覆盖。
     */
    private static final String DEFAULT_CODEX_MODEL = "gpt-5.1-codex";

    /**
     * 未配置系统提示词时的兜底指令，避免请求体缺少 {@code instructions}。
     */
    private static final String DEFAULT_INSTRUCTIONS = "You are a helpful assistant.";

    /**
     * ChatGPT 账号标识（{@code chatgpt-account-id}），可为空。
     */
    private final String accountId;

    /**
     * 会话标识，随客户端实例固定，用于上游会话粘滞。
     */
    private final String sessionId;

    /**
     * 构造 Codex accessToken 客户端。
     *
     * @param setting 客户端配置，{@code appKey} 为 accessToken
     */
    public OpenAiAccessTokenChatClient(ChatClientSetting setting) {
        super(normalize(setting));
        ChatClientSetting actual = getSetting();
        this.accountId = resolveAccountId(actual);
        this.sessionId = UUID.randomUUID().toString();
        stream(true);
        if (StringUtils.isBlank(actual.getAppKey())) {
            log.warn("[OpenAiAccessToken] appKey 为空，Codex 后端会返回 401；请在渠道凭据中绑定 access_token");
        } else if (StringUtils.isBlank(accountId)) {
            log.debug("[OpenAiAccessToken] 未能从 accessToken 解析 account_id，请求将不带 chatgpt-account-id");
        }
    }

    /**
     * 规范化配置：补默认地址与 Bearer 认证方案。
     *
     * <p>返回副本而不是就地改写：同一个 {@link ChatClientSetting} 可能被复用来构造
     * 多个客户端，改调用方的对象会把 Codex 的地址与认证方案泄漏给别的客户端。</p>
     *
     * @param setting 原始配置，可为 null
     * @return 可直接交给父类构造的配置
     */
    private static ChatClientSetting normalize(ChatClientSetting setting) {
        if (setting == null) {
            return ChatClientSetting.builder()
                    .baseUrl(DEFAULT_BASE_URL)
                    .authScheme("oauth")
                    .build();
        }
        boolean defaultBaseUrl = StringUtils.isBlank(setting.getBaseUrl());
        boolean defaultAuthScheme = StringUtils.isBlank(setting.getAuthScheme());
        if (!defaultBaseUrl && !defaultAuthScheme) {
            return setting;
        }
        ChatClientSetting.ChatClientSettingBuilder builder = setting.toBuilder();
        if (defaultBaseUrl) {
            builder.baseUrl(DEFAULT_BASE_URL);
        }
        if (defaultAuthScheme) {
            builder.authScheme("oauth");
        }
        return builder.build();
    }

    /**
     * 解析 ChatGPT 账号标识。
     *
     * @param setting 客户端配置
     * @return 账号标识；未配置时返回 null
     */
    private static String resolveAccountId(ChatClientSetting setting) {
        Map<String, String> headers = setting.getExtraHeaders();
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                String key = entry.getKey();
                if (key == null) {
                    continue;
                }
                if (("chatgpt-account-id".equalsIgnoreCase(key) || "account_id".equalsIgnoreCase(key))
                        && StringUtils.isNotBlank(entry.getValue())) {
                    return entry.getValue().trim();
                }
            }
        }
        if (StringUtils.isNotBlank(setting.getAppSecret())) {
            return setting.getAppSecret().trim();
        }
        return accountIdFromToken(setting.getAppKey());
    }

    /**
     * 从 accessToken 的 JWT 载荷解析账号标识。
     *
     * <p>Codex 的 token 通常是 JWT，账号标识位于
     * {@code https://api.openai.com/auth.chatgpt_account_id}，部分签发版本也会放在
     * 顶层 {@code chatgpt_account_id} / {@code account_id}。解析失败或非 JWT 时返回 null，
     * 请求退化为不带 {@code chatgpt-account-id} 头。</p>
     *
     * @param token accessToken
     * @return 账号标识；无法解析时返回 null
     */
    private static String accountIdFromToken(String token) {
        if (StringUtils.isBlank(token)) {
            return null;
        }
        String[] parts = token.split("\\.");
        if (parts.length < 2) {
            return null;
        }
        try {
            byte[] payload = Base64.getUrlDecoder().decode(parts[1]);
            JsonNode root = Json.parse(new String(payload, StandardCharsets.UTF_8));
            String direct = firstClaim(root, "chatgpt_account_id", "account_id");
            if (direct != null) {
                return direct;
            }
            JsonNode auth = root.get("https://api.openai.com/auth");
            return firstClaim(auth, "chatgpt_account_id", "account_id");
        } catch (RuntimeException failure) {
            return null;
        }
    }

    /**
     * 按顺序读取第一个非空 claim。
     *
     * @param node JWT 载荷节点，可为 null
     * @param keys claim 名称
     * @return claim 值；不存在时返回 null
     */
    private static String firstClaim(JsonNode node, String... keys) {
        if (node == null) {
            return null;
        }
        for (String key : keys) {
            String value = node.get(key).toStringValue();
            if (StringUtils.isNotBlank(value)) {
                return value.trim();
            }
        }
        return null;
    }

    /**
     * Codex 端点：基础地址后只拼一次 {@code /responses}。
     *
     * @return 完整请求地址
     */
    @Override
    protected String endpoint() {
        ChatClientSetting actual = getSetting();
        String base = actual == null ? null : actual.getBaseUrl();
        if (StringUtils.isBlank(base)) {
            base = DEFAULT_BASE_URL;
        }
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (base.endsWith("/responses")) {
            return base;
        }
        return base + "/responses";
    }

    /**
     * Codex 默认模型。
     *
     * @return 默认模型名
     */
    @Override
    protected String defaultModel() {
        return DEFAULT_CODEX_MODEL;
    }

    /**
     * 强制流式：Codex 后端只接受 {@code stream=true} 的 Responses 请求。
     *
     * @param stream 调用方期望值，本实现忽略
     * @return 当前客户端
     */
    @Override
    public ChatClient stream(boolean stream) {
        super.stream(true);
        return this;
    }

    /**
     * 补充 Codex 传输层请求头。
     *
     * @param builder 请求构建器
     */
    @Override
    protected void decorate(HttpRequest.Builder builder) {
        builder.setHeader("OpenAI-Beta", "responses=experimental");
        builder.setHeader("originator", "codex_cli_rs");
        builder.setHeader("session_id", sessionId);
        if (StringUtils.isNotBlank(accountId)) {
            builder.setHeader("chatgpt-account-id", accountId);
        }
    }

    /**
     * 补充 Codex 必需的请求体字段。
     *
     * @param body 请求体
     */
    @Override
    protected void decorateBody(Map<String, Object> body) {
        body.put("store", false);
        body.put("include", List.of("reasoning.encrypted_content"));
        body.put("stream", true);
        if (body.get("instructions") == null) {
            body.put("instructions", DEFAULT_INSTRUCTIONS);
        }
    }

    /**
     * 同步调用：聚合 SSE 增量，避免非流式请求被 Codex 后端拒绝。
     *
     * @param prompt 用户输入
     * @return 文本与用量
     */
    @Override
    public ChatSyncResponse chatSyncWithResponse(String prompt) {
        StringBuilder text = new StringBuilder();
        AiUsage[] usage = new AiUsage[1];
        Throwable[] failure = new Throwable[1];
        chat(prompt, response -> {
            if (response.getState() == ChatResponse.State.STREAMING && response.getContent() != null) {
                text.append(response.getContent());
            }
            if (response.getState() == ChatResponse.State.STOP) {
                usage[0] = response.getUsage();
            }
        }, () -> {
        }, error -> failure[0] = error);
        if (failure[0] != null) {
            throw new IllegalStateException("OpenAI Codex Responses 调用失败", failure[0]);
        }
        return ChatSyncResponse.builder().text(text.toString()).usage(usage[0]).build();
    }

    /**
     * ChatGPT 后端不提供 OpenAI 兼容的模型目录，返回空清单。
     *
     * <p>不能委托 {@link OpenAiChatClient#models()}：那会用 accessToken 去请求
     * {@code api.openai.com/v1/models}，必然 401。模型清单应由渠道侧维护。</p>
     *
     * @return 空清单
     */
    @Override
    public List<ModelDefinition> models() {
        log.debug("[OpenAiAccessToken] Codex 后端无 OpenAI 兼容模型目录，返回空清单");
        return List.of();
    }
}
