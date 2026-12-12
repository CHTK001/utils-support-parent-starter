package com.chua.common.support.network.server.impl;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.http.HttpHeader;
import com.chua.common.support.network.http.HttpMethod;
import com.chua.common.support.network.server.request.ServerRequest;
import com.sun.net.httpserver.HttpExchange;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.chua.common.support.network.server.request.FormFile;
import com.chua.common.support.network.server.request.MultipartParser;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.utils.StringUtils;

/**
 * 基于 JDK {@link HttpExchange} 的 {@link ServerRequest} 实现。
 *
 * @author CH
 * @since 2026/07/16
 */
public class HttpServerRequest implements ServerRequest {

    /**
     * Exchange
     */
    private final HttpExchange exchange;
    /**
     * 最大值请求尺寸
     */
    private final long maxRequestSize;
    /**
     * 默认字符集
     */
    private final Charset defaultCharset;
    /**
     * Cached请求体
     */
    private byte[] cachedBody;
    /**
     * attributes
     */
    private final Map<String, Object> attributes = new ConcurrentHashMap<>();
    /**
     * 缓存的请求方法(枚举解析结果,避免每次调用重复 valueOf)
     */
    private HttpMethod cachedMethod;
    /**
     * 缓存的请求头(懒构建,避免每次调用重建)
     */
    private HttpHeader cachedHeaders;
    /**
     * 表单字段缓存（不可变副本，null 表示未解析）
     */
    private Map<String, String> formDataCache;
    /**
     * 上传文件缓存（不可变列表，null 表示未读取）
     */
    private List<FormFile> filesCache;
    /**
     * 缓存的查询参数(懒解析,避免每次调用重复解析 query)
     */
    private Map<String, String> cachedParams;

    /**
     * 创建 HttpServerRequest 实例
     * @param exchange exchange
     * @param maxRequestSize 最大值请求大小，不允许为 null
     * @param charset 字符集，不允许为 null
     */
    public HttpServerRequest(HttpExchange exchange, long maxRequestSize, String charset) {
        this.exchange = exchange;
        this.maxRequestSize = maxRequestSize;
        this.defaultCharset = Charset.forName(charset);
    }

    /**
     * 获取Uri
     */
    @Override
    public String getUri() {
        return exchange.getRequestURI().toString();
    }

    /**
     * 获取Path
     */
    @Override
    public String getPath() {
        return exchange.getRequestURI().getPath();
    }

    /**
     * 获取Method
     */
    @Override
    public HttpMethod getMethod() {
        HttpMethod method = cachedMethod;
        if (method == null) {
            try {
                method = HttpMethod.valueOf(exchange.getRequestMethod().toUpperCase());
            } catch (IllegalArgumentException e) {
                method = HttpMethod.OPTIONS;
            }
            cachedMethod = method;
        }
        return method;
    }

    /**
     * 获取Header
     */
    @Override
    public String getHeader(String name) {
        return exchange.getRequestHeaders().getFirst(name);
    }

    /**
     * 获取Headers
     */
    @Override
    public HttpHeader getHeaders() {
        HttpHeader cached = cachedHeaders;
        if (cached == null) {
            HttpHeader fresh = HttpHeader.create();
            exchange.getRequestHeaders().forEach((k, v) -> fresh.add(k, String.join(",", v)));
            cachedHeaders = fresh;
            cached = fresh;
        }
        return cached;
    }

    /**
     * 获取Params
     */
    @Override
    public Map<String, String> getParams() {
        Map<String, String> params = cachedParams;
        if (params == null) {
            String query = exchange.getRequestURI().getQuery();
            if (StringUtils.isEmpty(query)) {
                params = Map.of();
            } else {
                Map<String, String> map = Wraps.linkedMap();
                for (String pair : query.split("&")) {
                    String[] kv = pair.split("=", 2);
                    if (kv.length > 0) {
                        map.put(decode(kv[0]), kv.length > 1 ? decode(kv[1]) : "");
                    }
                }
                params = map;
            }
            cachedParams = params;
        }
        return params;
    }

    /**
     * 获取Param
     */
    @Override
    public String getParam(String name) {
        return getParams().get(name);
    }

    /**
     * 获取ContentType
     */
    @Override
    public String getContentType() {
        return exchange.getRequestHeaders().getFirst("Content-Type");
    }

