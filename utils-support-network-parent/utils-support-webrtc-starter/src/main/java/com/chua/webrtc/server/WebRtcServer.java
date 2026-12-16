package com.chua.webrtc.server;

import com.chua.common.support.condition.Precondition;
import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.spi.annotations.SpiDefault;
import com.chua.webrtc.control.ControlEventListener;
import com.chua.webrtc.control.ControlService;
import com.chua.webrtc.model.ControlEvent;
import com.chua.webrtc.model.WebRtcPeer;
import com.chua.webrtc.model.WebRtcSession;
import com.chua.webrtc.model.WebRtcSignalingRequest;
import com.chua.webrtc.model.WebRtcSignalingResponse;
import com.chua.webrtc.spi.WebRtcService;
import com.chua.webrtc.spi.media.ScreenCaptureService;
import com.chua.webrtc.capture.JavaScreenCaptureService;
import com.chua.webrtc.input.JavaInputSender;
import com.chua.webrtc.input.UnavailableSystemInput;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

import dev.onvoid.webrtc.PeerConnectionFactory;

/**
 * 基于 webrtc-java 的 WebRTC 远控服务器。
 *
 * <p>同时承担两个角色：
 * <ul>
 *   <li>{@link com.chua.common.support.network.server.Server}：对外提供信令服务端（WebSocket），
 *       处理浏览器发来的 offer/answer/ice-candidate 信令</li>
 *   <li>{@link WebRtcService}：通过 {@link com.chua.common.support.spi.ServiceProvider} SPI 发现，
 *       给调用方提供会话 / 采集 / 控制 等远控能力</li>
 * </ul>
 * </p>
 *
 * <p>用法：
 * <pre>{@code
 * WebRtcServer server = new WebRtcServer(ServerSetting.builder()
 *     .port(10000)
 *     .protocol(ProtocolType.WS)
 *     .build());
 * server.start();
 * }</pre>
 * 浏览器端在 <code>ws://host:10000/webrtc</code> 建立 WebSocket 连接后
 * 将在此服务端协商 WebRTC 连接、开启桌面采集、收发控制事件。</p>
 *
 * @author CH
 * @since 4.0.0.50
 */
@Spi("webrtc")
@SpiDefault
public class WebRtcServer extends AbstractServer implements WebRtcService {

    /**
     * 日志
     */
    private static final Logger LOG = Logger.getLogger(WebRtcServer.class.getName());

    /**
     * 信令 WebSocket 路径。
     */
    public static final String SIGNALING_PATH = "/webrtc";

    /**
     * 活跃SESSION（session 已创建但连接未断开）
     */
    private final Map<String, WebRtcSession> sessions = new ConcurrentHashMap<>(16);

    /**
     * 会话 Socket 连接（用于向浏览器回发消息），键为 {@code sessionId|peerId}
     */
    private final Map<String, Socket> sockets = new ConcurrentHashMap<>(16);

    /**
     * 同一会话允许的 Peer 上限，避免误连无限建 Peer 吃资源。
     */
    private static final int MAX_PEERS_PER_SESSION = 4;

    /**
     * 会话级短时令牌默认有效期（秒）。
     */
    private static final long SESSION_TOKEN_TTL_SECONDS = 300L;

    /**
     * ICE 服务器配置（供浏览器与服务端两侧协商使用）。
     */
    private volatile List<IceServer> iceServers = List.of();

    /**
     * 屏幕采集服务
     */
    private final ScreenCaptureService screenCaptureService;

    /**
     * 控制注入服务
     */
    private final ControlService controlService;

    /**
     * 信令 Socket 监听器
     */
    private volatile ServerSocket signalingServerSocket;

    /**
     * 信令执行器（虚拟线程）
     */
    private volatile Thread signalingAcceptThread;

    /**
     * 信令连接处理池（虚拟线程，守护线程；每连接一个任务，任务结束线程自然回收）。
     */
    private volatile java.util.concurrent.ExecutorService signalingPool;

    /**
     * PeerConnectionFactory（webrtc-java 单例工厂）
     */
    private volatile PeerConnectionFactory peerConnectionFactory;

    /**
     * 是否自动关闭
     */
    private boolean autoClose = true;

    /**
     * 信令访问令牌；为空表示不校验（仅建议在本机或受信网络下使用）。
     */
    private volatile String signalingToken;

