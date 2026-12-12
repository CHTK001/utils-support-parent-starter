package com.chua.common.support.ai.chat.protocol;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.filter.ServerFilter;
import com.chua.common.support.network.server.filter.ServerFilterChain;
import com.chua.common.support.network.server.request.ServerRequest;
import com.chua.common.support.network.server.response.ServerResponse;
import com.chua.common.support.spi.annotations.Spi;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;

/**
 * AI 令牌认证过滤器 — 校验请求中的 Bearer Token。
 *
 * <p>从 {@code Authorization: Bearer xxx} 头中提取 token，
 * 通过 {@link AiTokenProvider} 校验其有效性。
 * 校验通过后将 token 分组设置到请求属性，供下游 {@link AiProtocolServerFilter} 做模型分组路由。
 *
 * <p>token 数据来源：由 {@link AiTokenProvider} 提供。
 * 通常从 {@link com.chua.common.support.ai.chat.aggregate.AggregateChatClient#getTokenProvider()} 获取。
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi("ai_token")
public class AiTokenServerFilter implements ServerFilter {

    /**
     * 请求属性名：token 分组
     */
    public static final String ATTR_TOKEN_GROUP = "_ai_token_group";
    /**
     * 请求属性名：token 值
     */
    public static final String ATTR_TOKEN_VALUE = "_ai_token_value";
    /**
     * 请求属性名：token 对象
     */
    public static final String ATTR_TOKEN = "_ai_token";

    /**
     * 令牌提供者
     */
    private final AiTokenProvider tokenProvider;

    /**
     * 未认证时的错误消息
     *
     * Unauthorized消息
     */
    @Setter
    private String unauthorizedMessage = "Invalid or expired token";

    /**
     * 是否启用
     */
    @Setter
    private boolean enabled = true;

    /**
     * 无参构造（SPI 按名解析用）：令牌提供者为空时 {@link #doFilter} 直接放行，
     * 实际提供者由宿主在 init 时经属性注入或构造器注入。
     */
    public AiTokenServerFilter() {
        this.tokenProvider = null;
    }

    /**
     * 创建 AiTokenServerFilter 实例
     * @param tokenProvider tokenProvider
     */
    public AiTokenServerFilter(AiTokenProvider tokenProvider) {
        this.tokenProvider = tokenProvider;
    }

    /**
     * Do过滤
     */
    @Override
    public void doFilter(ServerRequest request, ServerResponse response, ServerFilterChain chain) throws Exception {
        // 未启用或无 token → 直接放行
        if (!enabled || tokenProvider == null || tokenProvider.count() == 0) {
            chain.doFilter(request, response);
            return;
        }

        // 提取 Authorization header
        String auth = request.getHeader("Authorization");
        if (auth == null || !auth.startsWith("Bearer ")) {
            sendUnauthorized(response, "Missing or invalid Authorization header");
            return;
        }

        String tokenValue = auth.substring(7).trim();
        if (tokenValue.isBlank()) {
            sendUnauthorized(response, "Empty token");
            return;
        }

        // 通过 AiTokenProvider 校验
        AiToken token = tokenProvider.getValidToken(tokenValue);
        if (token == null) {
            sendUnauthorized(response, unauthorizedMessage);
            return;
        }

        // 将 token 信息设置到请求属性，供下游使用
        request.setAttribute(ATTR_TOKEN, token);
        request.setAttribute(ATTR_TOKEN_VALUE, tokenValue);
        request.setAttribute(ATTR_TOKEN_GROUP, token.getGroup());

        log.debug("[AiTokenServerFilter] token 校验通过: group={}", token.getGroup());
        chain.doFilter(request, response);
    }

    /**
     * 发送Unauthorized
     * @param response 响应，不允许为 null
     * @param message 消息，不允许为 null
     */
    private void sendUnauthorized(ServerResponse response, String message) {
        response.setStatus(401);
        response.setContentType("application/json; charset=utf-8");
        response.setBody("{\"error\":{\"message\":\"" + message + "\",\"type\":\"authentication_error\"}}");
        response.end();
    }

    /**
     * 获取Order
     */
    @Override
    public int getOrder() {
        return 50;
    }

    /**
     * 获取过滤Id
     */
    @Override
    public String getFilterId() {
        return "AiTokenServerFilter";
    }

    /**
     * SupportProtocols
     */
    @Override
    public ProtocolType[] supportProtocols() {
        return new ProtocolType[]{ProtocolType.HTTP};
    }
}