    /**
     * 获取Content获取长度
     */
    @Override
    public long getContentLength() {
        String len = exchange.getRequestHeaders().getFirst("Content-Length");
        if (len == null) {
            return -1;
        }
        try {
            return Long.parseLong(len);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * 获取Body
     */
    @Override
    public byte[] getBody() {
        if (cachedBody == null) {
            try (InputStream is = exchange.getRequestBody()) {
                cachedBody = is.readAllBytes();
                if (cachedBody.length > maxRequestSize) {
                    throw new IllegalArgumentException("请求体超过最大限制: " + maxRequestSize);
                }
            } catch (IOException e) {
                throw new IllegalStateException("读取请求体失败", e);
            }
        }
        return cachedBody;
    }

    /**
     * 获取BodyString
     */
    @Override
    public String getBodyString() {
        return new String(getBody(), resolveCharset());
    }

    /**
     * 获取InputStream
     */
    @Override
    public InputStream getInputStream() {
        return new java.io.ByteArrayInputStream(getBody());
    }

    /**
     * 获取RemoteAddress
     */
    @Override
    public String getRemoteAddress() {
        return exchange.getRemoteAddress().getHostString();
    }

    /**
     * 获取RemotePort
     */
    @Override
    public int getRemotePort() {
        return exchange.getRemoteAddress().getPort();
    }

    /**
     * 获取Attributes
     */
    @Override
    public Map<String, Object> getAttributes() {
        return attributes;
    }

    /**
     * 获取Attribute
     */
    @Override
    public Object getAttribute(String name) {
        return attributes.get(name);
    }

    /**
     * 设置Attribute
     */
    @Override
    public void setAttribute(String name, Object value) {
        attributes.put(name, value);
    }

    /**
     * 获取FormData
     */
    @Override
    public Map<String, String> getFormData() {
        Map<String, String> cached = formDataCache;
        if (cached != null) {
            return cached;
        }
        String ct = getContentType();
        Map<String, String> resolved;
        if (ct == null) {
            resolved = Collections.emptyMap();
        } else {
            String lower = ct.toLowerCase();
            if (lower.startsWith("application/x-www-form-urlencoded")) {
                String body = getBodyString();
                if (StringUtils.isEmpty(body)) {
                    resolved = Collections.emptyMap();
                } else {
                    Map<String, String> form = Wraps.linkedMap();
                    for (String pair : body.split("&")) {
                        String[] kv = pair.split("=", 2);
                        if (kv.length > 0) {
                            form.put(decode(kv[0]), kv.length > 1 ? decode(kv[1]) : "");
                        }
                    }
                    resolved = Map.copyOf(form);
                }
            } else if (lower.startsWith("multipart/form-data")) {
                MultipartParser parser = ServiceProvider.of(MultipartParser.class).getExtension("fileupload");
                resolved = parser == null ? Collections.emptyMap() : Map.copyOf(parser.parseFormFields(getBody(), ct));
            } else {
                resolved = Collections.emptyMap();
            }
        }
        formDataCache = resolved;
        return resolved;
    }

    /**
     * 获取Files
     */
    @Override
    public List<FormFile> getFiles() {
        List<FormFile> cached = filesCache;
        if (cached != null) {
            return cached;
        }
        String ct = getContentType();
        List<FormFile> resolved;
        if (ct == null || !ct.toLowerCase().startsWith("multipart/form-data")) {
            resolved = Collections.emptyList();
        } else {
            MultipartParser parser = ServiceProvider.of(MultipartParser.class).getExtension("fileupload");
            resolved = parser == null ? Collections.emptyList() : List.copyOf(parser.parse(getBody(), ct));
        }
        filesCache = resolved;
        return resolved;
    }

    /**
     * 解码 URL 查询参数片段。
     *
     * @param value 原始参数片段
     * @return 解码后的参数
     */
    private String decode(String value) {
        try {
            return URLDecoder.decode(value, defaultCharset);
        } catch (IllegalArgumentException e) {
            // 非法转义（如 ?size=50% 里 % 后面不是两位十六进制）不是致命输入错误，
            // 裸 % 在业务参数里合法（缩放百分比）。此前直接抛出，导致整个请求 500。
            return value;
        }
    }

    /**
     * 从 Content-Type 解析字符集，未声明时回退到服务器配置。
     *
     * @return 请求体字符集
     */
    private Charset resolveCharset() {
        String contentType = getContentType();
        if (contentType != null) {
            for (String part : contentType.split(";")) {
                String value = part.trim();
                if (value.regionMatches(true, 0, "charset=", 0, 8)) {
                    try {
                        return Charset.forName(value.substring(8).trim());
                    } catch (Exception ignored) {
                        return defaultCharset;
                    }
                }
            }
        }
        return defaultCharset;
    }
}
