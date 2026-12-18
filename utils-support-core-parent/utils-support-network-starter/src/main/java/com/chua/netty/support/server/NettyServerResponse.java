package com.chua.netty.support.server;

import com.chua.common.support.network.server.response.AbstractServerResponse;
import com.chua.common.support.network.server.response.ServerResponse;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.util.Map;

/**
 * {@link ServerResponse} 的 Netty 实现。
 *
 * <p>首版把响应体在 {@link #end()} 时一次写出（含 Content-Length），keep-alive 由
 * 请求的 {@code Connection} 语义决定；SSE 的 {@link #writeRaw(byte[])} 暂时累积到
 * 同一次写出，后续再补 chunked 流式。</p>
 *
 * @author CH
 * @since 4.0.0.55
 */
final class NettyServerResponse extends AbstractServerResponse {

    private ChannelHandlerContext ctx;
    private FullHttpRequest request;
    private final ByteArrayOutputStream stream = new ByteArrayOutputStream(256);
    private boolean sseMode;
    private ChannelFuture lastWrite;

    /**
     * 当前请求的 ServerRequest 适配（流式分流路径绑定；用于响应头写定时
     * 复判「体未消费完 → Connection: close」，与 NIO 的 {@code setBodyOwner} 同口径）。
     */
    private com.chua.netty.support.server.NettyServerRequest bodyOwner;

    NettyServerResponse(ChannelHandlerContext ctx, FullHttpRequest request) {
        reset(ctx, request);
    }

    /**
     * 绑定当前请求的适配对象，使响应写定时能按「体是否已消费完」复判 keep-alive。
     *
     * @param request 请求适配（非流式路径传 null 即不参与复判）
     */
    void bindBodyOwner(com.chua.netty.support.server.NettyServerRequest request) {
        this.bodyOwner = request;
    }

    /**
     * 复用同一连接上的响应对象：重置状态并绑定当前请求/上下文。
     *
     * @param ctx     当前 channel 上下文
     * @param request 当前请求
     */
    void reset(ChannelHandlerContext ctx, FullHttpRequest request) {
        super.reset();
        stream.reset();
        sseMode = false;
        lastWrite = null;
        this.ctx = ctx;
        this.request = request;
    }

    @Override
    public OutputStream getOutputStream() {
        return stream;
    }

    @Override
    public void writeRaw(byte[] bytes) {
        if (bytes != null && bytes.length > 0) {
            stream.write(bytes, 0, bytes.length);
        }
    }

    @Override
    public void flush() {
        // 首版不做 chunked 流式；数据在 end() 统一写出。
    }

    @Override
    public void end() {
        if (ended) {
            return;
        }
        byte[] payload = body != null ? body : stream.toByteArray();
        write(payload.length == 0 ? Unpooled.EMPTY_BUFFER : Unpooled.wrappedBuffer(payload));
    }

    @Override
    public ServerResponse end(java.nio.ByteBuffer body) {
        if (body == null) {
            return end((byte[]) null);
        }
        write(Unpooled.wrappedBuffer(body));
        return this;
    }

    private void write(ByteBuf content) {
        FullHttpResponse response = new DefaultFullHttpResponse(
                HttpVersion.HTTP_1_1, HttpResponseStatus.valueOf(statusCode), content);
        // 直接遍历响应头内部映射，避免 toMap() 每请求新建一份 LinkedHashMap 副本。
        for (Map.Entry<String, String> entry : headers.entries().entrySet()) {
            response.headers().set(entry.getKey(), entry.getValue());
        }
        response.headers().setInt(HttpHeaderNames.CONTENT_LENGTH, content.readableBytes());
        // 头与连接生命周期必须同源：请求没提 keep-alive、或流式体未消费完（残体还在路上，
        // 复用会被当成下一条请求）都要写 Connection: close。NIO 的 setBodyOwner 同口径。
        boolean keepAlive = request != null && HttpUtil.isKeepAlive(request)
                && !(bodyOwner != null && bodyOwner.isBodyStreamed()
                && !bodyOwner.isBodyConsumed());
        response.headers().set(HttpHeaderNames.CONNECTION,
                keepAlive ? HttpHeaderValues.KEEP_ALIVE : HttpHeaderValues.CLOSE);
        ended = true;
        committed = true;
        ChannelFuture future = ctx.writeAndFlush(response);
        lastWrite = future;
        if (!keepAlive) {
            future.addListener(ChannelFutureListener.CLOSE);
        }
    }

    /**
     * 最近一次写出的 future，供请求对象在写完成后释放底层 ByteBuf。
     *
     * @return 写出 future，未写出时为 null
     */
    ChannelFuture lastWrite() {
        return lastWrite;
    }

    @Override
    public ServerResponse reset() {
        super.reset();
        stream.reset();
        sseMode = false;
        return this;
    }

    @Override
    public ServerResponse sse() {
        sseMode = true;
        return super.sse();
    }

    @Override
    public boolean isSseMode() {
        return sseMode;
    }
}