    public WebRtcServer(ServerSetting setting) {
        super(setting);
        this.screenCaptureService = new JavaScreenCaptureService();
        this.controlService = createControlService();
    }

    /**
     * 创建键鼠注入服务。
     *
     * <p>headless 环境下 {@link JavaInputSender} 构造会抛 AWTException；远控应降级为
     * “只读画面”，而不是让宿主启动失败，所以这里捕获后回落到空实现。</p>
     *
     * @return 控制服务
     */
    private static ControlService createControlService() {
        try {
            return new JavaInputSender();
        } catch (UnavailableSystemInput e) {
            LOG.log(Level.WARNING, "[webrtc] 键鼠注入不可用，远控降级为只读: {0}", e.getMessage());
            return new NoopControlService();
        }
    }

    public WebRtcServer() {
        this(ServerSetting.defaults());
    }

    /*
     * ============== WebRtcService ====================
     */

    @Override
    public String spiName() {
        return "webrtc";
    }

    @Override
    public Collection<WebRtcSession> sessions() {
        return sessions.values();
    }

    @Override
    public Optional<WebRtcSession> session(String sessionId) {
        return Optional.ofNullable(sessions.get(sessionId));
    }

    @Override
    public WebRtcSession createSession(String sessionId) {
        // 复用同 ID 会话：直接 put 会丢掉旧 session 的 peers（连接与采集都不回收）
        return sessions.computeIfAbsent(sessionId, id -> new WebRtcSessionImpl(id, this));
    }

    @Override
    public void destroySession(String sessionId) {
        WebRtcSession session = sessions.remove(sessionId);
        if (session != null) {
            session.destroy();
        }
    }

    @Override
    public List<WebRtcPeer> peers(String sessionId) {
        WebRtcSession session = sessions.get(sessionId);
        return Precondition.ifNotNull(session).ifTrueGet(s -> s.peers()).orElse(() -> List.of());
    }

    @Override
    public WebRtcSignalingResponse receiveSignaling(String sessionId, WebRtcSignalingRequest request) {
        String peerId = request.peerId();
        if (WebRtcSignalingRequest.Type.OFFER.equals(request.type())) {
            createSessionAndPeer(sessionId, peerId, request.payload());
            return WebRtcSignalingResponse.of(WebRtcSignalingResponse.Type.OK, "{}", normalizePeerId(peerId));
        }
        if (WebRtcSignalingRequest.Type.ANSWER.equals(request.type())) {
            routeToPeer(sessionId, peerId, p -> p.sendAnswer(request.payload()));
            return WebRtcSignalingResponse.of(WebRtcSignalingResponse.Type.OK, "{}", normalizePeerId(peerId));
        }
        if (WebRtcSignalingRequest.Type.CANDIDATE.equals(request.type())) {
            routeToPeer(sessionId, peerId, p -> p.sendCandidate(request.payload()));
            return WebRtcSignalingResponse.of(WebRtcSignalingResponse.Type.OK, "{}", normalizePeerId(peerId));
        }
        return WebRtcSignalingResponse.of(WebRtcSignalingResponse.Type.OK, "{}", normalizePeerId(peerId));
    }

    /**
     * 按 peerId 路由信令；未指定 peerId 时按会话内已登记 Peer 兜底（旧浏览器兼容）。
     *
     * @param sessionId 会话 ID
     * @param peerId    目标 Peer 标识，可为空
     * @param action    路由动作
     */
    private void routeToPeer(String sessionId, String peerId, java.util.function.Consumer<WebRtcPeer> action) {
        WebRtcSession session = sessions.get(sessionId);
        if (session == null) {
            return;
        }
        String target = normalizePeerId(peerId);
        if (target != null) {
            WebRtcPeer peer = session.peer(target);
            if (peer != null) {
                action.accept(peer);
            }
            return;
        }
        session.peers().forEach(action);
    }

    /**
     * 归一 Peer 标识：空值归一为 null，由调用方决定兜底语义。
     *
     * @param peerId 原始 Peer 标识
     * @return 归一后的 Peer 标识
     */
    static String normalizePeerId(String peerId) {
        if (peerId == null || peerId.isBlank()) {
            return null;
        }
        return peerId.trim();
    }

