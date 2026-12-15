package com.chua.http.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.json.Json;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * HTTP 传输层：只负责把请求发出去、把响应原样带回，不解析业务字段、不做实体映射。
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
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(timeoutMs))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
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
        String body = Json.stringify(payload);
        int attempts = retryable ? 2 : 1;
        RuntimeException last = null;
        for (int i = 0; i < attempts; i++) {
            try {
                HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl + path))
                        .timeout(Duration.ofMillis(timeoutMs))
                        .header("Content-Type", "application/json;charset=UTF-8")
                        .header("Accept", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
                applyAuth(b);
                HttpResponse<String> resp = client.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                return new RawResponse(resp.statusCode(), resp.body() == null ? "" : resp.body());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("HTTP 查询被中断: " + path, e);
            } catch (Exception e) {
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
                HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl + path))
                        .timeout(Duration.ofMillis(timeoutMs))
                        .header("Accept", "application/json")
                        .GET();
                applyAuth(b);
                HttpResponse<String> resp = client.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                return new RawResponse(resp.statusCode(), resp.body() == null ? "" : resp.body());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("HTTP 查询被中断: " + path, e);
            } catch (Exception e) {
                last = e instanceof IllegalStateException ise ? ise : new IllegalStateException("HTTP 请求失败: " + path + " -> " + e.getMessage(), e);
                if (i + 1 >= attempts) {
                    throw last;
                }
            }
        }
        throw last == null ? new IllegalStateException("HTTP 请求失败: " + path) : last;
    }

    private void applyAuth(HttpRequest.Builder b) {
        if (username != null && !username.isBlank()) {
            b.header("x-oauth-token", username);
        }
        if (password != null && !password.isBlank()) {
            b.header("Authorization", "Bearer " + password);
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
