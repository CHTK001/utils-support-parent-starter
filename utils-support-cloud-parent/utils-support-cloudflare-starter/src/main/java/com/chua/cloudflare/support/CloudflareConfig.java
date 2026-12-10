package com.chua.cloudflare.support;

import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serializable;

/**
 * Cloudflare 客户端配置。
 *
 * <p>用于构造 {@link CloudflareClient}。包含 API 认证、账户/数据库标识等核心参数。
 * 推荐通过 Spring Boot 配置绑定（{@code @ConfigurationProperties}）注入。</p>
 *
 * <p><b>鉴权方式</b>：Cloudflare API v4 支持两种凭据，客户端按「令牌优先」自动选择：
 * <ul>
 *   <li><b>API Token（推荐）</b>：填写 {@code token}，请求头为 {@code Authorization: Bearer <token>}；</li>
 *   <li><b>全局 API Key</b>：填写 {@code email} + {@code apiKey}，请求头为
 *       {@code X-Auth-Email: <email>} 与 {@code X-Auth-Key: <apiKey>}；</li>
 *   <li><b>用户服务 Key</b>：填写 {@code userServiceKey}，请求头为
 *       {@code X-Auth-User-Service-Key: <userServiceKey>}，仅用于 Zero Trust 部分端点。</li>
 * </ul>
 * 三种凭据均缺失时构造客户端抛 {@code AuthenticationException}。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Data
@Accessors(chain = true)
public class CloudflareConfig implements Serializable {

    private static final long serialVersionUID = 1L; // 串行版本uid

    /**
     * API 令牌 或 账户 API 键。访问 D1 推荐使用 API 令牌。
     */
    private String token;

    /**
     * 账户 标识（账户 标识），D1 REST 接口路径需要。
     */
    private String accountId;

    /**
     * 默认数据库 标识（D1 database_标识）。
     */
    private String databaseId;

    /**
     * API 基础地址。Cloudflare 固定为 {@code https://api.cloudflare.com/client/v4}。
     */
    private String baseUrl = "https://api.cloudflare.com/client/v4";

    /**
     * 单次请求超时（毫秒）。
     */
    private long timeoutMs = 30_000L;

    /**
     * 全局 API Key 对应的账户邮箱（与 {@code apiKey} 搭配使用，走 X-Auth-Email 鉴权）。
     */
    private String email;

    /**
     * 全局 API Key（与 {@code email} 搭配使用，走 X-Auth-Key 鉴权）。
     */
    private String apiKey;

    /**
     * 用户服务 Key（X-Auth-User-Service-Key 鉴权），仅 Zero Trust 部分端点使用。
     */
    private String userServiceKey;

    /**
     * 失败重试次数（不含首次请求），仅对 429 / 5xx 与网络抖动生效；
     * 非 2xx 的 4xx 业务错误不重试。
     */
    private int maxRetries = 2;

    /**
     * 重试基础退避间隔（毫秒），实际间隔按指数退避 {@code base * 2^n} 计算。
     */
    private long retryBackoffMs = 500L;

    /**
     * 是否为 API Token 鉴权（{@code token} 非空即为真）。
     *
     * @return true 表示使用 Bearer 令牌
     */
    public boolean isTokenAuth() {
        return token != null && !token.isEmpty();
    }

    /**
     * 是否为全局 API Key 鉴权（{@code email} 与 {@code apiKey} 均非空即为真）。
     *
     * @return true 表示使用 X-Auth-Email / X-Auth-Key
     */
    public boolean isApiKeyAuth() {
        return email != null && !email.isEmpty()
                && apiKey != null && !apiKey.isEmpty();
    }
}