    /**
     * 创建 Session 与 Peer，并开始 SDP 协商。
     *
     * <p>同 peerId 重连时替换旧 Peer；不同 peerId 并存（上限
     * {@link #MAX_PEERS_PER_SESSION}），桌面轨道由采集服务统一复用一份。</p>
     */
    private void createSessionAndPeer(String sessionId, String peerId, String offer) {
        WebRtcSession session = sessions.computeIfAbsent(sessionId, id -> new WebRtcSessionImpl(id, this));
        String targetPeerId = normalizePeerId(peerId);
        if (targetPeerId == null) {
            // 旧浏览器首帧未带 peerId 时用会话内序号生成，避免与新标识冲突
            targetPeerId = "peer-" + session.peers().size();
        }
        WebRtcPeer existing = session.peer(targetPeerId);
        if (existing != null) {
            existing.disconnect();
            session.removePeer(existing);
        }
        if (session.peers().size() >= MAX_PEERS_PER_SESSION) {
            throw new IllegalStateException("远控会话 Peer 数量已达上限: " + MAX_PEERS_PER_SESSION);
        }
        var peer = new WebRtcPeerImpl(targetPeerId, sessionId, this, peerConnectionFactory, iceServers);
        session.addPeer(peer);
        peer.sendOffer(offer);
    }

