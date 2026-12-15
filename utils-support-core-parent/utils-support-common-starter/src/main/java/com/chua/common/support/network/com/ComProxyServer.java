package com.chua.common.support.network.com;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.websocket.WsFrames;
import com.chua.common.support.spi.annotations.Spi;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 串口代理服务器（ComProxyServer）：PC 侧 ComAgent 主动出站接入，浏览器 ComClient 接入转发。
 *
 * <p>与 {@code tcp-proxy} 同族：节点在 194 上监听一个 WS 端口，Agent 侧持有真实串口，
 * 代理只做字节转发、角色鉴权与审批中继，不解释串口参数。</p>
 *
 * <ul>
 *   <li>Agent：{@code /agent?token=...}，token 与节点 config 一致（常量时间比较），
 *       周期回 {@code ping} 维持在线；新 Agent 踢旧 Agent（同节点只留一个）；</li>
 *   <li>Client：{@code /client?nodeId=...&ticket=...}，票据由管理端签发（HMAC 短时票据，见
 *       {@link ComProxyFrames#issueTicket}），无有效票据回 401；无 Agent 时回
 *       {@code {"c":"error","code":"agent_offline",...}} 并关闭；</li>
 *   <li>数据面：二进制帧双向原样透传；文本帧 JSON 控制原样转发
 *       （{@code signals/break/reopen/release/resize} 到 Agent 端执行）；</li>
 *   <li>审批：Agent 上行 {@code approval} 事件由代理登记并转发 Client，
 *       Client 回 {@code approve} 后代理回执 Agent；60s 未答复按 deny 结算。</li>
 * </ul>
 *
 * <p>由 {@code ServerNodeRegistry} 的 {@code COM_PROXY} 分支直接构造（不走 SPI 动态协议），
 * 构造签名 {@code (ServerSetting, ComProxyConfig)}。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Slf4j
@Spi("com-proxy")
public class ComProxyServer extends AbstractServer {

    /**
     * 单帧上限（串口字节流不会超过该量级，留余量即可）。
     */
    private static final int MAX_PAYLOAD = 256 * 1024;

    /**
     * 审批登记。
     */
    private record Approval(long id, ComProxyFrames.Sink agent, long deadlineMs) {
    }

    /**
     * 监听
     */
    private ServerSocket serverSocket;

    /**
     * 连接池（虚拟线程，与 JDK WS 实现同口径）。
     */
    private java.util.concurrent.ExecutorService executor;

    /**
     * 在线 Agent（单例语义：新接入顶下旧）。
     */
    private volatile Conn agentConn;

    /**
     * Agent 最近心跳时刻（毫秒）。
     */
    private final AtomicLong agentLastSeen = new AtomicLong(0);

    /**
     * Agent 标识（踢旧/日志用）。
     */
    private volatile String agentId = "";

    /**
     * Agent 最近上报的真实状态帧（state 文本原样缓存，新 Client 接入时原样回放；
     * 未收到过上报时为 null，接入只回放历史不回假 open）。
     */
    private volatile String agentStateFrame;

    /**
     * Agent 最近上报的信号回读帧（signals 文本原样缓存，新 Client 接入时原样回放）。
     */
    private volatile String agentSignalsFrame;

    /**
     * 在线 Client 集合。
     */
    private final java.util.Set<Conn> clients = ConcurrentHashMap.newKeySet();

    /**
     * 当前控制者（首个接入的 Client）；其余 Client 只读观察。
     * 控制者断开后由下一个接入的 Client 接管；{@code approve} 裁决不走此门禁。
     */
    private volatile Conn controllerConn;

    /**
     * RX 历史环形缓冲（Client 接入回放，1 MiB 上限）。
     */
    private final ComProxyFrames.HistoryRing history = new ComProxyFrames.HistoryRing(
            ComProxyFrames.HistoryRing.DEFAULT_MAX_BYTES);

    /**
     * 审批表 id -> 登记。
     */
    private final Map<Long, Approval> approvals = new ConcurrentHashMap<>();

    /**
     * 审批自增序列。
     */
    private final AtomicLong approvalSeq = new AtomicLong(0);

    /**
     * Agent 断开/超时监听器（宿主感知离线用）。
     */
    private final java.util.List<Runnable> agentOfflineListeners = new CopyOnWriteArrayList<>();

    /**
     * 代理配置（令牌/超时/展示）。
     */
    @Getter
    @Setter
    private ComProxyConfig comConfig;

    /**
     * 心跳扫描调度。
     */
    private ScheduledExecutorService heartbeat;

    /**
     * 使用默认配置创建代理（无令牌时拒绝一切 Agent 接入）。
     */
    public ComProxyServer() {
        this(ComProxyConfig.defaults());
    }

    /**
     * 使用指定配置创建代理。
     *
     * @param config 代理配置
     */
    public ComProxyServer(ComProxyConfig config) {
        super(serverSetting(config));
        this.comConfig = config == null ? ComProxyConfig.defaults() : config;
        if (this.comConfig.isBlankToken()) {
            log.warn("[com-proxy] Agent 令牌未配置，Agent 接入将被拒绝（节点 config.token 必填）");
        }
    }

    /**
     * 服务管理落点构造：通用 setting 决定监听，本配置决定令牌/超时。
     *
     * @param setting 通用服务器配置（host/port 已回填节点值）
     * @param config  代理配置（与 setting 的 host/port 一致时以 setting 为准）
     */
    public ComProxyServer(ServerSetting setting, ComProxyConfig config) {
        super(setting == null ? serverSetting(config) : setting);
        this.comConfig = config == null ? ComProxyConfig.defaults() : config;
        if (this.comConfig.isBlankToken()) {
            log.warn("[com-proxy] Agent 令牌未配置，Agent 接入将被拒绝（节点 config.token 必填）");
        }
    }

    /**
     * 服务端 Setting。
     *
     * @param config 代理配置
     * @return Setting
     */
    private static ServerSetting serverSetting(ComProxyConfig config) {
        ComProxyConfig cfg = config == null ? ComProxyConfig.defaults() : config;
        ServerSetting setting = ServerSetting.defaults();
        setting.setHost(cfg.getHost());
        setting.setPort(cfg.getPort());
        setting.setProtocol("ws");
        return setting;
    }

    /**
     * 协议类型。
     *
     * @return WS
     */
    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.WS;
    }

    /**
     * 启动。
     */
    @Override
    protected void doStart() {
        try {
            serverSocket = new ServerSocket();
            serverSocket.setReuseAddress(setting.isSoReuseAddr());
            serverSocket.setReceiveBufferSize(Math.max(setting.getBufferSize(), 16384));
            serverSocket.bind(new InetSocketAddress(setting.getHost(), setting.getPort()),
                    setting.resolveBacklog(2048));
            setting.setPort(serverSocket.getLocalPort());
            executor = Executors.newVirtualThreadPerTaskExecutor();
            heartbeat = new java.util.concurrent.ScheduledThreadPoolExecutor(1, r -> {
                Thread t = new Thread(r, "com-proxy-heartbeat");
                t.setDaemon(true);
                return t;
            });
            heartbeat.scheduleAtFixedRate(this::sweepAgent, 1000, 1000, TimeUnit.MILLISECONDS);
            executor.submit(this::acceptLoop);
            log.info("[com-proxy] started {}:{} (agentTimeout={}ms)",
                    setting.getHost(), setting.getPort(), comConfig.getAgentTimeoutMs());
        } catch (IOException e) {
            throw new RuntimeException("串口代理启动失败: " + e.getMessage(), e);
        }
    }

    /**
     * 停止。
     */
    @Override
    protected void doStop() {
        if (heartbeat != null) {
            heartbeat.shutdownNow();
            heartbeat = null;
        }
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException e) {
            log.debug("[com-proxy] 关闭监听失败: {}", e.getMessage());
        }
        for (Conn client : clients) {
            client.close(1001, "server stopping");
        }
        clients.clear();
        if (agentConn != null) {
            agentConn.close(1001, "server stopping");
            agentConn = null;
        }
        approvals.clear();
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        log.info("[com-proxy] stopped");
    }

    /**
     * 接纳循环。
     */
    private void acceptLoop() {
        while (serverSocket != null && !serverSocket.isClosed()
                && !Thread.currentThread().isInterrupted()) {
            try {
                Socket socket = serverSocket.accept();
                if (!accepting) {
                    socket.close();
                    continue;
                }
                if (!tryAcquireConnection()) {
                    socket.close();
                    continue;
                }
                try {
                    socket.setTcpNoDelay(setting.isTcpNoDelay());
                    applySocketOptions(socket);
                    Conn conn = new Conn(socket);
                    executor.submit(() -> handle(conn));
                } catch (Exception e) {
                    socket.close();
                    releaseConnection();
                }
            } catch (IOException e) {
                if (serverSocket != null && serverSocket.isClosed()) {
                    break;
                }
                log.warn("[com-proxy] accept failed: {}", e.getMessage());
            }
        }
    }

    /**
     * 处理一条连接：先握手分流，再按角色进读循环。
     *
     * @param conn 连接
     */
    private void handle(Conn conn) {
        String role = null;
        log.info("[com-proxy] 新连接进入 remote={}", conn.socket.getRemoteSocketAddress());
        try {
            role = handshake(conn);
            log.info("[com-proxy] 握手结果 role={} remote={}", role, conn.socket.getRemoteSocketAddress());
            if (role == null) {
                return;
            }
            if ("agent".equals(role)) {
                registerAgent(conn);
            } else {
                // Client：无 Agent 直接拒绝（契约 agent_offline）
                if (!agentOnline()) {
                    conn.sendText("{\"c\":\"error\",\"code\":\"agent_offline\","
                            + "\"msg\":\"串口设备未接入（ComAgent 离线）\"}");
                    conn.close(1008, "agent_offline");
                    return;
                }
                clients.add(conn);
                // 单控制者：首个接入的 Client 取得控制权，其余只读；控制者断开后下一接入者接管
                boolean controller = claimController(conn);
                conn.controller = controller;
                // 只回放 Agent 已上报的真实状态/信号，不替它造 open（首开失败时如实 failed）
                pushAgentState(conn);
                conn.sendText("{\"c\":\"control\",\"controller\":" + controller + "}");
                replayHistory(conn);
            }
            readLoop(conn, role);
        } catch (IOException e) {
            log.debug("[com-proxy] connection {} closed: {}", role, e.getMessage());
        } finally {
            conn.cleanup(role);
            releaseConnection();
        }
    }

    /**
     * 完成 WS 握手并按路径分流角色。
     *
     * @param conn 连接
     * @return agent/client；握手失败或鉴权拒绝返回 null（已关连接）
     * @throws IOException IO 失败
     */
    private String handshake(Conn conn) throws IOException {
        InputStream in = conn.socket.getInputStream();
        OutputStream out = conn.socket.getOutputStream();

        // 循环读到完整请求头（\r\n\r\n）：Obscura 等客户端可能分片发送，只读一次会丢头直接关连接；
        // 同时以 Sec-WebSocket-Key 完整行到达为提前退出条件，避免无结尾时一直阻塞
        byte[] buf = new byte[16384];
        int read = 0;
        long deadline = System.currentTimeMillis() + 5000;
        while (read < buf.length) {
            int n = in.read(buf, read, buf.length - read);
            if (n <= 0) {
                break;
            }
            read += n;
            String probe = new String(buf, 0, read, StandardCharsets.UTF_8);
            String lower = probe.toLowerCase();
            if (probe.indexOf("\r\n\r\n") >= 0 || lower.contains("sec-websocket-key:")) {
                // 再等一小拍读满剩余头（Key 行之后还有 Upgrade 等头）
                if (probe.indexOf("\r\n\r\n") < 0) {
                    try { Thread.sleep(50); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                    int extra = in.available() > 0 ? in.read(buf, read, buf.length - read) : 0;
                    if (extra > 0) {
                        read += extra;
                    }
                }
                break;
            }
            if (System.currentTimeMillis() > deadline) {
                break;
            }
        }
        if (read <= 0) {
            conn.closed.set(true);
            return null;
        }
        String head = new String(buf, 0, read, StandardCharsets.UTF_8);
        String[] lines = head.split("\r\n");
        String requestLine = lines.length > 0 ? lines[0] : "";
        String key = null;
        for (String line : lines) {
            String lower = line.toLowerCase();
            if (lower.startsWith("sec-websocket-key:")) {
                key = line.substring(line.indexOf(':') + 1).trim();
                break;
            }
        }
        if (key == null) {
            conn.closed.set(true);
            return null;
        }
        // 路径与查询：GET /agent?token=... HTTP/1.1
        String target = requestLine.contains(" ") ? requestLine.split(" ")[1] : requestLine;
        String path = target;
        Map<String, String> query = new ConcurrentHashMap<>();
        int q = target.indexOf('?');
        if (q >= 0) {
            path = target.substring(0, q);
            for (String pair : target.substring(q + 1).split("&")) {
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    query.put(pair.substring(0, eq), percentDecode(pair.substring(eq + 1)));
                }
            }
        }
        boolean isAgent = path.endsWith(ComProxyConfig.AGENT_PATH);
        boolean isClient = path.endsWith(ComProxyConfig.CLIENT_PATH);
        if (!isAgent && !isClient) {
            // 未知路径：契约外直接断开，不回协议外信息
            conn.closed.set(true);
            return null;
        }
        if (isAgent) {
            String token = query.get("token");
            if (!ComProxyConfig.tokenMatches(comConfig.getToken(), token)) {
                out.write("HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
                out.flush();
                conn.closed.set(true);
                return null;
            }
        } else {
            // Client 票据：必须带管理端签发的短时票据（nodeId 匹配 + 未过期 + HMAC 一致）
            String ticket = query.get("ticket");
            long nodeId = parseLongOr(query.get("nodeId"), comConfig.getNodeId());
            if (!ComProxyFrames.validTicket(comConfig.getTicketSecret(), nodeId, ticket,
                    System.currentTimeMillis())) {
                log.warn("[com-proxy] Client 票据校验失败 path={} nodeId={} hasTicket={}",
                        path, nodeId, ticket != null && !ticket.isBlank());
                out.write("HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
                out.flush();
                conn.closed.set(true);
                return null;
            }
        }
        String accept = computeAccept(key);
        String response = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + accept + "\r\n"
                + "\r\n";
        out.write(response.getBytes(StandardCharsets.US_ASCII));
        out.flush();
        conn.out = out;
        // 握手后剩余字节在 buf 里（极少见，客户端首帧可能与请求同段到达）
        int headEnd = head.indexOf("\r\n\r\n");
        if (headEnd >= 0 && read > headEnd + 4) {
            conn.leftover = java.util.Arrays.copyOfRange(buf, headEnd + 4, read);
        }
        return isAgent ? "agent" : "client";
    }

    /**
     * 计算 Sec-WebSocket-Accept。
     *
     * @param key 客户端密钥
     * @return 应答值
     */
    private String computeAccept(String key) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] digest = md.digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
                    .getBytes(StandardCharsets.US_ASCII));
            return Base64.getEncoder().encodeToString(digest);
        } catch (Exception e) {
            throw new RuntimeException("WebSocket Accept 计算失败: " + e.getMessage(), e);
        }
    }

    /**
     * 解析长整型查询值，失败回落缺省。
     *
     * @param value 原值
     * @param def   缺省值
     * @return 解析结果
     */
    private static long parseLongOr(String value, long def) {
        if (value == null || value.isBlank()) {
            return def;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /**
     * 百分号解码（查询值）。
     *
     * @param value 原值
     * @return 解码值
     */
    private static String percentDecode(String value) {
        if (value == null || !value.contains("%")) {
            return value == null ? "" : value;
        }
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '%' && i + 2 < value.length()) {
                sb.append((char) Integer.parseInt(value.substring(i + 1, i + 3), 16));
                i += 2;
            } else if (ch == '+') {
                sb.append(' ');
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    /**
     * 登记 Agent：新接入顶下旧连接（同节点单 Agent 语义）。
     *
     * @param conn Agent 连接
     */
    private void registerAgent(Conn conn) {
        Conn old = agentConn;
        agentConn = conn;
        agentId = conn.id;
        agentLastSeen.set(System.currentTimeMillis());
        // 新 Agent 尚未上报串口状态，清掉旧 Agent 的缓存状态，避免新 Client 拿到上一代的 open
        agentStateFrame = null;
        agentSignalsFrame = null;
        if (old != null && old != conn) {
            old.close(1000, "replaced by new agent");
            log.info("[com-proxy] Agent {} 接入，顶下旧 Agent {}", conn.id, old.id);
        } else {
            log.info("[com-proxy] Agent {} 接入", conn.id);
        }
        // Agent 上线不等于串口已开：真实 state 由 Agent 上报后广播，这里只等它上报
    }

    /**
     * Agent 是否在线（心跳未超时）。
     *
     * @return 在线返回 true
     */
    private boolean agentOnline() {
        Conn a = agentConn;
        return a != null && a.isOpen()
                && System.currentTimeMillis() - agentLastSeen.get() < comConfig.getAgentTimeoutMs();
    }

    /**
     * 心跳扫描：超时未回 ping 的 Agent 判离线并通知 Clients。
     */
    private void sweepAgent() {
        Conn a = agentConn;
        if (a == null) {
            return;
        }
        if (!a.isOpen()) {
            handleAgentDown("closed");
            return;
        }
        long idle = System.currentTimeMillis() - agentLastSeen.get();
        if (idle > comConfig.getAgentTimeoutMs()) {
            log.warn("[com-proxy] Agent {} 心跳超时 {}ms 判离线", a.id, idle);
            handleAgentDown("timeout");
        }
    }

    /**
     * Agent 下线收口：清登记、通知 Clients、触发监听器。
     *
     * @param reason 下线原因（closed/timeout）
     */
    private void handleAgentDown(String reason) {
        Conn a = agentConn;
        if (a == null) {
            return;
        }
        agentConn = null;
        // 下线即清缓存状态：后续新 Client 不应拿到上一代 Agent 的 open
        agentStateFrame = null;
        agentSignalsFrame = null;
        a.close(1008, "agent offline");
        broadcastClients("{\"c\":\"error\",\"code\":\"agent_offline\",\"msg\":\"串口设备已断开（ComAgent 离线）\"}");
        broadcastClients("{\"c\":\"state\",\"state\":\"disconnected\"}");
        for (Runnable listener : agentOfflineListeners) {
            try {
                listener.run();
            } catch (Exception ignored) {
                // 监听器失败不影响收口
            }
        }
        log.info("[com-proxy] Agent {} 下线 reason={}", a.id, reason);
    }

    /**
     * 注册 Agent 下线监听器。
     *
     * @param listener 监听器
     */
    public void onAgentOffline(Runnable listener) {
        if (listener != null) {
            agentOfflineListeners.add(listener);
        }
    }

    /**
     * 当前 Agent 是否在线（供宿主/探针读取）。
     *
     * @return 在线返回 true
     */
    public boolean isAgentOnline() {
        return agentOnline();
    }

    /**
     * 当前 Agent 标识（未接入为空）。
     *
     * @return 标识
     */
    public String getAgentId() {
        return agentOnline() ? agentId : "";
    }

    /**
     * 在线 Client 数。
     *
     * @return 数量
     */
    public int clientCount() {
        return clients.size();
    }

    /**
     * 读循环：按角色分发帧。
     *
     * @param conn 连接
     * @param role 角色
     * @throws IOException IO 失败
     */
    private void readLoop(Conn conn, String role) throws IOException {
        InputStream in = conn.socket.getInputStream();
        List<byte[]> pending = new java.util.ArrayList<>();
        if (conn.leftover != null && conn.leftover.length > 0) {
            pending.add(conn.leftover);
            conn.leftover = null;
        }
        int maxPayload = Math.max(setting.getMaxFrameSize(), MAX_PAYLOAD);
        // 分片重组缓冲（FIN=0 的连续分片拼成一条完整消息）
        StringBuilder textBuf = new StringBuilder();
        java.io.ByteArrayOutputStream binBuf = new java.io.ByteArrayOutputStream();
        boolean fragText = false;
        boolean fragBinary = false;

        java.util.function.Supplier<WsFrames.FrameHeader> nextHeader = () -> {
            try {
                return WsFrames.readHeader(in);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        };

        while (!conn.socket.isClosed() && !Thread.currentThread().isInterrupted()) {
            WsFrames.FrameHeader header;
            try {
                header = nextHeader.get();
            } catch (RuntimeException e) {
                if (e.getCause() instanceof IOException io) {
                    throw io;
                }
                throw e;
            }
            if (header == null) {
                break;
            }
            byte[] payload = WsFrames.readPayload(in, header, maxPayload);
            if (header.opcode == WsFrames.OPCODE_CLOSE) {
                break;
            }
            if (header.opcode == 0x9) { // ping -> pong（控制帧直写，不进出站队列）
                conn.offerFrame(ComProxyFrames.frame(0xA, payload), false);
                continue;
            }
            if (header.opcode == 0xA) { // pong
                if ("agent".equals(role)) {
                    agentLastSeen.set(System.currentTimeMillis());
                }
                continue;
            }
            if (header.opcode == WsFrames.OPCODE_TEXT) {
                fragText = true;
                textBuf.append(new String(payload, StandardCharsets.UTF_8));
                if (!header.fin) {
                    continue;
                }
                String text = textBuf.toString();
                textBuf.setLength(0);
                fragText = false;
                if (dispatchText(conn, role, text)) {
                    break;
                }
            } else if (header.opcode == WsFrames.OPCODE_BINARY) {
                fragBinary = true;
                binBuf.write(payload, 0, payload.length);
                if (!header.fin) {
                    continue;
                }
                byte[] data = binBuf.toByteArray();
                binBuf.reset();
                fragBinary = false;
                dispatchBinary(conn, role, data);
            } else if (header.opcode == 0x0) { // continuation
                if (fragText) {
                    textBuf.append(new String(payload, StandardCharsets.UTF_8));
                    if (header.fin) {
                        String text = textBuf.toString();
                        textBuf.setLength(0);
                        fragText = false;
                        if (dispatchText(conn, role, text)) {
                            break;
                        }
                    }
                } else if (fragBinary) {
                    binBuf.write(payload, 0, payload.length);
                    if (header.fin) {
                        byte[] data = binBuf.toByteArray();
                        binBuf.reset();
                        fragBinary = false;
                        dispatchBinary(conn, role, data);
                    }
                }
            }
        }
    }

    /**
     * 文本帧分发。
     *
     * @param conn 连接
     * @param role 角色
     * @param text 文本
     * @return true 表示应断开本连接
     */
    private boolean dispatchText(Conn conn, String role, String text) {
        if ("agent".equals(role)) {
            return onAgentText(conn, text);
        }
        return onClientText(conn, text);
    }

    /**
     * Agent 文本上行：ping 续心跳、state/signals/error 广播给 Clients、approval 登记转发。
     *
     * @param conn 连接
     * @param text 文本
     * @return true 表示应断开（本实现恒 false）
     */
    private boolean onAgentText(Conn conn, String text) {
        String c = ComProxyFrames.readString(text, "c");
        if (c == null) {
            return false;
        }
        switch (c) {
            case "ping" -> agentLastSeen.set(System.currentTimeMillis());
            case "state" -> {
                // 缓存 Agent 真实串口状态供新 Client 接入回放，再广播在线 Client
                agentStateFrame = text;
                if (text.contains("\"closed\"") || text.contains("\"failed\"")) {
                    agentSignalsFrame = null;
                }
                broadcastClients(text);
            }
            case "signals" -> {
                agentSignalsFrame = text;
                broadcastClients(text);
            }
            case "error", "log", "params", "ports" -> broadcastClients(text);
            case "approval" -> {
                long id = approvalSeq.incrementAndGet();
                approvals.put(id, new Approval(id, conn, System.currentTimeMillis()
                        + ComProxyConfig.APPROVAL_TIMEOUT_MS));
                // 改写 id 为代理侧序号再转发（Agent 侧 id 仅作回执匹配，代理统一编号）
                String forwarded = rewriteApprovalId(text, id);
                broadcastClients(forwarded);
                scheduleApprovalTimeout(id);
            }
            case "approved" -> {
                // Agent 侧回执 approval 的结果只是日志，真正裁决来自 Client
                log.debug("[com-proxy] Agent approved 回执: {}", text);
            }
            default -> log.debug("[com-proxy] Agent 未知文本帧 c={}", c);
        }
        return false;
    }

    /**
     * 是否控制者（无控制者时放行首个写请求接管）。
     *
     * @param conn 连接
     * @return 是控制者返回 true
     */
    private boolean isController(Conn conn) {
        return conn != null && conn == controllerConn;
    }

    /**
     * 申领控制权（首个接入者取得；已有控制者时只读）。
     *
     * @param conn 连接
     * @return 取得控制权返回 true
     */
    private synchronized boolean claimController(Conn conn) {
        if (controllerConn == null || !controllerConn.isOpen()) {
            controllerConn = conn;
            return true;
        }
        return controllerConn == conn;
    }

    /**
     * 只读 Client 的写控制拦截：回明确错误并拒绝转发。
     *
     * @param conn 连接
     * @return 已拦截返回 true
     */
    private boolean rejectReadOnly(Conn conn) {
        if (isController(conn)) {
            return false;
        }
        if (!claimController(conn)) {
            try {
                conn.sendText("{\"c\":\"error\",\"code\":\"read_only\",\"msg\":\"当前 Client 为只读观察者，控制权在其他连接\"}");
            } catch (IOException ignored) {
                // 读循环收口
            }
            return true;
        }
        conn.controller = true;
        return false;
    }

    /**
     * Client 文本下行：二进制之外的控制原样转发 Agent；approve 结清审批。
     *
     * @param conn 连接
     * @param text 文本
     * @return true 表示应断开（本实现恒 false）
     */
    private boolean onClientText(Conn conn, String text) {
        String c = ComProxyFrames.readString(text, "c");
        if (c == null) {
            return false;
        }
        if ("approve".equals(c)) {
            settleApproval(text);
            return false;
        }
        if ("listPorts".equals(c)) {
            // 只读枚举豁免控制门禁：任意已认证 Client 都可查清单，写控制仍受门禁
            Conn a = agentConn;
            if (!agentOnline() || a == null) {
                try {
                    conn.sendText("{\"c\":\"error\",\"code\":\"agent_offline\","
                            + "\"msg\":\"串口设备未接入（ComAgent 离线）\"}");
                } catch (IOException ignored) {
                    // 发送失败由读循环收口
                }
                return false;
            }
            try {
                a.sendText(text);
            } catch (IOException e) {
                log.warn("[com-proxy] 转发 listPorts 到 Agent 失败: {}", e.getMessage());
                handleAgentDown("write-failed");
            }
            return false;
        }
        if (rejectReadOnly(conn)) {
            return false;
        }
        Conn a = agentConn;
        if (!agentOnline() || a == null) {
            try {
                conn.sendText("{\"c\":\"error\",\"code\":\"agent_offline\","
                        + "\"msg\":\"串口设备未接入（ComAgent 离线）\"}");
            } catch (IOException ignored) {
                // 发送失败由读循环收口
            }
            return false;
        }
        try {
            a.sendText(text);
        } catch (IOException e) {
            log.warn("[com-proxy] 转发控制到 Agent 失败: {}", e.getMessage());
            handleAgentDown("write-failed");
        }
        return false;
    }

    /**
     * 二进制帧分发：Agent -> 全部 Clients；Client -> Agent。
     *
     * @param conn 连接
     * @param role 角色
     * @param data 字节
     */
    private void dispatchBinary(Conn conn, String role, byte[] data) {
        if ("agent".equals(role)) {
            history.append(data);
            broadcastClientsBinary(data);
        } else {
            if (rejectReadOnly(conn)) {
                return;
            }
            Conn a = agentConn;
            if (!agentOnline() || a == null) {
                try {
                    conn.sendText("{\"c\":\"error\",\"code\":\"agent_offline\","
                            + "\"msg\":\"串口设备未接入（ComAgent 离线）\"}");
                } catch (IOException ignored) {
                    // 读循环收口
                }
                return;
            }
            try {
                a.sendBinary(data);
            } catch (IOException e) {
                log.warn("[com-proxy] 转发字节到 Agent 失败: {}", e.getMessage());
                handleAgentDown("write-failed");
            }
        }
    }

    /**
     * 结清审批：把 Client 裁决回执 Agent 并通知全部 Clients。
     *
     * @param approveText Client 的 approve 文本
     */
    private void settleApproval(String approveText) {
        long id = ComProxyFrames.readLong(approveText, "id", -1);
        String decision = ComProxyFrames.readString(approveText, "decision");
        Approval approval = id >= 0 ? approvals.remove(id) : null;
        if (approval == null) {
            log.debug("[com-proxy] 审批 {} 无登记（已结清或超时）", id);
            return;
        }
        String receipt = "{\"c\":\"approved\",\"id\":" + id
                + ",\"decision\":\"" + ComProxyFrames.escape(decision == null ? "deny" : decision) + "\"}";
        try {
            approval.agent().sendText(receipt);
        } catch (IOException e) {
            log.warn("[com-proxy] 审批回执 Agent 失败: {}", e.getMessage());
        }
        broadcastClients(receipt);
    }

    /**
     * 审批超时调度：60s 未答复按 deny 结算。
     *
     * @param id 审批序号
     */
    private void scheduleApprovalTimeout(long id) {
        if (heartbeat == null) {
            return;
        }
        heartbeat.schedule(() -> {
            Approval approval = approvals.remove(id);
            if (approval == null) {
                return;
            }
            String receipt = "{\"c\":\"approved\",\"id\":" + id + ",\"decision\":\"deny\"}";
            try {
                approval.agent().sendText(receipt);
            } catch (IOException ignored) {
                // Agent63 已离线由下线收口处理
            }
            broadcastClients(receipt);
            log.info("[com-proxy] 审批 {} 超时未答复，按 deny 结算", id);
        }, ComProxyConfig.APPROVAL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }

    /**
     * 改写审批事件的 id 为代理侧序号（其余字段原样）。
     *
     * @param text 原 approval 文本
     * @param id   新序号
     * @return 改写后文本
     */
    private String rewriteApprovalId(String text, long id) {
        // 最小改写：替换 "id":<旧值>；无 id 字段则插入到 c 之后
        int idx = text.indexOf("\"id\"");
        if (idx >= 0) {
            int colon = text.indexOf(':', idx);
            int pos = colon + 1;
            while (pos < text.length() && (text.charAt(pos) == ' ' || text.charAt(pos) == '\t')) {
                pos++;
            }
            int end = pos;
            while (end < text.length() && (Character.isDigit(text.charAt(end)) || text.charAt(end) == '-')) {
                end++;
            }
            return text.substring(0, pos) + id + text.substring(end);
        }
        int cEnd = text.indexOf('}', text.indexOf("\"approval\""));
        String insert = ",\"id\":" + id;
        return text.substring(0, Math.max(cEnd, 1)) + insert + text.substring(Math.max(cEnd, 1));
    }

    /**
     * 把缓存的 Agent 真实状态/信号推给新 Client（best-effort，失败不阻断接入）。
     * 没有缓存就不发：不替 Agent 造 open，Client 会等到 Agent 上报后由广播收到真实状态。
     *
     * @param conn Client 连接
     */
    private void pushAgentState(Conn conn) {
        try {
            String state = agentStateFrame;
            if (state == null) {
                // Agent 已连但还没上报串口状态：如实“连接中”，不能无状态也不能替它造 open
                conn.sendText("{\"c\":\"state\",\"state\":\"disconnected\"}");
                return;
            }
            conn.sendText(state);
            String signals = agentSignalsFrame;
            if (signals != null && state.contains("\"open\"")) {
                conn.sendText(signals);
            }
        } catch (IOException ignored) {
            // 读循环收口
        }
    }

    /**
     * 回放 RX 历史给刚接入的 Client（best-effort，失败不阻断接入）。
     *
     * @param conn Client 连接
     */
    private void replayHistory(Conn conn) {
        try {
            List<ComProxyFrames.HistoryRing.Entry> snapshot = history.snapshot();
            for (ComProxyFrames.HistoryRing.Entry entry : snapshot) {
                conn.sendBinary(entry.bytes());
            }
            long dropped = history.dropped();
            if (dropped > 0) {
                conn.sendText("{\"c\":\"log\",\"missed\":" + dropped + "}");
            }
        } catch (IOException ignored) {
            log.debug("[com-proxy] 历史回放失败已忽略");
        }
    }

    /**
     * 向全部 Client 广播文本帧。
     *
     * @param text 文本
     */
    private void broadcastClients(String text) {
        for (Conn client : clients) {
            try {
                client.sendText(text);
            } catch (IOException e) {
                log.debug("[com-proxy] 广播 Client 失败已摘除: {}", e.getMessage());
                clients.remove(client);
                client.close(1006, "write failed");
            }
        }
    }

    /**
     * 向全部 Client 广播二进制帧。
     *
     * @param data 字节
     */
    private void broadcastClientsBinary(byte[] data) {
        byte[] frame = ComProxyFrames.binaryFrame(data);
        for (Conn client : clients) {
            // 二进制走有界队列：慢客户端只丢最旧帧并在排空后补 missed，不摘除、不拖读泵
            if (!client.offerFrame(frame, true) && !client.isOpen()) {
                log.debug("[com-proxy] 广播字节 Client 已关，摘除");
                clients.remove(client);
            }
        }
    }

    /**
     * 连接（服务端侧 Sink + 握手残留字节）。
     */
    private class Conn implements ComProxyFrames.Sink {

        /**
         * 连接标识
         */
        final String id = "c" + System.nanoTime();

        /**
         * 底层 Socket
         */
        final Socket socket;

        /**
         * 输出流（握手后赋值）
         */
        volatile OutputStream out;

        /**
         * 关闭标志（幂等）
         */
        final AtomicBoolean closed = new AtomicBoolean(false);

        /**
         * 是否持有控制权（接入时由服务器授予）。
         */
        volatile boolean controller;

        /**
         * 握手同段到达的残留字节（首帧可能与请求头同读到）。
         */
        byte[] leftover;

        /**
         * 出站队列（仅二进制帧；控制帧直写）。
         */
        final ComProxyFrames.OutboundQueue outbound = new ComProxyFrames.OutboundQueue(
                comConfig.getClientQueueFrames(), comConfig.getClientQueueBytes());

        /**
         * 写线程（握手完成后懒启动）。
         */
        volatile Thread writer;

        /**
         * 控制帧与队列帧共用的写锁（保证帧不交错）。
         */
        final Object writeLock = new Object();

        /**
         * 构造连接。
         *
         * @param socket 底层 Socket
         */
        Conn(Socket socket) {
            this.socket = socket;
        }

        /**
         * 写出一整帧（二进制广播走队列；控制帧直写）。已关返回 false 不抛，
         * 让广播侧能摘除慢/死连接而不是拖住串口读泵。
         *
         * @param frame 帧字节
         * @param queued 是否走出站队列（true=二进制帧）
         * @return 接受返回 true
         */
        boolean offerFrame(byte[] frame, boolean queued) {
            if (closed.get() || out == null) {
                return false;
            }
            if (!queued) {
                synchronized (writeLock) {
                    try {
                        out.write(frame);
                        out.flush();
                        return true;
                    } catch (IOException e) {
                        return false;
                    }
                }
            }
            ensureWriter();
            return outbound.offer(frame);
        }

        /**
         * 确保写线程已起（懒启动，握手后第一次入队时）。
         */
        private void ensureWriter() {
            if (writer != null) {
                return;
            }
            synchronized (this) {
                if (writer != null) {
                    return;
                }
                Thread t = new Thread(() -> {
                    try {
                        byte[] frame;
                        while ((frame = outbound.take()) != null) {
                            OutputStream os = out;
                            if (os == null) {
                                break;
                            }
                            synchronized (writeLock) {
                                os.write(frame);
                                os.flush();
                            }
                            long missed = outbound.takeDropped();
                            if (missed > 0) {
                                synchronized (writeLock) {
                                    os.write(ComProxyFrames.textFrame(
                                            "{\"c\":\"log\",\"missed\":" + missed + "}"));
                                    os.flush();
                                }
                            }
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } catch (IOException e) {
                        // 写失败由 close 收口
                    }
                }, "com-proxy-writer");
                t.setDaemon(true);
                writer = t;
                t.start();
            }
        }

        /**
         * 发送文本帧（控制帧直写，不进出站队列，避免审批/状态被背压丢弃）。
         *
         * @param text 文本
         * @throws IOException 写失败
         */
        @Override
        public void sendText(String text) throws IOException {
            if (!offerFrame(ComProxyFrames.textFrame(text), false)) {
                throw new IOException("websocket closed");
            }
        }

        /**
         * 发送二进制帧（入有界队列，慢客户端只丢最旧帧不拖读泵）。
         *
         * @param data 字节
         * @throws IOException 连接已关时抛出
         */
        @Override
        public void sendBinary(byte[] data) throws IOException {
            if (!offerFrame(ComProxyFrames.binaryFrame(data), true)) {
                throw new IOException("websocket closed");
            }
        }

        /**
         * 关闭连接。
         *
         * @param code   关闭码
         * @param reason 原因
         */
        @Override
        public void close(int code, String reason) {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            try {
                OutputStream os = out;
                if (os != null) {
                    synchronized (writeLock) {
                        os.write(ComProxyFrames.closeFrame(code, reason));
                        os.flush();
                    }
                }
            } catch (Exception ignored) {
                // 关闭 best-effort
            }
            outbound.close();
            try {
                socket.close();
            } catch (IOException ignored) {
                // 已关
            }
        }

        /**
         * 是否打开。
         *
         * @return 打开返回 true
         */
        @Override
        public boolean isOpen() {
            return !closed.get() && !socket.isClosed();
        }

        /**
         * 收口：Client 摘集合；Agent 下线通知。
         *
         * @param role 角色
         */
        void cleanup(String role) {
            closed.set(true);
            outbound.close();
            try {
                socket.close();
            } catch (IOException ignored) {
                // 已关
            }
            if ("client".equals(role)) {
                clients.remove(this);
                if (controllerConn == this) {
                    controllerConn = null;
                    controller = false;
                }
            } else if ("agent".equals(role)) {
                if (agentConn == this) {
                    handleAgentDown("closed");
                }
            }
        }
    }
}
