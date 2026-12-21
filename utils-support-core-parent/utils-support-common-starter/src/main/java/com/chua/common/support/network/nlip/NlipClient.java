package com.chua.common.support.network.nlip;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.network.client.Client;
import com.chua.common.support.network.client.ClientResponse;
import com.chua.common.support.network.client.HttpClientFactory;
import com.chua.common.support.utils.StringUtils;
import lombok.extern.slf4j.Slf4j;

/**
 * NLIP（ECMA-430）客户端：把 {@link NlipMessage} 以 HTTP POST 发到对端 NLIP 端点，取回同构报文。
 *
 * <p>协议绑定为 ECMA-431（HTTP transport）：{@code POST <base>} 的请求体与响应体都是
 * 一个完整 NLIP 报文（JSON），非 2xx 表示对端拒绝并通常带一段可读正文。</p>
 *
 * <p><b>会话语义</b>：NLIP 的 HTTP 绑定本身无状态，会话靠报文里的一段「会话令牌」子报文
 * （{@code format=token}、{@code subformat=conversation}）续接。客户端会记住响应里出现的
 * 会话令牌，并在后续请求的报文未自带令牌时自动补上——与参考实现
 * {@code check_for_conversation} 一致。</p>
 *
 * <h2>用法</h2>
 * <pre>{@code
 * // 完整端点（含 /nlip）
 * try (NlipClient client = NlipClient.create("http://127.0.0.1:8000/nlip")) {
 *     NlipMessage reply = client.send(NlipMessage.createText("你好"));
 *     System.out.println(reply.extractText(null));
 * }
 *
 * // 主机 + 端口，自动拼成 http://host:port/nlip
 * NlipClient client = NlipClient.create("127.0.0.1", 8000);
 * }</pre>
 *
 * <p><b>资源</b>：HTTP 执行器是全局共享实例，本客户端不持有连接池，
 * {@link #close()} 不做任何释放动作（不关闭共享执行器，避免影响其它调用方）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public class NlipClient implements Client {

    /**
     * 默认 NLIP 端点路径（参考实现的挂载点）。
     */
    public static final String DEFAULT_PATH = "/nlip";

    /**
     * 默认连接超时（毫秒）。
     */
    private static final long DEFAULT_CONNECT_TIMEOUT = 10000L;

    /**
     * 默认读取超时（毫秒）。参考实现用 120 秒，适配大模型这类慢响应。
     */
    private static final long DEFAULT_READ_TIMEOUT = 120000L;

    /**
     * 异常信息里保留的响应正文最大长度。
     */
    private static final int MAX_ERROR_BODY = 512;

    /**
     * 完整端点 URL（已含路径）。
     */
    private final String endpoint;

    /**
     * 连接超时（毫秒）。
     */
    private final long connectTimeout;

    /**
     * 读取超时（毫秒）。
     */
    private final long readTimeout;

    /**
     * 记住的会话令牌，未建立会话时为 null。
     */
    private volatile String conversationToken;

    /**
     * 构造客户端。
     *
     * @param builder 构建器
     */
    private NlipClient(Builder builder) {
        this.endpoint = builder.endpoint;
        this.connectTimeout = builder.connectTimeout;
        this.readTimeout = builder.readTimeout;
        this.conversationToken = builder.conversationToken;
    }

    /**
     * 创建构建器。
     *
     * @return 构建器
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * 按完整端点创建客户端（URL 应包含 {@code /nlip} 之类的路径）。
     *
     * @param url 完整端点，如 {@code http://127.0.0.1:8000/nlip}
     * @return 客户端
     */
    public static NlipClient create(String url) {
        return builder().url(url).build();
    }

    /**
     * 按主机与端口创建客户端，端点拼为 {@code http://<host>:<port>/nlip}。
     *
     * @param host 主机名或 IP
     * @param port 端口
     * @return 客户端
     */
    public static NlipClient create(String host, int port) {
        return builder().host(host, port).build();
    }

    /**
     * 发送报文并返回对端报文。
     *
     * <p>发送前若本地已记住会话令牌、而报文未自带，则自动补上一段会话令牌子报文。</p>
     *
     * @param message 待发送报文，不允许为 null
     * @return 对端返回报文
     * @throws NlipException 非 2xx、响应为空或响应无法解析为 NLIP 报文
     */
    public NlipMessage send(NlipMessage message) {
        if (null == message) {
            throw new NlipException("NLIP 报文不能为空");
        }
        fillConversation(message);
        String payload = message.toJson();
        if (log.isDebugEnabled()) {
            log.debug("NLIP 请求 {} -> {}", endpoint, payload);
        }
        ClientResponse response;
        try {
            response = HttpClientFactory.of(endpoint)
                    .json()
                    .header("Accept", "application/json")
                    .connectTimeout(connectTimeout)
                    .readTimeout(readTimeout)
                    .body(payload)
                    .post();
        } catch (RuntimeException e) {
            throw new NlipException("NLIP 请求失败: " + endpoint + " — " + e.getMessage(), e);
        }
        if (null == response) {
            throw new NlipException("NLIP 请求失败: " + endpoint + " 无响应");
        }
        String body = response.getBodyString();
        if (!response.isSuccess()) {
            throw new NlipException("NLIP 服务端返回 " + response.getStatusCode()
                    + " " + response.getMessage() + ": " + abbreviate(body),
                    response.getStatusCode(), body);
        }
        if (StringUtils.isBlank(body)) {
            throw new NlipException("NLIP 响应为空: " + endpoint, response.getStatusCode(), body);
        }
        NlipMessage reply;
        try {
            reply = Json.fromJson(body, NlipMessage.class);
        } catch (RuntimeException e) {
            throw new NlipException("NLIP 响应无法解析为报文: " + abbreviate(body), e);
        }
        if (null == reply) {
            throw new NlipException("NLIP 响应无法解析为报文: " + abbreviate(body));
        }
        rememberConversation(reply);
        return reply;
    }

    /**
     * 发送文本并返回对端响应的文本（多段文本以空格拼接）。
     *
     * @param text 文本内容
     * @return 对端文本；对端未返回文本时返回 null
     */
    public String sendText(String text) {
        return send(NlipMessage.createText(text)).extractText(null);
    }

    /**
     * 当前记住的会话令牌。
     *
     * @return 会话令牌，未建立会话时为 null
     */
    public String getConversationToken() {
        return conversationToken;
    }

    /**
     * 手动设置会话令牌（对端要求在首个请求带令牌时使用）。
     *
     * @param conversationToken 会话令牌，null 表示清除
     * @return 当前实例，支持链式调用
     */
    public NlipClient setConversationToken(String conversationToken) {
        this.conversationToken = conversationToken;
        return this;
    }

    /**
     * 清除记住的会话令牌，下一次发送将开启新会话。
     *
     * @return 当前实例，支持链式调用
     */
    public NlipClient resetConversation() {
        this.conversationToken = null;
        return this;
    }

    /**
     * 端点 URL。
     *
     * @return 完整端点
     */
    public String getEndpoint() {
        return endpoint;
    }

    /**
     * 无自有资源：HTTP 执行器由 {@link HttpClientFactory} 全局共享，
     * 因此关闭本客户端不会关闭共享执行器。
     */
    @Override
    public void close() {
        // 共享执行器不随单个客户端释放
    }

    /**
     * 报文缺少会话令牌时补上本地记住的令牌。
     *
     * @param message 报文
     */
    private void fillConversation(NlipMessage message) {
        String current = conversationToken;
        if (null == current || current.isEmpty()) {
            return;
        }
        if (null != message.extractConversationToken()) {
            return;
        }
        message.addConversationToken(current);
    }

    /**
     * 记住响应中的会话令牌。
     *
     * @param reply 对端报文
     */
    private void rememberConversation(NlipMessage reply) {
        String token = reply.extractConversationToken();
        if (null == token || token.isEmpty()) {
            return;
        }
        if (!token.equals(conversationToken)) {
            log.debug("NLIP 会话令牌更新: {}", token);
        }
        this.conversationToken = token;
    }

    /**
     * 截断过长的响应正文，避免异常信息失控。
     *
     * @param body 正文
     * @return 截断后的正文
     */
    private static String abbreviate(String body) {
        if (null == body) {
            return "";
        }
        String text = body.trim();
        return text.length() <= MAX_ERROR_BODY ? text : text.substring(0, MAX_ERROR_BODY) + "...";
    }

    /**
     * NLIP 客户端构建器。
     */
    public static class Builder {

        /**
         * 完整端点 URL。
         */
        private String endpoint;

        /**
         * 连接超时（毫秒）。
         */
        private long connectTimeout = DEFAULT_CONNECT_TIMEOUT;

        /**
         * 读取超时（毫秒）。
         */
        private long readTimeout = DEFAULT_READ_TIMEOUT;

        /**
         * 预置会话令牌。
         */
        private String conversationToken;

        /**
         * 设置完整端点 URL。
         *
         * @param url 完整端点，如 {@code http://127.0.0.1:8000/nlip}
         * @return 当前构建器
         */
        public Builder url(String url) {
            this.endpoint = url;
            return this;
        }

        /**
         * 按主机与端口设置端点，拼为 {@code http://<host>:<port>/nlip}。
         *
         * @param host 主机名或 IP
         * @param port 端口
         * @return 当前构建器
         */
        public Builder host(String host, int port) {
            this.endpoint = "http://" + host + ":" + port + DEFAULT_PATH;
            return this;
        }

        /**
         * 按主机、端口与自定义路径设置端点。
         *
         * @param host 主机名或 IP
         * @param port 端口
         * @param path 路径，null 时用 {@code /nlip}
         * @return 当前构建器
         */
        public Builder host(String host, int port, String path) {
            String actual = StringUtils.isBlank(path) ? DEFAULT_PATH : path;
            this.endpoint = "http://" + host + ":" + port + (actual.startsWith("/") ? actual : "/" + actual);
            return this;
        }

        /**
         * 设置连接超时。
         *
         * @param timeoutMillis 毫秒
         * @return 当前构建器
         */
        public Builder connectTimeout(long timeoutMillis) {
            this.connectTimeout = timeoutMillis;
            return this;
        }

        /**
         * 设置读取超时。
         *
         * @param timeoutMillis 毫秒
         * @return 当前构建器
         */
        public Builder readTimeout(long timeoutMillis) {
            this.readTimeout = timeoutMillis;
            return this;
        }

        /**
         * 预置会话令牌（首请求即带令牌）。
         *
         * @param conversationToken 会话令牌
         * @return 当前构建器
         */
        public Builder conversationToken(String conversationToken) {
            this.conversationToken = conversationToken;
            return this;
        }

        /**
         * 构建客户端。
         *
         * @return 客户端
         * @throws IllegalArgumentException 端点为空或非法
         */
        public NlipClient build() {
            if (StringUtils.isBlank(endpoint)) {
                throw new IllegalArgumentException("NLIP 端点不能为空，请调用 url(...) 或 host(host, port)");
            }
            String trimmed = endpoint.trim();
            if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
                throw new IllegalArgumentException("NLIP 端点必须以 http:// 或 https:// 开头: " + trimmed);
            }
            this.endpoint = trimmed;
            return new NlipClient(this);
        }
    }
}
