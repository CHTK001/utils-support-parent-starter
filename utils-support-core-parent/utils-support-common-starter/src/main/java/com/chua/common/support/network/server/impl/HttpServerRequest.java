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
     * attributes（惰性创建：绝大多数请求不设属性，急切分配 ConcurrentHashMap 是
     * 每请求固定成本；首次写入才分配，与 NIO 实现同口径）
     */
    private Map<String, Object> attributes;
    /**
     * 缓存的请求 URI 字符串（exchange.getRequestURI() 本身不分配，但 toString/getPath
     * 每调用一次算一次；过滤器链每请求调用多次，惰性缓存后只算一次）
     */
    private String cachedUri;
    /**
     * 缓存的请求路径（同上）
     */
    private String cachedPath;
    /**
     * 缓存的 Content-Type（getFirst 每次走大小写不敏感的规范化查找；表单/文件链路每请求多次调用）
     */
    private String cachedContentType;
    private boolean contentTypeResolved;
    /**
     * 缓存的 Content-Length 解析结果（Long.MIN_VALUE 表示未解析；避免每次重复 getFirst + parseLong）
     */
    private long cachedContentLength = Long.MIN_VALUE;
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
     * 是否启用流式请求体（{@code ServerSetting#streamBody} 且体超过阈值）。
     *
     * <p>{@code com.sun.net.httpserver} 的 {@link HttpExchange#getRequestBody()} 本身就是
     * 从 socket 增量读取的流，因此「流式」在这里的含义是：<b>不调用 {@link #getBody()}
     * 整块物化</b>，直接把该流交给 handler，并追踪是否读完（决定连接能否复用）。</p>
     */
    private boolean streamed;
    /**
     * 流式体的消费追踪流（仅在 {@link #streamed} 时创建）。
     */
    private TrackingInputStream bodyStream;
    /**
     * 流式读取的累计字节数（用于 {@code maxRequestSize} 上限校验）。
     */
    private long streamedBytes;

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
        String uri = cachedUri;
        if (uri == null) {
            uri = exchange.getRequestURI().toString();
            cachedUri = uri;
        }
        return uri;
    }

    /**
     * 获取Path
     */
    @Override
    public String getPath() {
        String path = cachedPath;
        if (path == null) {
            path = exchange.getRequestURI().getPath();
            cachedPath = path;
        }
        return path;
    }

    /**
     * 获取Method
     */
    @Override
    public HttpMethod getMethod() {
        HttpMethod method = cachedMethod;
        if (method == null) {
            String raw = exchange.getRequestMethod();
            // 标准方法名全部大写：先做零分配 ASCII 大小写不敏感匹配命中快速路径，
            // 避免每次 toUpperCase() 分配 + Enum.valueOf 哈希查找（与 NIO 口径一致）
            method = matchStandardMethod(raw);
            if (method == null) {
                try {
                    method = HttpMethod.valueOf(raw.toUpperCase());
                } catch (IllegalArgumentException e) {
                    method = HttpMethod.OPTIONS;
                }
            }
            cachedMethod = method;
        }
        return method;
    }

    /** 标准方法名快速匹配：按长度分发，ASCII 大小写不敏感，零分配；未命中返回 null（回落 valueOf）。 */
    private static HttpMethod matchStandardMethod(String raw) {
        if (raw == null) {
            return null;
        }
        switch (raw.length()) {
            case 3:
                if (matchesAsciiIgnoreCase(raw, "GET")) {
                    return HttpMethod.GET;
                }
                return matchesAsciiIgnoreCase(raw, "PUT") ? HttpMethod.PUT : null;
            case 4:
                if (matchesAsciiIgnoreCase(raw, "POST")) {
                    return HttpMethod.POST;
                }
                if (matchesAsciiIgnoreCase(raw, "HEAD")) {
                    return HttpMethod.HEAD;
                }
                if (matchesAsciiIgnoreCase(raw, "COPY")) {
                    return HttpMethod.COPY;
                }
                if (matchesAsciiIgnoreCase(raw, "MOVE")) {
                    return HttpMethod.MOVE;
                }
                return matchesAsciiIgnoreCase(raw, "LOCK") ? HttpMethod.LOCK : null;
            case 5:
                if (matchesAsciiIgnoreCase(raw, "PATCH")) {
                    return HttpMethod.PATCH;
                }
                return matchesAsciiIgnoreCase(raw, "MKCOL") ? HttpMethod.MKCOL : null;
            case 6:
                if (matchesAsciiIgnoreCase(raw, "DELETE")) {
                    return HttpMethod.DELETE;
                }
                return matchesAsciiIgnoreCase(raw, "UNLOCK") ? HttpMethod.UNLOCK : null;
            case 7:
                return matchesAsciiIgnoreCase(raw, "OPTIONS") ? HttpMethod.OPTIONS : null;
            case 8:
                return matchesAsciiIgnoreCase(raw, "PROPFIND") ? HttpMethod.PROPFIND : null;
            case 9:
                return matchesAsciiIgnoreCase(raw, "PROPPATCH") ? HttpMethod.PROPPATCH : null;
            default:
                return null;
        }
    }

    private static boolean matchesAsciiIgnoreCase(String a, String b) {
        if (a.length() != b.length()) {
            return false;
        }
        for (int i = 0; i < a.length(); i++) {
            char ca = a.charAt(i);
            char cb = b.charAt(i);
            if (ca >= 'a' && ca <= 'z') {
                ca = (char) (ca - 32);
            }
            if (cb >= 'a' && cb <= 'z') {
                cb = (char) (cb - 32);
            }
            if (ca != cb) {
                return false;
            }
        }
        return true;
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
            // 单值头免 join 分配（绝大多数请求头都是单值）；多值才拼接，与原语义一致
            exchange.getRequestHeaders().forEach((k, v) -> fresh.add(k, v.size() == 1 ? v.get(0) : String.join(",", v)));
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
                // 索引切分代替 split("&")/split("=",2) 的正则与数组分配；分段语义与原实现一致
                // （空段跳过、首个 '=' 前为键、无 '=' 时值为空串），decode 与非法转义回落不变
                int start = 0;
                int len = query.length();
                while (start <= len) {
                    int amp = query.indexOf('&', start);
                    int end = amp < 0 ? len : amp;
                    if (end > start) {
                        int eq = query.indexOf('=', start);
                        if (eq < 0 || eq > end) {
                            map.put(decode(query.substring(start, end)), "");
                        } else {
                            map.put(decode(query.substring(start, eq)),
                                    decode(query.substring(eq + 1, end)));
                        }
                    }
                    if (amp < 0) {
                        break;
                    }
                    start = amp + 1;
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
        if (!contentTypeResolved) {
            cachedContentType = exchange.getRequestHeaders().getFirst("Content-Type");
            contentTypeResolved = true;
        }
        return cachedContentType;
    }

    /**
     * 获取Content获取长度
     */
    @Override
    public long getContentLength() {
        long len = cachedContentLength;
        if (len == Long.MIN_VALUE) {
            String raw = exchange.getRequestHeaders().getFirst("Content-Length");
            if (raw == null) {
                len = -1;
            } else {
                try {
                    len = Long.parseLong(raw);
                } catch (NumberFormatException e) {
                    len = -1;
                }
            }
            cachedContentLength = len;
        }
        return len;
    }

    /**
     * 开启流式请求体（由 {@link JdkHttpServer} 在命中阈值时调用）。
     *
     * <p>{@code com.sun.net.httpserver} 的请求体本来就是增量流，开启后只是**禁止整块物化**
     * （{@link #getBody()} 抛 {@code IllegalStateException}），把底层流原样交给 handler，
     * 并追踪是否读完以决定连接能否复用。</p>
     */
    public void enableBodyStream() {
        this.streamed = true;
    }

    /**
     * 请求体是否走了流式。
     *
     * @return true 表示流式（此时 {@link #getBody()} 不可用）
     */
    @Override
    public boolean isBodyStreamed() {
        return streamed;
    }

    /**
     * 请求体流：流式时返回底层的增量流（不物化），否则回落到默认实现。
     *
     * @return 请求体流
     */
    @Override
    public InputStream getBodyStream() {
        if (!streamed) {
            return ServerRequest.super.getBodyStream();
        }
        TrackingInputStream stream = bodyStream;
        if (stream == null) {
            stream = new TrackingInputStream(exchange.getRequestBody());
            bodyStream = stream;
        }
        return stream;
    }

    /**
     * 流式体是否已被消费方读完（用于 keep-alive 判定）。
     *
     * @return true 表示已读完
     */
    public boolean isBodyConsumed() {
        if (!streamed) {
            return true;
        }
        TrackingInputStream stream = bodyStream;
        return stream != null && stream.isEof();
    }

    /**
     * 流式体读取失败（断链等）时由服务器调用，唤醒/标记消费者。
     *
     * @param cause 原因
     */
    public void failBodyStream(java.io.IOException cause) {
        TrackingInputStream stream = bodyStream;
        if (stream != null) {
            stream.fail(cause);
        }
    }

    /**
     * 请求体流包装：统计已读字节（供 {@code maxRequestSize} 上限校验）并记录是否到达 EOF。
     *
     * <p>{@code com.sun.net.httpserver} 的流是阻塞式的，handler 在自己的线程里读；
     * 这里只做两件轻量事：超限即抛、到 EOF 置位（keep-alive 复判的依据）。</p>
     */
    private final class TrackingInputStream extends java.io.FilterInputStream {
        /** 是否已读到 EOF */
        private volatile boolean eof;
        /** 读失败原因 */
        private volatile java.io.IOException failure;

        TrackingInputStream(InputStream delegate) {
            super(delegate);
        }

        boolean isEof() {
            return eof;
        }

        void fail(java.io.IOException cause) {
            this.failure = cause;
        }

        @Override
        public int read() throws IOException {
            checkFailure();
            int b = super.read();
            if (b < 0) {
                eof = true;
            } else {
                count(1);
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            checkFailure();
            int n = super.read(b, off, len);
            if (n < 0) {
                eof = true;
            } else {
                count(n);
            }
            return n;
        }

        private void checkFailure() throws IOException {
            java.io.IOException cause = failure;
            if (cause != null) {
                throw cause;
            }
        }

        private void count(int n) {
            streamedBytes += n;
            if (streamedBytes > maxRequestSize) {
                throw new IllegalArgumentException("请求体超过最大限制: " + maxRequestSize);
            }
        }
    }

    /**
     * 获取Body
     */
    @Override
    public byte[] getBody() {
        if (streamed) {
            throw new IllegalStateException("请求体已流式，请使用 getBodyStream()");
        }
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
        byte[] bytes = getBody();
        return bytes.length == 0 ? "" : new String(bytes, resolveCharset());
    }

    /**
     * 获取InputStream
     */
    @Override
    public InputStream getInputStream() {
        // 流式口径与 NIO 一致：getInputStream()/getBodyStream() 都返回真流；
        // 只有 getBody() 明确拒绝物化。
        if (streamed) {
            return getBodyStream();
        }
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
        Map<String, Object> attrs = attributes;
        if (attrs == null) {
            attrs = new ConcurrentHashMap<>();
            attributes = attrs;
        }
        return attrs;
    }

    /**
     * 获取Attribute
     */
    @Override
    public Object getAttribute(String name) {
        Map<String, Object> attrs = attributes;
        return attrs == null ? null : attrs.get(name);
    }

    /**
     * 设置Attribute
     */
    @Override
    public void setAttribute(String name, Object value) {
        getAttributes().put(name, value);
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
                    // 索引切分代替 split("&")/split("=",2)（分段语义不变：空段跳过、首个 '=' 前为键、无 '=' 值为空串）
                    int start = 0;
                    int len = body.length();
                    while (start <= len) {
                        int amp = body.indexOf('&', start);
                        int end = amp < 0 ? len : amp;
                        if (end > start) {
                            int eq = body.indexOf('=', start);
                            if (eq < 0 || eq > end) {
                                form.put(decode(body.substring(start, end)), "");
                            } else {
                                form.put(decode(body.substring(start, eq)),
                                        decode(body.substring(eq + 1, end)));
                            }
                        }
                        if (amp < 0) {
                            break;
                        }
                        start = amp + 1;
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
        if (ct == null || !startsWithIgnoreCase(ct, "multipart/form-data")) {
            resolved = Collections.emptyList();
        } else {
            MultipartParser parser = ServiceProvider.of(MultipartParser.class).getExtension("fileupload");
            resolved = parser == null ? Collections.emptyList() : List.copyOf(parser.parse(getBodyStream(), ct));
        }
        filesCache = resolved;
        return resolved;
    }

    /**
     * ASCII 大小写不敏感前缀判定（零分配；与 {@code s.toLowerCase().startsWith(prefix)} 等价，prefix 须为小写 ASCII）。
     */
    static boolean startsWithIgnoreCase(String s, String prefixLower) {
        if (s == null || prefixLower == null || prefixLower.length() > s.length()) {
            return false;
        }
        for (int i = 0; i < prefixLower.length(); i++) {
            char c = s.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                c = (char) (c + 32);
            }
            if (c != prefixLower.charAt(i)) {
                return false;
            }
        }
        return true;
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