    /**
     * 为已创建会话签发短时信令令牌。
     *
     * <p>令牌绑定 {@code sessionId + peerId} 并带过期时间，校验见
     * {@link #verifySessionToken(String, String, String)}；全局配置令牌仅作签发密钥，
     * 不直接下发给浏览器。</p>
     *
     * @param sessionId 会话 ID
     * @param peerId    Peer 标识，可为空（按会话兜底）
     * @return 短时令牌
     */
    public String issueSessionToken(String sessionId, String peerId) {
        String secret = signalingToken;
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("control.webrtc.token 未配置，无法签发会话令牌");
        }
        String normalizedPeer = normalizePeerId(peerId);
        long expiresAt = System.currentTimeMillis() / 1000L + SESSION_TOKEN_TTL_SECONDS;
        String payload = sessionId + "|" + (normalizedPeer == null ? "" : normalizedPeer) + "|" + expiresAt;
        String signature = hmacSha256Hex(secret, payload);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8))
                + "." + signature;
    }

    /**
     * 校验会话级短时令牌。
     *
     * @param sessionId 会话 ID
     * @param peerId    Peer 标识，可为空
     * @param token     待校验令牌
     * @return true 表示令牌有效且未过期
     */
    public boolean verifySessionToken(String sessionId, String peerId, String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        String secret = signalingToken;
        if (secret == null || secret.isBlank()) {
            return false;
        }
        int dot = token.indexOf('.');
        if (dot <= 0 || dot == token.length() - 1) {
            return false;
        }
        String encodedPayload = token.substring(0, dot);
        String actualSignature = token.substring(dot + 1);
        String payload;
        try {
            payload = new String(Base64.getUrlDecoder().decode(encodedPayload), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return false;
        }
        String expectedSignature = hmacSha256Hex(secret, payload);
        if (!MessageDigest.isEqual(
                expectedSignature.getBytes(StandardCharsets.UTF_8),
                actualSignature.getBytes(StandardCharsets.UTF_8))) {
            return false;
        }
        String[] parts = payload.split("\\|", -1);
        if (parts.length != 3) {
            return false;
        }
        if (!sessionId.equals(parts[0])) {
            return false;
        }
        String tokenPeer = parts[1].isBlank() ? null : parts[1];
        String requestPeer = normalizePeerId(peerId);
        if (tokenPeer != null && requestPeer != null && !tokenPeer.equals(requestPeer)) {
            return false;
        }
        try {
            long expiresAt = Long.parseLong(parts[2]);
            return System.currentTimeMillis() / 1000L <= expiresAt;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * 计算 HMAC-SHA256 十六进制签名。
     *
     * @param secret  签名密钥（全局信令令牌）
     * @param payload 待签名载荷
     * @return 十六进制签名
     */
    private static String hmacSha256Hex(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("信令令牌签名失败", e);
        }
    }

    /**
     * 设置 ICE 服务器配置（浏览器侧与服务端 RTCConfiguration 共用同一份）。
     *
     * @param servers ICE 服务器列表
     */
    public void setIceServers(List<IceServer> servers) {
        this.iceServers = servers == null ? List.of() : List.copyOf(servers);
    }

    /**
     * 获取当前 ICE 服务器配置。
     *
     * @return ICE 服务器列表（不可变副本）
     */
    public List<IceServer> iceServers() {
        return iceServers;
    }

    /**
     * 单台 ICE 服务器配置。
     *
     * @param urls       服务器地址列表（stun:/turn:/turns:）
     * @param username   TURN 用户名
     * @param credential TURN 凭据
     */
    public record IceServer(List<String> urls, String username, String credential) {
    }

    @Override
    public boolean isRunning() {
        return super.isRunning();
    }

    /*
     * ============== Server 接口 ====================
     */

    /**
     * 注册信令连接（用于向浏览器回发消息）
     *
     * @param sessionId 会话ID
     * @param socket 对应的 Socket 连接
     */
    public void register(String sessionId, Socket socket) {
        sockets.put(socketKey(sessionId, null), socket);
    }

    /**
     * 注册指定 Peer 的信令连接（多 Peer 时按 sessionId+peerId 路由）。
     *
     * @param sessionId 会话 ID
     * @param peerId    Peer 标识
     * @param socket    对应的 Socket 连接
     */
    public void register(String sessionId, String peerId, Socket socket) {
        sockets.put(socketKey(sessionId, peerId), socket);
    }

    /**
     * 生成 Socket 路由键。
     *
     * @param sessionId 会话 ID
     * @param peerId    Peer 标识，可为空
     * @return 路由键
     */
    static String socketKey(String sessionId, String peerId) {
        String normalized = normalizePeerId(peerId);
        return normalized == null ? sessionId : sessionId + "|" + normalized;
    }

    /**
     * 注销信令连接。
     *
     * <p>连接断开后必须把 socket 从表里摘掉；如果该会话已经没有信令连接，
     * 连同 session/peer 一起销毁，最后一个会话结束时停止桌面采集。
     * 否则浏览器直接关标签/崩溃会留下“活跃会话”，采集也会一直跑。</p>
     *
     * @param sessionId 会话 ID
     * @param socket    对应的 Socket 连接
     */
    public void unregister(String sessionId, Socket socket) {
        unregister(sessionId, null, socket);
    }

    /**
     * 注销指定 Peer 的信令连接；同一会话仍有其他信令连接时保留会话。
     *
     * @param sessionId 会话 ID
     * @param peerId    Peer 标识，可为空
     * @param socket    对应的 Socket 连接
     */
    public void unregister(String sessionId, String peerId, Socket socket) {
        if (sessionId == null) {
            return;
        }
        sockets.remove(socketKey(sessionId, peerId), socket);
        String prefix = sessionId + "|";
        boolean stillConnected = sockets.keySet().stream()
                .anyMatch(k -> k.equals(sessionId) || k.startsWith(prefix));
        if (stillConnected) {
            return;
        }
        WebRtcSession session = sessions.remove(sessionId);
        if (session != null) {
            session.destroy();
        }
        if (sessions.isEmpty()) {
            try {
                screenCaptureService.stop(null);
            } catch (Exception ignored) {
                // 采集可能尚未启动
            }
        }
    }

    /**
     * 向指定会话的浏览器端发送信令（未指定 Peer 时回退到会话级 Socket）。
     *
     * @param sessionId 会话ID
     * @param json JSON 信令
     */
    public void sendJson(String sessionId, String json) {
        sendJson(sessionId, null, json);
    }

    /**
     * 向指定 Peer 的浏览器端发送信令；Peer 级 Socket 缺失时回退会话级 Socket。
     *
     * @param sessionId 会话 ID
     * @param peerId    Peer 标识，可为空
     * @param json      JSON 信令
     */
    public void sendJson(String sessionId, String peerId, String json) {
        Socket socket = sockets.get(socketKey(sessionId, peerId));
        if (socket == null && normalizePeerId(peerId) != null) {
            socket = sockets.get(sessionId);
        }
        if (socket != null) {
            try {
                if (socket.isConnected() && !socket.isClosed()) {
                    WebRtcSignalingHandler.writeFrame(socket, json);
                }
            } catch (Exception ignored) {
                // 忽略
            }
        }
    }

    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.WS;
    }

    @Override
    public void close() {
        stop();
    }

    @Override
    public Extensions extensions() {
        return new DefaultExtensions();
    }

    /**
     * 扩展服务默认实现
     */
    private class DefaultExtensions implements Extensions {
        @Override
        public ScreenCaptureService screenCaptureService() {
            return screenCaptureService;
        }

        @Override
        public ControlService controlService() {
            return controlService;
        }
    }

    /*
     * ============== doStart / doStop ====================
     */

    @Override
    protected void doStart() {
        rejectStreamEncryption("WebRTC 媒体面已是 DTLS/SRTP，但信令通道是明文 TCP；"
                + "需要加密信令请用反向代理终结 TLS");
        try {
            // 创建 WebRTC 工厂
            peerConnectionFactory = new PeerConnectionFactory();
            ((JavaScreenCaptureService) screenCaptureService).init(peerConnectionFactory);

            // 启动 WebSocket 信令监听
            signalingServerSocket = new ServerSocket();
            signalingServerSocket.setReuseAddress(true);
            signalingServerSocket.bind(new java.net.InetSocketAddress(setting.getHost(), setting.getPort()));
            signalingPool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
            signalingAcceptThread = new Thread(this::acceptLoop, "webrtc-signal-acceptor");
            signalingAcceptThread.setDaemon(true);
            signalingAcceptThread.start();
        } catch (Exception e) {
            throw new com.chua.webrtc.error.WebRtcException("WebRTC signaling server start failed: " + e.getMessage(), e);
        }
    }

    @Override
    protected void doStop() {
        // 销毁全部会话
        sessions.values().forEach(WebRtcSession::destroy);
        sessions.clear();
        sockets.clear();
        // 先停采集，再释放 PeerConnectionFactory；否则原生采集源会挂在已释放的工厂上
        try {
            screenCaptureService.stop(null);
        } catch (Exception ignored) {
            // 采集可能尚未启动
        }
        // 停止信令
        stopSignaling();
    }

    /**
     * 停止信令
     */
    private void stopSignaling() {
        try {
            if (signalingServerSocket != null && !signalingServerSocket.isClosed()) {
                signalingServerSocket.close();
            }
        } catch (Exception ignored) {
            // ignore
        }
        try {
            if (signalingAcceptThread != null) {
                signalingAcceptThread.join(TimeUnit.SECONDS.toMillis(3));
            }
        } catch (InterruptedException ignored) {
            // ignore
        }
        if (signalingPool != null) {
            signalingPool.close();
            signalingPool = null;
        }
        if (peerConnectionFactory != null) {
            peerConnectionFactory.dispose();
            peerConnectionFactory = null;
        }
    }

    /**
     * Accept Loop
     */
    private void acceptLoop() {
        while (!signalingServerSocket.isClosed()) {
            try {
                Socket socket = signalingServerSocket.accept();
                // 每连接一个处理任务（虚拟线程池，任务结束自然回收）
                signalingPool.execute(() -> WebRtcSignalingHandler.handleConnection(socket, WebRtcServer.this));
            } catch (Exception e) {
                // 忽略
            }
        }
    }

    /**
     * 获取配置信息
     */
    public boolean isAutoClose() {
        return autoClose;
    }

    /**
     * 设置自动关闭
     */
    public void setAutoClose(boolean autoClose) {
        this.autoClose = autoClose;
    }

    /**
     * 获取信令访问令牌。
     *
     * @return 令牌；为空表示不校验
     */
    public String getSignalingToken() {
        return signalingToken;
    }

    /**
     * 设置信令访问令牌。
     *
     * @param signalingToken 令牌
     */
    public void setSignalingToken(String signalingToken) {
        this.signalingToken = signalingToken;
    }

    /**
     * PeerConnectionFactory 暴露（给 Peer 创建连接）
     *
     * @return 工厂
     */
    public PeerConnectionFactory peerConnectionFactory() {
        return peerConnectionFactory;
    }

    /**
     * 键鼠注入不可用时的空实现：画面照常推，控制事件丢弃。
     */
    private static final class NoopControlService implements ControlService {

        @Override
        public String spiName() {
            return JavaInputSender.SPI_NAME;
        }

        @Override
        public void register(ControlEventListener listener) {
            // 只读模式不需要监听器
        }

        @Override
        public void unregister(ControlEventListener listener) {
            // 只读模式不需要监听器
        }

        @Override
        public List<ControlEventListener> listeners() {
            return List.of();
        }

        @Override
        public void onControlEvent(String sessionId, String peerId, String path, ControlEvent event) {
            // 只读模式丢弃控制事件
        }

        @Override
        public boolean isSupport(String sessionId) {
            return false;
        }

        @Override
        public void close() {
            // 无资源
        }
    }
}
