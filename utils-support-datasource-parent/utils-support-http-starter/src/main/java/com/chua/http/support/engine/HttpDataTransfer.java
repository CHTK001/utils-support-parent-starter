package com.chua.http.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.network.client.ClientRequest;
import com.chua.common.support.network.client.ClientResponse;
import com.chua.common.support.network.client.HttpClient;
import com.chua.common.support.network.client.HttpClientFactory;
import com.chua.common.support.network.http.HttpMethod;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * HTTP 传输层：只负责把请求发出去、把响应原样带回，不解析业务字段、不做实体映射。
 *
 * <p>底层走 {@code utils-support-common-starter} 的 {@link HttpClient} 门面（内部按
 * {@code HttpClientExecutor} SPI 选执行器：jdk / okhttp / httpclient5 / httpclient4），
 * 本层不直接依赖 {@code java.net.http}，也不自建连接池。</p>
 *
 * <p>线缆协议（自研 SQL-over-HTTP）：</p>
 * <pre>
 * POST {baseUrl}/query    {"sql":"...","params":[...],"kind":"QUERY"}
 * POST {baseUrl}/execute  {"sql":"...","params":[...],"kind":"UPDATE"}
 * POST {baseUrl}/batch    {"sql":"...","batchParams":[[...],[...]],"kind":"BATCH"}
 * GET  {baseUrl}/meta     元数据（可选）
 * </pre>
 * <p>响应统一信封：`{columns,rows,total,affectedRows,error}`，由 {@link HttpDataParser} 解析，
 * 本层只透传状态码与正文。查询可有限重试，写请求默认不盲重试。</p>
 */
public final class HttpDataTransfer implements AutoCloseable {

    private final String baseUrl;
    private final String username;
    private final String password;
    private final int timeoutMs;
    private final HttpClient client;
    private volatile boolean closed;

    /**
     * 构造传输层。
     *
     * @param parsed 已解析的数据源参数
     */
    public HttpDataTransfer(HttpDataParamterParser.ParsedDataSource parsed) {
        Objects.requireNonNull(parsed, "parsed 不能为 null");
        this.baseUrl = parsed.baseUrl().replaceAll("/+$", "");
        this.username = parsed.username();
        this.password = parsed.password();
        this.timeoutMs = Math.max(1000, parsed.timeoutMs());
        // common-starter 门面：SPI 自动选执行器（本模块只依赖 common-starter，实际命中 jdk 执行器）。
        // 该实例是全局单例，交给宿主复用，不在本层 close（关掉会波及同进程其它调用方）。
        this.client = HttpClientFactory.getClient();
    }

    /**
     * 原始响应（状态码 + 正文），未解析。
     *
     * @param status HTTP 状态码
     * @param body 响应正文（可空串）
     */
    public record RawResponse(int status, String body) {
    }

    /**
     * 发送查询请求并返回原始响应。
     */
    public RawResponse query(String sql, List<Object> wireParams) {
        return send("/query", sql, wireParams, "QUERY", true);
    }

    /**
     * 发送更新请求并返回原始响应（不盲重试）。
     */
    public RawResponse execute(String sql, List<Object> wireParams) {
        return send("/execute", sql, wireParams, "UPDATE", false);
    }

    /**
     * 发送批量请求并返回原始响应（不盲重试）。
     */
    public RawResponse batch(String sql, List<List<Object>> batchWireParams) {
        ensureOpen();
        Map<String, Object> payload = Wraps.linkedMap();
        payload.put("sql", sql);
        payload.put("kind", "BATCH");
        payload.put("batchParams", batchWireParams);
        return post("/batch", payload, false);
    }

    /**
     * 拉取元数据原始响应（协议可选端点，无实现时由上层声明不支持）。
     */
    public RawResponse meta() {
        ensureOpen();
        return get("/meta", true);
    }

    private RawResponse send(String path, String sql, List<Object> wireParams, String kind, boolean retryable) {
        ensureOpen();
        Map<String, Object> payload = Wraps.linkedMap();
        payload.put("sql", sql);
        payload.put("kind", kind);
        payload.put("params", wireParams == null ? List.of() : wireParams);
        return post(path, payload, retryable);
    }

    private RawResponse post(String path, Map<String, Object> payload, boolean retryable) {
        String body = Json.toJson(payload);
        int attempts = retryable ? 2 : 1;
        RuntimeException last = null;
        for (int i = 0; i < attempts; i++) {
            try {
                ClientRequest request = ClientRequest.of(baseUrl + path, HttpMethod.POST);
                request.header("Content-Type", "application/json;charset=UTF-8");
                request.header("Accept", "application/json");
                request.setBody(body);
                applyOptions(request);
                applyAuth(request);
                return toRaw(client.execute(request));
            } catch (Exception e) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new IllegalStateException("HTTP 查询被中断: " + path, e);
                }
                last = e instanceof IllegalStateException ise ? ise : new IllegalStateException("HTTP 请求失败: " + path + " -> " + e.getMessage(), e);
                if (i + 1 >= attempts) {
                    throw last;
                }
            }
        }
        throw last == null ? new IllegalStateException("HTTP 请求失败: " + path) : last;
    }

    private RawResponse get(String path, boolean retryable) {
        ensureOpen();
        int attempts = retryable ? 2 : 1;
        RuntimeException last = null;
        for (int i = 0; i < attempts; i++) {
            try {
                ClientRequest request = ClientRequest.of(baseUrl + path, HttpMethod.GET);
                request.header("Accept", "application/json");
                applyOptions(request);
                applyAuth(request);
                return toRaw(client.execute(request));
            } catch (Exception e) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new IllegalStateException("HTTP 查询被中断: " + path, e);
                }
                last = e instanceof IllegalStateException ise ? ise : new IllegalStateException("HTTP 请求失败: " + path + " -> " + e.getMessage(), e);
                if (i + 1 >= attempts) {
                    throw last;
                }
            }
        }
        throw last == null ? new IllegalStateException("HTTP 请求失败: " + path) : last;
    }

    /**
     * 把 common-starter 的响应对象收敛成本层的「原始响应」。
     *
     * <p>非 2xx 也会返回（由 {@link HttpDataParser} 带状态码报错），
     * 只有传输层异常（连接失败/超时）才会抛异常并进入重试判断。</p>
     */
    private static RawResponse toRaw(ClientResponse response) {
        String body = response == null ? null : response.getBodyString();
        int status = response == null ? 0 : response.getStatusCode();
        return new RawResponse(status, body == null ? "" : body);
    }

    /** 超时与重试口径：重试由本层显式控制，门面层必须关掉自己的重试，避免双重重试。 */
    private void applyOptions(ClientRequest request) {
        request.setConnectTimeout(timeoutMs);
        request.setReadTimeout(timeoutMs);
        request.setMaxRetries(0);
    }

    private void applyAuth(ClientRequest request) {
        if (username != null && !username.isBlank()) {
            request.header("x-oauth-token", username);
        }
        if (password != null && !password.isBlank()) {
            request.header("Authorization", "Bearer " + password);
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("HttpDataTransfer 已关闭");
        }
    }

    @Override
    public void close() {
        closed = true;
    }
}
