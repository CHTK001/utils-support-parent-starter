package com.chua.common.support.network.server.impl;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.http.HttpHeader;
import com.chua.common.support.network.http.HttpMethod;
import com.chua.common.support.network.server.nio.NioServerRequest;
import com.chua.common.support.network.server.request.ServerRequest;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.ToString;
import com.chua.common.support.utils.StringUtils;

/**
 * 将 TCP 帧中的 HTTP 请求体包装为 {@link ServerRequest}。
 *
 * <p>协议约定：TCP 帧体（不含 4 字节长度头）必须是一个完整的 HTTP/1.x 请求报文，
 * 以 {@code \r\n\r\n}（无 body）或 {@code \r\n\r\n<data>}（有 body）结尾。
 * 头部解析失败时降级为 {@code POST /} ，允许纯字节流场景仍能写入响应。</p>
 *
 * <h2>使用方式</h2>
 * <pre>{@code
 * // JdkTcpServer 接入 UrlMappingServerFilter 后自动使用
 * JdkTcpServer server = new JdkTcpServer(setting)
 *         .registerMapping("/hello", req -> req.getResponse()
 *                 .setBody("hello tcp")
 *                 .end());
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@ToString
public class TcpServerRequest implements ServerRequest {

    /**
     * 请求方法
     */
    private HttpMethod method;
    /**
     * 完整请求 URI（含查询串）
     */
    private String uri;
    /**
     * 请求路径（不含查询串）
     */
    private String path;
    /**
     * 查询参数
     */
    private Map<String, String> params;
    /**
     * 请求头（大小写不敏感）
     */
    private Map<String, String> headers;
    /**
     * 请求体字节数组
     */
    private byte[] body;
    /**
     * 请求体字符串缓存
     */
    private String bodyString;
    /**
     * 客户端地址
     */
    private final String remoteAddress;
    /**
     * 客户端端口
     */
    private final int remotePort;
    /**
     * 请求属性，用于 Filter 间传递数据（惰性创建，首次写入才分配；与 NIO/JDK 同口径；
     * NIO 路径委托 nioRequest，本字段只在旧式逐行解析路径使用）
     */
    private Map<String, Object> attributes;
    /**
     * 字符集（从 Content-Type 解析，默认 UTF-8）
     */
    private final Charset charset;

    /**
     * NIO 增量解析状态机：非 null 时表示本次请求已由 {@link #feed} 解析完成，
     * 所有数据访问委托给它。
     */
    private final NioServerRequest nioRequest;
    /**
     * 是否为 NIO 解析路径
     */
    private final boolean nioPath;

    /**
     * 构造 TCP 帧请求。
     *
     * <p>使用旧式逐行解析：不启用 {@link NioServerRequest}。</p>
     *
     * @param body        帧体字节（完整的 HTTP 请求报文）
     * @param remoteAddr  客户端 InetSocketAddress
     * @param charset     请求体字符集
     */
    public TcpServerRequest(byte[] body, InetSocketAddress remoteAddr, Charset charset) {
        this(body, remoteAddr, charset, -1);
    }

    /**
     * 构造 TCP 帧请求。
     *
     * <p>与 {@link #TcpServerRequest(byte[], InetSocketAddress, Charset, long)} 相同，
     * 但字符集使用字符串（来自 {@code setting.getCharset()}），
     * 是 {@code AbstractServer} 调用方到 {@code ServerSetting} 的桥接。</p>
     *
     * @param body          帧体字节（完整的 HTTP 请求报文）
     * @param remoteAddr    客户端 InetSocketAddress
     * @param charset       请求体字符集名称，{@code null}/空时 fallback 为 UTF-8
     * @param maxRequestSize 最大请求体尺寸（字节），<= 0 表示不做限制
     */
    public TcpServerRequest(byte[] body, InetSocketAddress remoteAddr, String charset, long maxRequestSize) {
        this(body, remoteAddr, StringUtils.isNotEmpty(charset) ? Charset.forName(charset) : StandardCharsets.UTF_8, maxRequestSize);
    }

    /**
     * 构造 TCP 帧请求。
     *
     * <p>优先使用 {@link NioServerRequest} 做增量解析：单帧完整读入时 {@code feed} 返回 1，
     * 所有数据访问直接委托给 NIO 层（解析速度、体感与 {@code NioHttpServer} 一致）；
     * 返回 0/-1（解析失败、超大、半包）或解析异常时退回旧式逐行解析，
     * 降级为 {@code POST /}，允许纯字节流场景仍能写入响应。</p>
     *
     * @param body          帧体字节（完整的 HTTP 请求报文）
     * @param remoteAddr    客户端 InetSocketAddress
     * @param charset       请求体字符集
     * @param maxRequestSize 最大请求体尺寸（字节），来自 {@code setting.getMaxRequestSize()}
     */
    public TcpServerRequest(byte[] body, InetSocketAddress remoteAddr, Charset charset, long maxRequestSize) {
        this.body = body != null ? body : new byte[0];
        this.charset = charset != null ? charset : StandardCharsets.UTF_8;
        // 提前确定远端地址（避开 catch 中 return 导致 final 字段未初始化）
        if (remoteAddr != null) {
            this.remoteAddress = remoteAddr.getAddress().getHostAddress();
            this.remotePort = remoteAddr.getPort();
        } else {
            this.remoteAddress = "";
            this.remotePort = 0;
        }
        // <= 0 表示不做限制（历史 3 参构造传入的 -1 即此意）
        long limit = maxRequestSize > 0 ? maxRequestSize : Long.MAX_VALUE;
        // 注意：TCP 场景下本类与 NioServerRequest 一一对应，feed 时一次性传完整帧体
        NioServerRequest nioRequest = new NioServerRequest(remoteAddr, limit, this.charset.name());
        int result = 0;
        try {
            result = nioRequest.feed(ByteBuffer.wrap(this.body));
        } catch (Exception e) {
            // 解析异常（非法请求行等）：退回旧版逐行解析
            result = -1;
            this.nioRequest = null;
            this.nioPath = false;
            parse(this.body, this.charset);
            return;
        }
        if (result == 1) {
            // NIO 解析成功，所有 getter 委托给 NioServerRequest
            this.nioRequest = nioRequest;
            this.nioPath = true;
        } else {
            // 解析失败 / 需要更多数据 / 超长：退回旧版逐行解析，降级为 POST /
            this.nioRequest = null;
            this.nioPath = false;
            parse(this.body, this.charset);
        }
    }

    /**
     * 解析。
     *
     * @param body 帧体字节
     * @param charset 字符集
     */
    private void parse(byte[] body, Charset charset) {
        String text = new String(body, charset);
        int headerEnd = text.indexOf("\r\n\r\n");
        if (headerEnd < 0) {
            // 非 HTTP 格式：降级为 POST / ，整个帧作为 body
            this.method = HttpMethod.POST;
            this.uri = "/";
            this.path = "/";
            this.params = Collections.emptyMap();
            this.headers = Collections.emptyMap();
            this.body = text.isEmpty() ? new byte[0] : text.getBytes(charset);
            return;
        }

        String headerSection = text.substring(0, headerEnd);
        String rawBody = headerEnd + 4 < text.length() ? text.substring(headerEnd + 4) : "";
        this.body = rawBody.getBytes(charset);

        // 解析请求行（索引切分代替 split("\\s+",3) 的正则与数组；空格分隔语义不变）
        int firstLf = headerSection.indexOf('\n');
        String requestLine = firstLf >= 0 ? headerSection.substring(0, firstLf).trim() : headerSection.trim();
        int sp1 = requestLine.indexOf(' ');
        int sp2 = sp1 < 0 ? -1 : requestLine.indexOf(' ', sp1 + 1);
        String rawMethod = sp1 < 0 ? requestLine : requestLine.substring(0, sp1);
        this.method = parseMethod(rawMethod.isEmpty() ? "POST" : rawMethod);
        this.uri = sp1 < 0 ? "/" : (sp2 < 0 ? requestLine.substring(sp1 + 1).trim() : requestLine.substring(sp1 + 1, sp2));
        if (this.uri.isEmpty()) {
            this.uri = "/";
        }
        this.path = extractPath(this.uri);
        this.params = parseQueryParams(this.uri);

        // 解析请求头（按行索引扫描代替 split("\n") 数组；跳过请求行、空行与无冒号行，语义不变）
        this.headers = Wraps.sortedMap(String.CASE_INSENSITIVE_ORDER);
        int pos = firstLf >= 0 ? firstLf + 1 : headerSection.length();
        int hLen = headerSection.length();
        while (pos < hLen) {
            int nl = headerSection.indexOf('\n', pos);
            int lineEnd = nl < 0 ? hLen : nl;
            String line = headerSection.substring(pos, lineEnd).trim();
            if (!line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    headers.put(line.substring(0, colon).trim(), line.substring(colon + 1).trim());
                }
            }
            if (nl < 0) {
                break;
            }
            pos = nl + 1;
        }
    }

    /**
     * 解析方法。
     *
     * @param raw 方法入参 raw
     * @return Http方法 对象
     */
    private HttpMethod parseMethod(String raw) {
        // 标准方法名快速匹配（ASCII 大小写不敏感，零分配），未命中才回落 valueOf；
        // 与 NIO/JDK 口径一致（TCP 路径未命中语义保留 POST）
        HttpMethod fast = matchTcpMethod(raw);
        if (fast != null) {
            return fast;
        }
        try {
            return HttpMethod.valueOf(raw.toUpperCase());
        } catch (IllegalArgumentException e) {
            return HttpMethod.POST;
        }
    }

    private static HttpMethod matchTcpMethod(String raw) {
        if (raw == null) {
            return null;
        }
        switch (raw.length()) {
            case 3:
                if (matchesAsciiIgnoreCaseTcp(raw, "GET")) {
                    return HttpMethod.GET;
                }
                return matchesAsciiIgnoreCaseTcp(raw, "PUT") ? HttpMethod.PUT : null;
            case 4:
                if (matchesAsciiIgnoreCaseTcp(raw, "POST")) {
                    return HttpMethod.POST;
                }
                if (matchesAsciiIgnoreCaseTcp(raw, "HEAD")) {
                    return HttpMethod.HEAD;
                }
                if (matchesAsciiIgnoreCaseTcp(raw, "COPY")) {
                    return HttpMethod.COPY;
                }
                if (matchesAsciiIgnoreCaseTcp(raw, "MOVE")) {
                    return HttpMethod.MOVE;
                }
                return matchesAsciiIgnoreCaseTcp(raw, "LOCK") ? HttpMethod.LOCK : null;
            case 5:
                if (matchesAsciiIgnoreCaseTcp(raw, "PATCH")) {
                    return HttpMethod.PATCH;
                }
                return matchesAsciiIgnoreCaseTcp(raw, "MKCOL") ? HttpMethod.MKCOL : null;
            case 6:
                if (matchesAsciiIgnoreCaseTcp(raw, "DELETE")) {
                    return HttpMethod.DELETE;
                }
                return matchesAsciiIgnoreCaseTcp(raw, "UNLOCK") ? HttpMethod.UNLOCK : null;
            case 7:
                return matchesAsciiIgnoreCaseTcp(raw, "OPTIONS") ? HttpMethod.OPTIONS : null;
            case 8:
                return matchesAsciiIgnoreCaseTcp(raw, "PROPFIND") ? HttpMethod.PROPFIND : null;
            case 9:
                return matchesAsciiIgnoreCaseTcp(raw, "PROPPATCH") ? HttpMethod.PROPPATCH : null;
            default:
                return null;
        }
    }

    private static boolean matchesAsciiIgnoreCaseTcp(String a, String b) {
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
     * extract路径。
     *
     * @param uri URI，不允许为 null
     * @return 结果字符串
     */
    private String extractPath(String uri) {
        int q = uri.indexOf('?');
        return q >= 0 ? uri.substring(0, q) : uri;
    }

    /**
     * 解析查询参数。
     *
     * @param uri URI，不允许为 null
     * @return 结果映射，无数据时为空映射
     */
    private Map<String, String> parseQueryParams(String uri) {
        int q = uri.indexOf('?');
        if (q < 0 || q + 1 >= uri.length()) {
            return Collections.emptyMap();
        }
        String query = uri.substring(q + 1);
        Map<String, String> map = Wraps.linkedMap();
        // 索引切分代替 split("&")（分段语义不变：空键值均保留、首个 '=' 前为键）
        int start = 0;
        int len = query.length();
        while (start <= len) {
            int amp = query.indexOf('&', start);
            int end = amp < 0 ? len : amp;
            if (end > start) {
                int eq = query.indexOf('=', start);
                if (eq < 0 || eq > end) {
                    map.put(query.substring(start, end), "");
                } else {
                    map.put(query.substring(start, eq), query.substring(eq + 1, end));
                }
            }
            if (amp < 0) {
                break;
            }
            start = amp + 1;
        }
        return map;
    }

    /**
     * 是否 NIO 解析路径
     * @return true 表示委托给 NioServerRequest
     */
    private boolean isNio() {
        return nioPath;
    }

    @Override
    public String getUri() {
        return isNio() ? nioRequest.getUri() : uri;
    }

    @Override
    public String getPath() {
        return isNio() ? nioRequest.getPath() : path;
    }

    @Override
    public HttpMethod getMethod() {
        return isNio() ? nioRequest.getMethod() : method;
    }

    @Override
    public String getHeader(String name) {
        return isNio() ? nioRequest.getHeader(name) : headers.get(name);
    }

    @Override
    public HttpHeader getHeaders() {
        return isNio() ? nioRequest.getHeaders() : (headers == null ? HttpHeader.create() : toHttpHeader(headers));
    }

    @Override
    public Map<String, String> getParams() {
        return isNio() ? nioRequest.getParams() : params;
    }

    @Override
    public String getParam(String name) {
        return isNio() ? nioRequest.getParam(name) : (params == null ? null : params.get(name));
    }

    @Override
    public String getContentType() {
        return isNio() ? nioRequest.getContentType() : headers.get("Content-Type");
    }

    @Override
    public long getContentLength() {
        return isNio() ? nioRequest.getContentLength() : (headers == null ? -1 : parsedContentLength(headers.get("Content-Length")));
    }

    @Override
    public byte[] getBody() {
        return isNio() ? nioRequest.getBody() : body;
    }

    @Override
    public String getBodyString() {
        return isNio() ? nioRequest.getBodyString() : (bodyString == null ? validateBody() : bodyString);
    }

    @Override
    public InputStream getInputStream() {
        return new ByteArrayInputStream(getBody());
    }

    @Override
    public String getRemoteAddress() {
        return remoteAddress;
    }

    @Override
    public int getRemotePort() {
        return remotePort;
    }

    @Override
    public Map<String, Object> getAttributes() {
        Map<String, Object> attrs = attributes;
        if (attrs == null) {
            attrs = new ConcurrentHashMap<>();
            attributes = attrs;
        }
        return attrs;
    }

    @Override
    public Object getAttribute(String name) {
        if (isNio()) {
            return nioRequest.getAttribute(name);
        }
        Map<String, Object> attrs = attributes;
        return attrs == null ? null : attrs.get(name);
    }

    @Override
    public void setAttribute(String name, Object value) {
        if (isNio()) {
            nioRequest.setAttribute(name, value);
        } else {
            getAttributes().put(name, value);
        }
    }

    /**
     * 构建 HttpHeader，{@link #headers} 转交给 {@link HttpHeader} 使用。
     *
     * @param headers 头信息，不允许为 null
     * @return 结果值
     */
    private static HttpHeader toHttpHeader(Map<String, String> headers) {
        HttpHeader h = HttpHeader.create();
        headers.forEach((k, v) -> h.add(k, v));
        return h;
    }

    /**
     * 缓存 bodyString 并返回。
     *
     * @return 结果字符串
     */
    private String validateBody() {
        bodyString = new String(body, charset);
        return bodyString;
    }

    /**
     * 解析 Content-Length，失败时退回 -1。
     *
     * @param len 头信息
     * @return 结果数值
     */
    private static long parsedContentLength(String len) {
        if (len == null) {
            return -1;
        }
        try {
            return Long.parseLong(len.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
