package com.chua.enhance.support.linuxdo;

import com.chua.common.support.utils.StringUtils;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Linux.do 客户端配置。
 *
 * <p>Linux.do 使用 Discourse 的 JSON 接口，但站点位于 Cloudflare 之后：匿名直接请求
 * 通常会收到 {@code cf-mitigated: challenge}。需要具备以下任一凭证或组合：</p>
 * <ul>
 *   <li>浏览器 Cookie（推荐包含 {@code cf_clearance}、{@code _forum_session}、{@code _t}），
 *       且 {@link #userAgent()} 与复制 Cookie 的浏览器保持一致；</li>
 *   <li>Discourse User API Key（{@code User-Api-Key} 请求头，可选 {@code User-Api-Client-Id}）；</li>
 *   <li>管理员 / 站点 API Key（{@code Api-Key} + {@code Api-Username} 请求头）。</li>
 * </ul>
 *
 * <p>本配置为不可变数据载体，使用 {@link #builder()} 构建。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public record LinuxDoClientSetting(
        String baseUrl,
        String cookie,
        String userAgent,
        String userApiKey,
        String userApiClientId,
        String apiKey,
        String apiUsername,
        String proxyHost,
        int proxyPort,
        long connectTimeoutMillis,
        long readTimeoutMillis,
        Map<String, String> headers) {

    /**
     * Linux.do 默认站点地址
     */
    public static final String DEFAULT_BASE_URL = "https://linux.do";

    /**
     * 默认 User-Agent（与常见桌面 Chrome 一致）
     */
    public static final String DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/145.0.0.0 Safari/537.36";

    /**
     * 默认连接超时（毫秒）
     */
    public static final long DEFAULT_CONNECT_TIMEOUT_MILLIS = 30_000L;

    /**
     * 默认读取超时（毫秒）
     */
    public static final long DEFAULT_READ_TIMEOUT_MILLIS = 30_000L;

    /**
     * 紧凑构造器：归一化地址、超时与空值，并对请求头做防御性拷贝。
     */
    public LinuxDoClientSetting {
        baseUrl = normalizeBaseUrl(baseUrl);
        cookie = blankToNull(cookie);
        userAgent = StringUtils.isBlank(userAgent) ? DEFAULT_USER_AGENT : userAgent.trim();
        userApiKey = blankToNull(userApiKey);
        userApiClientId = blankToNull(userApiClientId);
        apiKey = blankToNull(apiKey);
        apiUsername = blankToNull(apiUsername);
        proxyHost = blankToNull(proxyHost);
        proxyPort = proxyPort < 0 ? 0 : proxyPort;
        connectTimeoutMillis = connectTimeoutMillis > 0 ? connectTimeoutMillis : DEFAULT_CONNECT_TIMEOUT_MILLIS;
        readTimeoutMillis = readTimeoutMillis > 0 ? readTimeoutMillis : DEFAULT_READ_TIMEOUT_MILLIS;
        if (headers == null || headers.isEmpty()) {
            headers = Map.of();
        } else {
            Map<String, String> copied = new LinkedHashMap<>();
            headers.forEach((key, value) -> {
                if (key != null && value != null) {
                    copied.put(key, value);
                }
            });
            headers = Collections.unmodifiableMap(copied);
        }
    }

    /**
     * 创建默认配置（匿名访问；实际会被 Cloudflare 挑战，仅用于本地或测试站点）。
     *
     * @return 默认配置
     */
    public static LinuxDoClientSetting defaults() {
        return builder().build();
    }

    /**
     * 创建配置构建器。
     *
     * @return 构建器
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * 是否配置了代理。
     *
     * @return 代理主机非空且端口大于 0 时返回 true
     */
    public boolean hasProxy() {
        return proxyHost != null && proxyPort > 0;
    }

    /**
     * 归一化站点基础地址：去空白、补协议、去尾部斜杠。
     *
     * @param baseUrl 原始地址
     * @return 归一化后的地址
     */
    private static String normalizeBaseUrl(String baseUrl) {
        if (StringUtils.isBlank(baseUrl)) {
            return DEFAULT_BASE_URL;
        }
        String normalized = baseUrl.trim();
        if (!normalized.startsWith("http://") && !normalized.startsWith("https://")) {
            normalized = "https://" + normalized;
        }
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    /**
     * 空白字符串归一为 null。
     *
     * @param value 原始值
     * @return 去空白后的值或 null
     */
    private static String blankToNull(String value) {
        return StringUtils.isBlank(value) ? null : value.trim();
    }

    /**
     * Linux.do 客户端配置构建器。
     */
    public static final class Builder {

        /**
         * 站点基础地址
         */
        private String baseUrl;

        /**
         * 浏览器 Cookie
         */
        private String cookie;

        /**
         * User-Agent
         */
        private String userAgent;

        /**
         * Discourse User API Key
         */
        private String userApiKey;

        /**
         * Discourse User API Client Id
         */
        private String userApiClientId;

        /**
         * 站点 Api-Key
         */
        private String apiKey;

        /**
         * 站点 Api-Username
         */
        private String apiUsername;

        /**
         * 代理主机
         */
        private String proxyHost;

        /**
         * 代理端口
         */
        private int proxyPort;

        /**
         * 连接超时（毫秒）
         */
        private long connectTimeoutMillis = DEFAULT_CONNECT_TIMEOUT_MILLIS;

        /**
         * 读取超时（毫秒）
         */
        private long readTimeoutMillis = DEFAULT_READ_TIMEOUT_MILLIS;

        /**
         * 额外请求头
         */
        private Map<String, String> headers = new LinkedHashMap<>();

        /**
         * 设置站点基础地址。
         *
         * @param baseUrl 如 {@code https://linux.do}
         * @return 当前构建器
         */
        public Builder baseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
            return this;
        }

        /**
         * 设置浏览器 Cookie 字符串。
         *
         * @param cookie 请求 Cookie（不是 Set-Cookie）
         * @return 当前构建器
         */
        public Builder cookie(String cookie) {
            this.cookie = cookie;
            return this;
        }

        /**
         * 设置 User-Agent（建议与携带 Cookie 的浏览器一致）。
         *
         * @param userAgent User-Agent
         * @return 当前构建器
         */
        public Builder userAgent(String userAgent) {
            this.userAgent = userAgent;
            return this;
        }

        /**
         * 设置 Discourse User API Key。
         *
         * @param userApiKey User-Api-Key
         * @return 当前构建器
         */
        public Builder userApiKey(String userApiKey) {
            this.userApiKey = userApiKey;
            return this;
        }

        /**
         * 设置 Discourse User API Client Id。
         *
         * @param userApiClientId User-Api-Client-Id
         * @return 当前构建器
         */
        public Builder userApiClientId(String userApiClientId) {
            this.userApiClientId = userApiClientId;
            return this;
        }

        /**
         * 设置站点 Api-Key。
         *
         * @param apiKey Api-Key
         * @return 当前构建器
         */
        public Builder apiKey(String apiKey) {
            this.apiKey = apiKey;
            return this;
        }

        /**
         * 设置站点 Api-Username。
         *
         * @param apiUsername Api-Username
         * @return 当前构建器
         */
        public Builder apiUsername(String apiUsername) {
            this.apiUsername = apiUsername;
            return this;
        }

        /**
         * 设置 HTTP 代理。
         *
         * @param host 代理主机
         * @param port 代理端口
         * @return 当前构建器
         */
        public Builder proxy(String host, int port) {
            this.proxyHost = host;
            this.proxyPort = port;
            return this;
        }

        /**
         * 设置连接超时（毫秒）。
         *
         * @param connectTimeoutMillis 连接超时
         * @return 当前构建器
         */
        public Builder connectTimeoutMillis(long connectTimeoutMillis) {
            this.connectTimeoutMillis = connectTimeoutMillis;
            return this;
        }

        /**
         * 设置读取超时（毫秒）。
         *
         * @param readTimeoutMillis 读取超时
         * @return 当前构建器
         */
        public Builder readTimeoutMillis(long readTimeoutMillis) {
            this.readTimeoutMillis = readTimeoutMillis;
            return this;
        }

        /**
         * 追加一个额外请求头。
         *
         * @param name  头名称
         * @param value 头值
         * @return 当前构建器
         */
        public Builder header(String name, String value) {
            if (StringUtils.isNotBlank(name) && value != null) {
                this.headers.put(name, value);
            }
            return this;
        }

        /**
         * 批量追加额外请求头。
         *
         * @param headers 请求头
         * @return 当前构建器
         */
        public Builder headers(Map<String, String> headers) {
            if (headers != null) {
                headers.forEach(this::header);
            }
            return this;
        }

        /**
         * 构建不可变配置。
         *
         * @return 客户端配置
         */
        public LinuxDoClientSetting build() {
            return new LinuxDoClientSetting(baseUrl, cookie, userAgent, userApiKey, userApiClientId,
                    apiKey, apiUsername, proxyHost, proxyPort, connectTimeoutMillis, readTimeoutMillis, headers);
        }
    }
}
