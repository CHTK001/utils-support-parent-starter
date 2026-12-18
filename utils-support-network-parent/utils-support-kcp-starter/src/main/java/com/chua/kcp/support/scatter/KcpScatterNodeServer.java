package com.chua.kcp.support.scatter;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.scatter.node.ScatterNodeHandler;
import com.chua.common.support.scatter.node.ScatterNodeServer;
import com.chua.common.support.scatter.protocol.ScatterFrame;
import com.chua.common.support.scatter.protocol.ScatterProtocol;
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
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * scatter KCP 节点服务端：在 KCP（可靠 UDP）之上提供「一请求一响应」帧服务。
 *
 * <p>帧格式与 TCP 传输一致：4 字节长度头 + {@link ScatterFrame} body；服务端按
 * {@link Ukcp} 维护跨包缓冲，凑齐完整帧后交给 {@link ScatterNodeHandler}，响应帧
 * 直接写回同一 {@link Ukcp}（scatter 的节点同步是短请求-响应，不需要长连接会话语义）。</p>
 *
 * <p>KCP 参数与既有 {@code KcpServer} 保持一致（MTU 1400、{@code nodelay(1,2,true)}）；
 * 需要调参时按 <b>同名实现</b> 再注册一个 {@code ScatterNodeServerProvider}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public class KcpScatterNodeServer extends AbstractServer implements ScatterNodeServer {

    /**
     * KCP MTU（与 utils-support-kcp-starter 的 KcpServer 保持一致）
     */
    private static final int KCP_MTU = 1400;

    /**
     * 单帧上限（与 TCP 传输一致）
     */
    private static final int MAX_FRAME_BYTES = 16 * 1024 * 1024;

    private final ScatterNodeHandler handler;

    /**
     * 每个 KCP 会话的跨包缓冲
     */
    private final Map<Ukcp, ByteArrayOutputStream> receiveBuffers = new ConcurrentHashMap<>();

    private volatile kcp.KcpServer kcpServer;
    private volatile EventLoopGroup eventLoopGroup;

    /**
     * 构造方法。
     *
     * @param setting 服务端配置（host/port/readTimeout）
     * @param handler 帧处理器
     */
    public KcpScatterNodeServer(ServerSetting setting, ScatterNodeHandler handler) {
        super(setting);
        this.handler = handler;
    }

    @Override
    protected void doStart() {
        ChannelConfig config = new ChannelConfig();
        config.setMtu(KCP_MTU);
        config.setTimeoutMillis(Math.max(1000L, setting.getReadTimeout()));
        config.nodelay(true, 1, 2, true);
        eventLoopGroup = new NioEventLoopGroup(1);
        config.setNettyBootstrapGroup(eventLoopGroup, NioDatagramChannel.class);
        kcpServer = kcp.KcpServer.createStarted(config, new FrameListener(), setting.getPort());
        log.info("[scatter-kcp] 节点服务端已启动 port={} mtu={}", setting.getPort(), KCP_MTU);
    }

    @Override
    protected void doStop() {
        receiveBuffers.clear();
        if (kcpServer != null) {
            try {
                kcpServer.stop();
            } catch (Exception e) {
                log.debug("[scatter-kcp] 服务端停止异常: {}", e.getMessage());
            }
            kcpServer = null;
        }
        if (eventLoopGroup != null) {
            eventLoopGroup.shutdownGracefully().syncUninterruptibly();
            eventLoopGroup = null;
        }
        log.info("[scatter-kcp] 节点服务端已停止 port={}", setting.getPort());
    }

    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.KCP;
    }

    private void onReceive(Ukcp ukcp, byte[] data) {
        ByteArrayOutputStream buffer = receiveBuffers.computeIfAbsent(ukcp, key -> new ByteArrayOutputStream());
        synchronized (buffer) {
            buffer.write(data, 0, data.length);
            byte[] all = buffer.toByteArray();
            int offset = 0;
            while (all.length - offset >= 4) {
                int length = ((all[offset] & 0xff) << 24) | ((all[offset + 1] & 0xff) << 16)
                        | ((all[offset + 2] & 0xff) << 8) | (all[offset + 3] & 0xff);
                if (length <= 0 || length > MAX_FRAME_BYTES) {
                    log.warn("[scatter-kcp] 帧长度非法 {}，丢弃会话缓冲", length);
                    receiveBuffers.remove(ukcp);
                    return;
                }
                if (all.length - offset - 4 < length) {
                    break;
                }
                byte[] body = Arrays.copyOfRange(all, offset + 4, offset + 4 + length);
                offset += 4 + length;
                handleFrame(ukcp, body);
            }
            buffer.reset();
            buffer.write(all, offset, all.length - offset);
        }
    }

    private void handleFrame(Ukcp ukcp, byte[] body) {
        ScatterFrame frame;
        try {
            byte[] verified = handler.verifyFrame(body);
            if (verified == null) {
                log.debug("[scatter-kcp] 帧验签失败，已丢弃");
                return;
            }
            frame = ScatterFrame.decode(verified);
        } catch (Exception e) {
            log.debug("[scatter-kcp] 帧解析失败: {}", e.getMessage());
            return;
        }
        byte[] response;
        try {
            response = handler.handle(frame);
        } catch (Exception e) {
            log.debug("[scatter-kcp] 帧处理异常: {}", e.getMessage());
            response = new ScatterFrame(ScatterProtocol.TYPE_ACK, frame.getRequestId(),
                    frame.getPath(), new byte[0]).encode();
        }
        byte[] signed = handler.signFrame(response);
        byte[] out = new byte[signed.length + 4];
        out[0] = (byte) (signed.length >>> 24);
        out[1] = (byte) (signed.length >>> 16);
        out[2] = (byte) (signed.length >>> 8);
        out[3] = (byte) signed.length;
        System.arraycopy(signed, 0, out, 4, signed.length);
        try {
            ukcp.write(Unpooled.wrappedBuffer(out));
        } catch (Exception e) {
            log.debug("[scatter-kcp] 响应写回失败: {}", e.getMessage());
        }
    }

    /**
     * kcp-base 监听器：只处理收包，会话管理由 KCP 自身维护。
     */
    private final class FrameListener implements KcpListener {

        @Override
        public void onConnected(Ukcp ukcp) {
            // 发送 0 长度帧作为握手应答：客户端据此确认会话已建立再发请求
            try {
                ukcp.write(Unpooled.wrappedBuffer(new byte[]{0, 0, 0, 0}));
            } catch (Exception e) {
                log.debug("[scatter-kcp] 握手应答写回失败: {}", e.getMessage());
            }
        }

        @Override
        public void handleReceive(ByteBuf byteBuf, Ukcp ukcp) {
            // kcp-base 自行管理 ByteBuf 引用计数，这里只读取
            byte[] data = new byte[byteBuf.readableBytes()];
            byteBuf.getBytes(byteBuf.readerIndex(), data);
            onReceive(ukcp, data);
        }

        @Override
        public void handleException(Throwable ex, Ukcp ukcp) {
            log.debug("[scatter-kcp] 会话异常: {}", ex.getMessage());
        }

        @Override
        public void handleClose(Ukcp ukcp) {
            receiveBuffers.remove(ukcp);
        }
    }
}
