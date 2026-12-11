package com.chua.common.support.network.sync.netty;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.SyncServer;
import com.chua.common.support.network.server.SyncServerListener;
import com.chua.common.support.spi.annotations.Spi;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import com.chua.common.support.network.server.AbstractServer;

/**
 * 基于 Netty 的 WebSocket 同步服务端实现。
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi("netty-websocket")
public class NettyWebSocketSyncServer extends AbstractServer implements SyncServer {

    /**
     * 服务器Socket
    */
    private ServerSocket serverSocket;
    /**
     * 执行器
    */
    private ExecutorService executor;
    /**
     * Connections
    */
    private final List<Connection> connections = new CopyOnWriteArrayList<>();
    /**
     * 客户端
    */
    private final Map<String, Map<String, Object>> clients = new ConcurrentHashMap<>();
    /**
     * subscriptions
    */
    private final Map<String, Set<String>> subscriptions = new ConcurrentHashMap<>();
    /**
     * 监听器
    */
    private final List<SyncServerListener> listeners = Wraps.list();
    /**
     * connectionidseq
    */
    private final AtomicInteger connectionIdSeq = new AtomicInteger();

    /**
     * 创建 nettywebSocket同步服务端 实例
     * @param setting setting
     */
    public NettyWebSocketSyncServer(ServerSetting setting) {
        super(setting);
    }

    /**
     * 执行开始
    */
    @Override
    protected void doStart() {
        rejectStreamEncryption("WebSocket 实现未接 TLS，需要加密请用反向代理终结 TLS 或改用支持 wss 的实现");
        try {
            serverSocket = new ServerSocket();
            // backlog 用配置值：无参 bind 的默认 backlog 是 50，突发握手会直接丢 SYN
            // （实测 100 条并发建连只成 90 条）。JDK 版实现口径与此一致。
            serverSocket.bind(new InetSocketAddress(setting.getHost(), setting.getPort()),
                    setting.resolveBacklog(1024));
            // 回写实际端口：配置 port=0（随机端口）时，不回写就永远拿不到真实端口
            setting.setPort(serverSocket.getLocalPort());
            // WebSocket 是长连接。原实现是「0..200 的 SynchronousQueue + CallerRunsPolicy」：
            // 第 (max+1) 条连接的 handler 会由 accept 线程自己执行，accept 线程随即阻塞在
            // readFrames 上，之后所有新连接都进不来（实测 300 条并发长连接只接纳 200 条）。
            // 改为虚拟线程池：线程数与连接数解耦，一条连接只在有数据时占用调度。
            executor = Executors.newVirtualThreadPerTaskExecutor();
            executor.submit(this::acceptLoop);
        } catch (Exception e) {
            throw new RuntimeException("Netty WebSocket SyncServer 启动失败", e);
        }
    }

    /**
     * 执行停止
    */
    @Override
    protected void doStop() {
        if (serverSocket != null && !serverSocket.isClosed()) {
            try {
                serverSocket.close();
            } catch (IOException e) {
                // ignore
            }
        }
        for (Connection c : connections) {
            try {
                c.close();
            } catch (IOException e) {
                // ignore
            }
        }
        connections.clear();
        if (executor != null) {
            executor.shutdownNow();
        }
        clients.clear();
        subscriptions.clear();
    }

    /**
     * 发布
    */
    @Override
    public void publish(String topic, Object message) {
        String payload = topic + ":" + message.toString();
        for (Connection conn : connections) {
            try {
                synchronized (conn) {
                    conn.send(payload);
                }
            } catch (Exception e) {
                // ignore
            }
        }
    }

    /**
     * 发送
    */
    @Override
    public void send(String clientId, String topic, Object message) {
        String payload = topic + ":" + message.toString();
        for (Connection conn : connections) {
            if (clientId.equals(conn.sessionId)) {
                try {
                    synchronized (conn) {
                        conn.send(payload);
                    }
                } catch (Exception e) {
                    // ignore
                }
                break;
            }
        }
    }

    /**
     * 获取连接客户端
    */
    @Override
    public List<String> getConnectedClients() {
        return Wraps.list(clients.keySet());
    }

    /**
     * 获取客户端metadata
    */
    @Override
    public Map<String, Object> getClientMetadata(String clientId) {
        Map<String, Object> meta = clients.get(clientId);
        return meta != null ? Collections.unmodifiableMap(meta) : Collections.emptyMap();
    }

    /**
     * 添加监听器
    */
    @Override
    public void addListener(SyncServerListener listener) {
        listeners.add(listener);
    }

    /**
     * 移除监听器
    */
    @Override
    public void removeListener(SyncServerListener listener) {
        listeners.remove(listener);
    }

    /**
     * 获取协议类型
    */
    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.WS;
    }

    /**
     * accept循环
    */
    private void acceptLoop() {
        while (!serverSocket.isClosed() && !Thread.currentThread().isInterrupted()) {
            try {
                Socket socket = serverSocket.accept();
                var conn = new Connection(socket);
                connections.add(conn);
                String sessionId = "netty-ws-" + connectionIdSeq.incrementAndGet();
                conn.sessionId = sessionId;
                clients.put(sessionId, Wraps.map());
                notifyListener(l -> l.onClientConnected(sessionId, clients.get(sessionId)));
                executor.submit(() -> handleConnection(conn));
            } catch (IOException e) {
                if (serverSocket.isClosed()) {
                    break;
                }
            }
        }
    }

    /**
     * 处理Connection
     *
     * @param conn conn
     */
    private void handleConnection(Connection conn) {
        try {
            if (!performHandshake(conn)) {
                closeConnection(conn);
                return;
            }
            readFrames(conn);
        } catch (IOException e) {
            // ignore
        } finally {
            closeConnection(conn);
        }
    }

    /**
     * 执行handshake
     * @param conn conn
     * @return 执行handshake的结果
     * @throws IOException 异常
    */
    private boolean performHandshake(Connection conn) throws IOException {
        InputStream in = conn.socket.getInputStream();
        var reqBuf = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int read = in.read(buf);
        if (read <= 0) {
            return false;
        }
        reqBuf.write(buf, 0, read);
        String request = reqBuf.toString(StandardCharsets.UTF_8.name());
        String key = null;
        for (String line : request.split("\r\n")) {
            if (line.toLowerCase().startsWith("sec-websocket-key:")) {
                key = line.substring(line.indexOf(":") + 1).trim();
                break;
            }
        }
        if (key == null) {
            return false;
        }
        String accept;
        try {
            accept = computeWebSocketAccept(key);
        } catch (Exception e) {
            throw new RuntimeException("WebSocket 握手失败", e);
        }
        String response = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + accept + "\r\n"
                + "\r\n";
        conn.out.write(response.getBytes(StandardCharsets.US_ASCII));
        conn.out.flush();
        return true;
    }

    /**
     * 读取帧
     * @param conn conn
     * @return 返回值
     * @throws IOException 异常
    */
    private void readFrames(Connection conn) throws IOException {
        InputStream in = conn.socket.getInputStream();
        while (!conn.socket.isClosed() && !Thread.currentThread().isInterrupted()) {
            int b0 = in.read();
            if (b0 < 0) {
                break;
            }
            boolean fin = (b0 & 0x80) != 0;
            int opcode = b0 & 0x0F;
            int b1 = in.read();
            if (b1 < 0) {
                break;
            }
            boolean masked = (b1 & 0x80) != 0;
            int length = b1 & 0x7F;
            if (length == 126) {
                length = (in.read() << 8) | (in.read());
            } else if (length == 127) {
                // RFC 6455：127 后面跟的是 8 字节（64 位）长度。原来只读 4 字节，
                // 读到的是高位全 0 的那 4 个字节，长度被解析成 0，大帧永远收不到。
                length = 0;
                for (int i = 0; i < 8; i++) {
                    length = (length << 8) | in.read();
                }
            }
            byte[] maskKey = new byte[4];
            if (masked) {
                in.read(maskKey);
            }
            byte[] payload = new byte[length];
            int off = 0;
            while (off < length) {
                int r = in.read(payload, off, length - off);
                if (r < 0) {
                    break;
                }
                off += r;
            }
            if (masked) {
                for (int i = 0; i < payload.length; i++) {
                    payload[i] ^= maskKey[i % 4];
                }
            }
            if (opcode == 0x8) {
                break;
            }
            if (opcode == 0x1 || opcode == 0x2) {
                String text = new String(payload, StandardCharsets.UTF_8);
                String topic = "default";
                String body = text;
                int idx = text.indexOf(':');
                if (idx > 0) {
                    topic = text.substring(0, idx);
                    body = text.substring(idx + 1);
                }
                String finalBody = body;
                String finalTopic = topic;
                if ("register".equals(finalTopic)) {
                    // 传输层注册握手：把临时会话 id（netty-ws-N）重键到真实 clientId，
                    // 之后 send(clientId) / getConnectedClients() / 掉线回收都按真实 id 路由
                    // （与 WebSocketSyncServer、TCP/UDP 传输同口径；缺了它客户端注册帧会被
                    //  当成普通业务消息投给监听器，服务端只能按临时 id 寻址）
                    registerConnection(conn, finalBody);
                    continue;
                }
                notifyListener(l -> l.onMessage(conn.sessionId, finalTopic, finalBody));
            }
        }
    }

    /**
     * 登记 WebSocket 客户端身份：把会话重键到真实 clientId 并回执 {@code registered}。
     *
     * @param conn     连接
     * @param clientId 客户端标识（空则忽略）
     */
    private void registerConnection(Connection conn, String clientId) {
        if (clientId == null) {
            return;
        }
        String id = clientId.trim();
        if (id.isEmpty()) {
            return;
        }
        String old = conn.sessionId;
        if (!id.equals(old)) {
            if (clients.remove(old) != null) {
                subscriptions.values().forEach(set -> set.remove(old));
            }
            conn.sessionId = id;
        }
        clients.putIfAbsent(id, Wraps.map());
        try {
            synchronized (conn) {
                conn.send("registered:" + id);
            }
        } catch (Exception ignored) {
            // 回执失败不影响注册结果，客户端下次心跳会重发
        }
        notifyListener(l -> l.onClientConnected(id, clients.get(id)));
    }

    /**
     * computewebSocketaccept
     * @param key 键
     * @return computewebSocketaccept的结果
     * @throws Exception 异常
    */
    private String computeWebSocketAccept(String key) throws Exception {
        String combined = key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        byte[] digest = md.digest(combined.getBytes(StandardCharsets.US_ASCII));
        return Base64.getEncoder().encodeToString(digest);
    }

    /**
     * 构建文本帧
     *
     * <p>协议规定：仅客户端帧需掩码（masked），服务端帧<b>必须无掩码</b>。
     * 原实现给服务端帧也加了随机掩码，标准客户端（浏览器等）校验到掩码位后会直接以
     * 1006 关闭连接。</p>
     *
     * @param payload payload
     * @return 构建文本帧的结果
     * @throws Exception 异常
    */
    private static byte[] buildTextFrame(String payload) throws Exception {
        byte[] data = payload.getBytes(StandardCharsets.UTF_8);
        var out = new ByteArrayOutputStream();
        out.write(0x81);
        if (data.length <= 125) {
            out.write(data.length);
        } else if (data.length <= 65535) {
            out.write(126);
            out.write((data.length >> 8) & 0xFF);
            out.write(data.length & 0xFF);
        } else {
            out.write(127);
            for (int i = 7; i >= 0; i--) {
                out.write((int) ((data.length >> (8 * i)) & 0xFF));
            }
        }
        // 服务端帧不掩码：仅客户端帧需掩码，加了掩码标准客户端会以 1006 关闭连接
        out.write(data);
        return out.toByteArray();
    }

    /**
     * 关闭Connection
     *
     * @param conn conn
     */
    private void closeConnection(Connection conn) {
        try {
            conn.close();
        } catch (IOException e) {
            // ignore
        }
        connections.remove(conn);
        String sessionId = conn.sessionId;
        clients.remove(sessionId);
        subscriptions.values().forEach(set -> set.remove(sessionId));
        notifyListener(l -> l.onClientDisconnected(sessionId));
    }

    /**
     * 通知监听器
     *
     * @param action 动作
     */
    private void notifyListener(java.util.function.Consumer<SyncServerListener> action) {
        for (SyncServerListener listener : listeners) {
            try {
                action.accept(listener);
            } catch (Exception e) {
                // ignore
    /**
     * Connection类。
     *
     * @author CH
     * @since 4.0.0
     */
            }
        }
    }

    private static class Connection {
        Socket socket; // Socket
        OutputStream out; // 出
        String sessionId; // 会话标识

        /**
         * Connection
         * @param socket 参数
         * @return 返回值
        */
        Connection(Socket socket) {
            this.socket = socket;
            try {
                this.out = socket.getOutputStream();
            } catch (IOException e) {
                throw new RuntimeException("获取 Socket 输出流失败: " + e.getMessage(), e);
            }
        }

        void send(String payload) throws Exception {
            byte[] frame = buildTextFrame(payload);
            out.write(frame);
            out.flush();
        }

        void close() throws IOException {
            if (socket != null && !socket.isClosed()) {
                socket.close();
            }
        }
    }}