package com.chua.netty.support.server;

import com.chua.common.support.network.http.HttpHeader;
import com.chua.common.support.network.http.HttpMethod;
import com.chua.common.support.network.server.nio.BodyChannel;
import com.chua.common.support.network.server.request.ServerRequest;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.Channel;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpUtil;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Netty {@link FullHttpRequest} 到 {@link ServerRequest} 的适配。
 *
 * <p>请求体在 {@link #getBody()} 首次调用时物化；{@link #getBodyView()} 直接返回
 * Netty 内容的只读视图，生命周期与当前请求一致。</p>
 *
 * @author CH
 * @since 4.0.0.55
 */
final class NettyServerRequest implements ServerRequest {

    private FullHttpRequest request;
    private Channel channel;
    private final Charset charset;
    private String uri;
    private String path;
    private String queryString;
    private HttpMethod method;
    private byte[] body;
    private Map<String, String> params;
    private Map<String, Object> attributes;

    /**
     * 流式请求体通道（非 null 表示本请求按流式处理，体不落 {@code body}）。
     */
    private BodyChannel bodyChannel;

    NettyServerRequest(FullHttpRequest request, Channel channel, String charsetName) {
        this.charset = resolveCharset(charsetName);
        reset(request, channel);
    }

    /**
     * 复用同一连接上的请求对象：替换当前 Netty 请求并清空请求级缓存。
     *
     * @param request 当前请求
     * @param channel 当前连接
     */
    void reset(FullHttpRequest request, Channel channel) {
        this.request = request;
        this.channel = channel;
        this.uri = request.uri();
        int q = uri.indexOf('?');
        this.path = q < 0 ? uri : uri.substring(0, q);
        this.queryString = q < 0 ? null : uri.substring(q + 1);
        this.method = resolveMethod(request.method().name());
        this.body = null;
        this.params = null;
        this.attributes = null;
        this.bodyChannel = null;
    }

    /**
     * 进入流式模式：请求体不再落 {@code body}，由 {@link BodyChannel} 承载。
     *
     * @param segmentCount 通道段数（段数与读缓冲共同决定常驻上限）
     */
    void enableBodyStream(int segmentCount) {
        this.bodyChannel = new BodyChannel(segmentCount);
    }

    /**
     * 当前请求是否按流式处理。
     *
     * @return true 表示流式
     */
    boolean streamsBody() {
        return bodyChannel != null;
    }

    /**
     * 流式体通道（非流式时为 null）。
     *
     * @return 通道
     */
    BodyChannel bodyChannel() {
        return bodyChannel;
    }

    /**
     * 把一段请求体字节投进通道；通道满时返回 false 且**不消费**任何字节。
     *
     * @param content 内容段
     * @return true 表示已投递
     */
    boolean offerBytes(ByteBuf content) {
        if (bodyChannel == null) {
            return true;
        }
        int len = content.readableBytes();
        if (len == 0) {
            return true;
        }
        if (!bodyChannel.hasRoom()) {
            return false;
        }
        byte[] data = new byte[len];
        content.readBytes(data);
        return bodyChannel.offer(data);
    }

    /**
     * 请求体收完（对应 {@code LastHttpContent}）。
     */
    void finishBodyStream() {
        if (bodyChannel != null) {
            bodyChannel.finish();
        }
    }

    /**
     * 连接异常/关闭时唤醒阻塞在流读上的 worker。
     *
     * @param cause 失败原因
     */
    void failBodyStream(java.io.IOException cause) {
        if (bodyChannel != null) {
            bodyChannel.fail(cause);
        }
    }

    @Override
    public boolean isBodyStreamed() {
        return bodyChannel != null;
    }

    @Override
    public InputStream getBodyStream() {
        BodyChannel channel = bodyChannel;
        return channel == null ? ServerRequest.super.getBodyStream() : channel.newStream();
    }

    @Override
    public boolean isBodyConsumed() {
        BodyChannel channel = bodyChannel;
        return channel != null && channel.isFinished() && channel.pendingSegments() == 0;
    }

    private static Charset resolveCharset(String name) {
        if (name == null || name.isBlank()) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(name);
        } catch (RuntimeException e) {
            return StandardCharsets.UTF_8;
        }
    }

    private static HttpMethod resolveMethod(String name) {
        if (name == null) {
            return HttpMethod.GET;
        }
        // 热路径先走引用比较，标准方法不付 Enum.valueOf 的哈希查找（NIO 同口径已定版）。
        return switch (name) {
            case "GET" -> HttpMethod.GET;
            case "POST" -> HttpMethod.POST;
            case "PUT" -> HttpMethod.PUT;
            case "DELETE" -> HttpMethod.DELETE;
            case "PATCH" -> HttpMethod.PATCH;
            case "HEAD" -> HttpMethod.HEAD;
            case "OPTIONS" -> HttpMethod.OPTIONS;
            case "PROPFIND" -> HttpMethod.PROPFIND;
            case "PROPPATCH" -> HttpMethod.PROPPATCH;
            case "MKCOL" -> HttpMethod.MKCOL;
            case "COPY" -> HttpMethod.COPY;
            case "MOVE" -> HttpMethod.MOVE;
            case "LOCK" -> HttpMethod.LOCK;
            case "UNLOCK" -> HttpMethod.UNLOCK;
            default -> {
                try {
                    yield HttpMethod.valueOf(name);
                } catch (IllegalArgumentException e) {
                    yield HttpMethod.OPTIONS;
                }
            }
        };
    }

    @Override
    public String getUri() {
        return uri;
    }

    @Override
    public String getPath() {
        return path;
    }

    @Override
    public HttpMethod getMethod() {
        return method;
    }

    @Override
    public String getHeader(String name) {
        return request.headers().get(name);
    }

    @Override
    public HttpHeader getHeaders() {
        HttpHeader header = HttpHeader.create();
        for (Map.Entry<String, String> entry : request.headers()) {
            header.add(entry.getKey(), entry.getValue());
        }
        return header;
    }

    @Override
    public String getHttpVersion() {
        return request.protocolVersion().text();
    }

    @Override
    public boolean isKeepAlivePreferred() {
        return HttpUtil.isKeepAlive(request);
    }

    @Override
    public Map<String, String> getParams() {
        Map<String, String> cached = params;
        if (cached != null) {
            return cached;
        }
        if (queryString == null || queryString.isEmpty()) {
            params = Collections.emptyMap();
            return params;
        }
        Map<String, String> map = new LinkedHashMap<>();
        // 索引切分代替 split("&")（分段语义不变：空段跳过、首个 '=' 前为键、无 '=' 值为空串）
        {
            String qs = queryString;
            int start = 0;
            int len = qs.length();
            while (start <= len) {
                int amp = qs.indexOf('&', start);
                int end = amp < 0 ? len : amp;
                if (end > start) {
                    int eq = qs.indexOf('=', start);
                    String key = (eq < 0 || eq > end) ? qs.substring(start, end) : qs.substring(start, eq);
                    String value = (eq < 0 || eq > end) ? "" : qs.substring(eq + 1, end);
                    map.put(URLDecoder.decode(key, StandardCharsets.UTF_8),
                            URLDecoder.decode(value, StandardCharsets.UTF_8));
                }
                if (amp < 0) {
                    break;
                }
                start = amp + 1;
            }
        }
        params = map;
        return map;
    }

    @Override
    public String getParam(String name) {
        return getParams().get(name);
    }

    @Override
    public String getContentType() {
        return request.headers().get("Content-Type");
    }

    @Override
    public long getContentLength() {
        return HttpUtil.getContentLength(request, -1L);
    }

    @Override
    public byte[] getBody() {
        if (bodyChannel != null) {
            // 流式模式下体没有物化：返回半个体比抛错更危险（调用方会当成完整请求体）
            throw new IllegalStateException("请求体已按流式处理，请使用 getBodyStream()");
        }
        byte[] cached = body;
        if (cached != null) {
            return cached;
        }
        ByteBuf content = request.content();
        body = content.isReadable() ? ByteBufUtil.getBytes(content) : new byte[0];
        return body;
    }

    @Override
    public ByteBuffer getBodyView() {
        ByteBuf content = request.content();
        return content.isReadable() ? content.nioBuffer().asReadOnlyBuffer() : ByteBuffer.allocate(0);
    }

    @Override
    public String getBodyString() {
        byte[] bytes = getBody();
        return bytes.length == 0 ? "" : new String(bytes, charset);
    }

    @Override
    public InputStream getInputStream() {
        return new ByteArrayInputStream(getBody());
    }

    @Override
    public String getRemoteAddress() {
        InetSocketAddress remote = remote();
        return remote == null ? "" : remote.getHostString();
    }

    @Override
    public int getRemotePort() {
        InetSocketAddress remote = remote();
        return remote == null ? 0 : remote.getPort();
    }

    private InetSocketAddress remote() {
        return channel.remoteAddress() instanceof InetSocketAddress address ? address : null;
    }

    @Override
    public Map<String, Object> getAttributes() {
        Map<String, Object> map = attributes;
        if (map == null) {
            map = new LinkedHashMap<>();
            attributes = map;
        }
        return map;
    }

    @Override
    public Object getAttribute(String name) {
        Map<String, Object> map = attributes;
        return map == null ? null : map.get(name);
    }

    @Override
    public void setAttribute(String name, Object value) {
        getAttributes().put(name, value);
    }
}
