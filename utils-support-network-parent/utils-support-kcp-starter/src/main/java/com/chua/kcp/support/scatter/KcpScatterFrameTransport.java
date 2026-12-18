package com.chua.kcp.support.scatter;

import com.chua.common.support.scatter.transport.ScatterFrameTransport;
import com.chua.common.support.spi.annotations.Spi;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioDatagramChannel;
import kcp.ChannelConfig;
import kcp.KcpListener;
import kcp.Ukcp;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * KCP 帧传输（SPI 别名 {@code kcp}）：短连接 KCP 客户端，一请求一响应。
 *
 * <p>帧格式与 TCP 传输一致（4 字节长度头 + ScatterFrame body）；KCP 参数固定为
 * MTU 1400 + {@code nodelay(1,2,true)}（与 {@code KcpServer} 同口径），保证
 * 服务端与客户端分片一致。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("kcp")
public class KcpScatterFrameTransport implements ScatterFrameTransport {

    /**
     * KCP MTU（与节点服务端一致）
     */
    private static final int KCP_MTU = 1400;

    /**
     * 单帧上限
     */
    private static final int MAX_FRAME_BYTES = 16 * 1024 * 1024;

    /**
     * KCP 会话建立等待（毫秒）
     */
    private static final long HANDSHAKE_TIMEOUT_MILLIS = 3000L;

    @Override
    public byte[] exchange(String host, int port, byte[] request, long timeoutMillis) throws Exception {
        ChannelConfig config = new ChannelConfig();
        config.setMtu(KCP_MTU);
        config.setTimeoutMillis(Math.max(1000L, timeoutMillis));
        config.nodelay(true, 1, 2, true);
        EventLoopGroup eventLoopGroup = new NioEventLoopGroup(1);
        config.setNettyBootstrapGroup(eventLoopGroup, NioDatagramChannel.class);
        CompletableFuture<byte[]> pending = new CompletableFuture<>();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        FrameListener listener = new FrameListener(buffer, pending);
        kcp.KcpClient client = new kcp.KcpClient(config);
        Ukcp session = null;
        try {
            session = client.connect(new InetSocketAddress("0.0.0.0", 0),
                    new InetSocketAddress(host, port), config,
                    listener);
            awaitHandshake(session, listener);
            session.write(Unpooled.wrappedBuffer(request));
            return pending.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } finally {
            if (session != null) {
                try {
                    session.close();
                } catch (Exception e) {
                    log.debug("[scatter-kcp] 会话关闭异常: {}", e.getMessage());
                }
            }
            try {
                client.stop();
            } catch (Exception e) {
                log.debug("[scatter-kcp] 客户端停止异常: {}", e.getMessage());
            }
            eventLoopGroup.shutdownGracefully().syncUninterruptibly();
        }
    }

    /**
     * 等待 KCP 会话握手完成（会话 active 且收到服务端 0 长度握手应答）。
     *
     * @param session  会话
     * @param listener 监听器
     * @throws IllegalStateException 握手超时
     */
    private static void awaitHandshake(Ukcp session, FrameListener listener) throws InterruptedException {
        long deadline = System.currentTimeMillis() + HANDSHAKE_TIMEOUT_MILLIS;
        while ((!session.isActive() || !listener.isHandshaken()) && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L);
        }
        if (!listener.isHandshaken()) {
            throw new IllegalStateException("KCP 会话握手超时");
        }
    }

    /**
     * 客户端监听器：把收到的字节按长度前缀切帧，首帧完成 pending。
     */
    private static final class FrameListener implements KcpListener {

        private final ByteArrayOutputStream buffer;
        private final CompletableFuture<byte[]> pending;
        private volatile boolean handshaken;

        FrameListener(ByteArrayOutputStream buffer, CompletableFuture<byte[]> pending) {
            this.buffer = buffer;
            this.pending = pending;
        }

        boolean isHandshaken() {
            return handshaken;
        }

        @Override
        public void onConnected(Ukcp ukcp) {
            // 握手应答由服务端在 onConnected 时以 0 长度帧发出
        }

        @Override
        public void handleReceive(ByteBuf byteBuf, Ukcp ukcp) {
            byte[] data = new byte[byteBuf.readableBytes()];
            byteBuf.getBytes(byteBuf.readerIndex(), data);
            synchronized (buffer) {
                buffer.write(data, 0, data.length);
                byte[] all = buffer.toByteArray();
                if (all.length < 4) {
                    return;
                }
                int length = ((all[0] & 0xff) << 24) | ((all[1] & 0xff) << 16)
                        | ((all[2] & 0xff) << 8) | (all[3] & 0xff);
                if (length == 0) {
                    // 服务端握手应答
                    handshaken = true;
                    buffer.reset();
                    return;
                }
                if (length < 0 || length > MAX_FRAME_BYTES) {
                    pending.completeExceptionally(new IllegalStateException("KCP 响应帧长度非法: " + length));
                    buffer.reset();
                    return;
                }
                if (all.length - 4 < length) {
                    return;
                }
                pending.complete(Arrays.copyOfRange(all, 4, 4 + length));
                buffer.reset();
            }
        }

        @Override
        public void handleException(Throwable ex, Ukcp ukcp) {
            pending.completeExceptionally(ex);
        }

        @Override
        public void handleClose(Ukcp ukcp) {
            if (!pending.isDone()) {
                pending.completeExceptionally(new IllegalStateException("KCP 会话已关闭"));
            }
        }
    }
}
