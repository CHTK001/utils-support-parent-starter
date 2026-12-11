package com.chua.questdb.support.client;

import com.chua.common.support.utils.StringUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

/**
 * QuestDB HTTP 客户端：经 {@code /exec?query=} 执行 SQL 并解析 JSON。
 *
 * <p>QuestDB 的查询通道就是 HTTP REST（默认 9000 端口），官方推荐用它做 SQL 查询；
 * 写入走 ILP（见 {@link QuestdbWriter}），两者共用同一份主机地址与鉴权。</p>
 *
 * <p>本类是 {@code QuestdbEngine} 与 {@code QuestdbSeriesEngine} 的公共底座：
 * 地址归一化、鉴权头、JSON 解析、缺失表容错只此一份，避免两处实现漂移。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class QuestdbHttpClient implements AutoCloseable {

    /**
     * 默认 HTTP 端口
     */
    private static final int DEFAULT_HTTP_PORT = 9000;

    /**
     * 判定「表不存在」的错误片段：按无数据处理而不是后端故障
     */
    private static final String TABLE_NOT_EXIST = "does not exist";

    /**
     * 请求超时
     */
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

    /**
     * 连接超时
     */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    /**
     * 基础地址（已归一化，无末尾斜杠）；未配置时为 null
     */
    private final String baseUrl;

    /**
     * 鉴权头值，未配置鉴权时为 null
     */
    private final String authHeader;

    /**
     * JDK HTTP 客户端
     */
    private final HttpClient httpClient;

    /**
     * JSON 解析器（线程安全，只读）
     */
    private final ObjectMapper objectMapper;

    /**
     * 构造客户端。
     *
     * @param url      QuestDB HTTP 地址，如 {@code http://127.0.0.1:9000}；可省略协议
     * @param token    HTTP 鉴权 token（优先于账号密码）
     * @param username 用户名
     * @param password 密码
     */
    public QuestdbHttpClient(String url, String token, String username, String password) {
        this.baseUrl = normalizeBaseUrl(url);
        this.authHeader = buildAuthHeader(emptyToNull(token), emptyToNull(username),
                emptyToNull(password));
        this.httpClient = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
        this.objectMapper = new ObjectMapper();
    }

    /**
     * 是否已配置可用地址。
     *
     * @return 已配置返回 true
     */
    public boolean isConfigured() {
        return baseUrl != null;
    }

    /**
     * 基础地址。
     *
     * @return 归一化后的地址，未配置时 null
     */
    public String baseUrl() {
        return baseUrl;
    }

    /**
     * 取 ILP 写入需要的 {@code host:port}（与 HTTP 同主机同端口）。
     *
     * @return host:port，无法解析时 null
     */
    public String address() {
        return toAddress(baseUrl);
    }

    /**
     * 执行 SQL 并解析 JSON。
     *
     * @param sql                  SQL 语句（标识符由调用方校验，值应走字面量或参数化契约）
     * @param tolerantMissingTable 表不存在时返回 null 而不是抛异常
     * @return 响应根节点；{@code tolerantMissingTable} 且表不存在时 null
     * @throws IllegalStateException 网络失败或后端返回错误
     */
    public JsonNode exec(String sql, boolean tolerantMissingTable) {
        if (baseUrl == null) {
            throw new IllegalStateException("QuestDB 未配置 HTTP 地址");
        }
        String uri = baseUrl + "/exec?query=" + URLEncoder.encode(sql, StandardCharsets.UTF_8)
                .replace("+", "%20");
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(uri))
                .timeout(REQUEST_TIMEOUT)
                .GET();
        if (authHeader != null) {
            builder.header("Authorization", authHeader);
        }
        try {
            HttpResponse<String> response = httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode root = parseJson(response.body());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                if (root != null && root.hasNonNull("error")) {
                    String error = root.get("error").asText();
                    if (tolerantMissingTable && error.contains(TABLE_NOT_EXIST)) {
                        return null;
                    }
                    throw new IllegalStateException("QuestDB 查询错误: " + error);
                }
                return root;
            }
            String error = root != null && root.hasNonNull("error")
                    ? root.get("error").asText()
                    : "HTTP " + response.statusCode();
            if (tolerantMissingTable && error.contains(TABLE_NOT_EXIST)) {
                return null;
            }
            throw new IllegalStateException("QuestDB 查询失败(HTTP " + response.statusCode() + "): " + error);
        } catch (IOException e) {
            throw new IllegalStateException("QuestDB 请求失败: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("QuestDB 请求被中断: " + e.getMessage(), e);
        }
    }

    /**
     * 把毫秒时间戳格式化为 QuestDB 可解析的 ISO-8601 字符串。
     *
     * @param millis 毫秒时间戳
     * @return ISO-8601 UTC 字符串
     */
    public static String toIso(long millis) {
        return Instant.ofEpochMilli(millis).toString();
    }

    /**
     * 归一化基础地址：补默认 scheme、去除末尾斜杠。
     *
     * @param url 原始地址
     * @return 归一化地址，为空时 null
     */
    public static String normalizeBaseUrl(String url) {
        if (StringUtils.isBlank(url)) {
            return null;
        }
        String normalized = url.trim();
        if (!normalized.startsWith("http://") && !normalized.startsWith("https://")) {
            normalized = "http://" + normalized;
        }
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    /**
     * 解析 JSON 文本，空响应返回 null。
     */
    private JsonNode parseJson(String body) throws IOException {
        if (StringUtils.isEmpty(body)) {
            return null;
        }
        return objectMapper.readTree(body);
    }

    /**
     * 从基础地址解析出 {@code host:port}。
     */
    private static String toAddress(String url) {
        if (url == null) {
            return null;
        }
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            if (StringUtils.isEmpty(host)) {
                return null;
            }
            int port = uri.getPort() > 0 ? uri.getPort() : DEFAULT_HTTP_PORT;
            return host + ":" + port;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 构造鉴权头：token 用 Bearer，否则用 Basic，都未配置返回 null。
     */
    private static String buildAuthHeader(String token, String username, String password) {
        if (token != null) {
            return "Bearer " + token;
        }
        if (username != null) {
            String raw = username + ":" + (password == null ? "" : password);
            return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
        }
        return null;
    }

    /**
     * 空串转 null。
     */
    private static String emptyToNull(String value) {
        return StringUtils.isEmpty(value) ? null : value;
    }

    /**
     * 关闭底层 HTTP 客户端。
     */
    @Override
    public void close() {
        try {
            httpClient.close();
        } catch (RuntimeException ignored) {
            // 关闭失败无需处理：连接已废弃
        }
    }
}