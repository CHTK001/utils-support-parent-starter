package com.chua.datalake.support.collector;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * HTTP 主动采集器：周期 GET（或 POST）url，把响应体按 JSON 数组/对象/文本归一成行。
 *
 * <p>与脚本采集器的区别：本实现是声明式拉取（url/method/headers/body 写配置），
 * 不需要脚本文件；需要复杂拼装时仍走脚本采集器。</p>
 *
 * <p>响应归一：JSON 数组 → 每元素一行；JSON 对象 → 一行；像 JSON 的文本按上两条；
 * 其余文本 → {@code {"value": 原文}}。非 2xx 按失败计数（fetch 抛异常）。</p>
 *
 * <pre>{@code
 * {"type":"http-active","kind":"active","sources":["orders-api"],"config":{
 *   "url":"https://example.com/api/orders","method":"GET","timeout":5000}}
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("http-active")
public class HttpActiveCollector extends AbstractPollingCollector {

    /**
     * 协议名。
     */
    public static final String PROTOCOL = "HTTP-ACTIVE";

    private volatile String url;

    private volatile String method = "GET";

    private volatile String body;

    private volatile Map<String, String> headers = Map.of();

    private volatile int timeoutMillis = 5_000;

    private volatile HttpClient httpClient;

    /**
     * 无参构造（SPI 反射实例化用）。
     */
    public HttpActiveCollector() {
    }

    @Override
    public String protocol() {
        return PROTOCOL;
    }

    @Override
    public int defaultPort() {
        return 0;
    }

    @Override
    void validateConfig() {
        if (blank(url)) {
            throw new IllegalStateException("HTTP 主动采集器缺少 url 配置");
        }
    }

    @Override
    void applyConfig(Map<String, Object> config) {
        String text = textOf(config, "url");
        if (text != null) {
            url = text;
        }
        text = textOf(config, "method");
        if (text != null) {
            method = text.trim().toUpperCase(Locale.ROOT);
        }
        if (config.containsKey("body") && config.get("body") != null) {
            body = String.valueOf(config.get("body"));
        }
        Object headersValue = config.get("headers");
        if (headersValue instanceof Map<?, ?> map && !map.isEmpty()) {
            Map<String, String> parsed = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                parsed.put(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
            }
            headers = parsed;
        }
        Integer timeout = intOf(config, "timeout");
        if (timeout == null) {
            timeout = intOf(config, "timeoutMillis");
        }
        if (timeout != null && timeout > 0) {
            timeoutMillis = timeout;
        }
    }

    @Override
    Map<String, Object> extraStatus() {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("url", url);
        extra.put("method", method);
        return extra;
    }

    @Override
    void onStopped() {
        httpClient = null;
    }

    @Override
    List<Map<String, Object>> fetch(Map<String, Object> context) throws Exception {
        HttpClient client = httpClient;
        if (client == null) {
            client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofMillis(Math.max(1_000, timeoutMillis)))
                    .build();
            httpClient = client;
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(Math.max(1_000, timeoutMillis)));
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            builder.header(entry.getKey(), entry.getValue());
        }
        if ("POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method)) {
            String payload = body == null ? "" : body;
            if ("POST".equalsIgnoreCase(method)) {
                builder.POST(HttpRequest.BodyPublishers.ofString(payload));
            } else {
                builder.PUT(HttpRequest.BodyPublishers.ofString(payload));
            }
        } else {
            builder.GET();
        }
        HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            throw new IllegalStateException("HTTP 请求失败: status=" + status + ", url=" + url);
        }
        return toRows(response.body());
    }

    /**
     * 响应体归一行列表。
     *
     * @param text 响应体
     * @return 行列表
     */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> toRows(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String trimmed = text.trim();
        if (trimmed.startsWith("[")) {
            try {
                List<Map<String, Object>> rows = (List<Map<String, Object>>) (List<?>) Json.fromJsonToList(trimmed, Map.class);
                if (rows != null && !rows.isEmpty()) {
                    List<Map<String, Object>> result = new ArrayList<>(rows.size());
                    for (Map<String, Object> row : rows) {
                        result.add(row == null ? Map.of() : new LinkedHashMap<>(row));
                    }
                    return result;
                }
            } catch (Throwable ignored) {
                // 按文本处理
            }
        }
        if (trimmed.startsWith("{")) {
            try {
                Map<String, Object> map = (Map<String, Object>) Json.fromJson(trimmed, Map.class);
                if (map != null) {
                    return List.of(new LinkedHashMap<>(map));
                }
            } catch (Throwable ignored) {
                // 按文本处理
            }
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("value", text);
        return List.of(row);
    }

    /**
     * 集合转字符串表（保留给后续扩展用）。
     *
     * @param value 原值
     * @return 字符串表；不可用返回空表
     */
    static Map<String, String> stringTable(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, String> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
            }
            return result;
        }
        if (value instanceof Collection<?> collection) {
            Map<String, String> result = new LinkedHashMap<>();
            int index = 0;
            for (Object item : collection) {
                result.put("r" + index++, String.valueOf(item));
            }
            return result;
        }
        return Map.of();
    }
}
