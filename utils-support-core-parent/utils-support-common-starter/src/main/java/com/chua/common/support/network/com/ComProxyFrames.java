package com.chua.common.support.network.com;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 串口代理（ComProxy）帧工具：出站 WebSocket 拼帧与最小 JSON 读写。
 *
 * <p>服务端帧与既有 {@code JdkWebSocketServer} 同口径（服务器不掩码）；客户端帧
 * 必须掩码（RFC 6455），这里用 JDK {@link WebSocket} 发文本/二进制，掩码由 JDK 处理。</p>
 *
 * <p>JSON 只做本契约需要的字段拼装与读取（{@code c} 命令名、整型/布尔字段），
 * 不引入 Jackson 依赖——utils-common 本层保持零 Spring、轻依赖。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public final class ComProxyFrames {

    /**
     * 工具类不实例化。
     */
    private ComProxyFrames() {
    }

    /**
     * 构建服务端文本帧（不掩码）。
     *
     * @param payload UTF-8 文本
     * @return 完整帧字节
     */
    public static byte[] textFrame(String payload) {
        return frame(0x1, payload.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 构建服务端二进制帧（不掩码）。
     *
     * @param payload 原始字节
     * @return 完整帧字节
     */
    public static byte[] binaryFrame(byte[] payload) {
        return frame(0x2, payload == null ? new byte[0] : payload);
    }

    /**
     * 构建服务端关闭帧（不掩码）。
     *
     * @param code   关闭码（如 4401 鉴权失败用 1008）
     * @param reason 原因文本
     * @return 完整帧字节
     */
    public static byte[] closeFrame(int code, String reason) {
        byte[] text = reason == null ? new byte[0] : reason.getBytes(StandardCharsets.UTF_8);
        byte[] payload = new byte[2 + text.length];
        payload[0] = (byte) ((code >> 8) & 0xFF);
        payload[1] = (byte) (code & 0xFF);
        System.arraycopy(text, 0, payload, 2, text.length);
        return frame(0x8, payload);
    }

    /**
     * 按操作码构建服务端帧。
     *
     * @param opcode 操作码
     * @param data   负载
     * @return 帧字节
     */
    public static byte[] frame(int opcode, byte[] data) {
        int headerLen = data.length < 126 ? 2 : (data.length <= 0xFFFF ? 4 : 10);
        byte[] frame = new byte[headerLen + data.length];
        frame[0] = (byte) (0x80 | opcode);
        int pos;
        if (data.length < 126) {
            frame[1] = (byte) data.length;
            pos = 2;
        } else if (data.length <= 0xFFFF) {
            frame[1] = (byte) 126;
            frame[2] = (byte) ((data.length >> 8) & 0xFF);
            frame[3] = (byte) (data.length & 0xFF);
            pos = 4;
        } else {
            frame[1] = (byte) 127;
            pos = 10;
            for (int i = 0; i < 8; i++) {
                frame[2 + i] = (byte) (((long) data.length >> (56 - i * 8)) & 0xFF);
            }
        }
        System.arraycopy(data, 0, frame, pos, data.length);
        return frame;
    }

    /**
     * 转义 JSON 字符串内容（不含外层引号）。
     *
     * @param value 原始字符串
     * @return 转义后内容
     */
    public static String escape(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (ch < 0x20) {
                        sb.append(String.format("\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
                }
            }
        }
        return sb.toString();
    }

    /**
     * 读取字符串字段（{@code "key":"value"}），未找到返回 null。
     *
     * @param json JSON 文本
     * @param key  字段名
     * @return 字段值
     */
    public static String readString(String json, String key) {
        int idx = json.indexOf('"' + key + '"');
        if (idx < 0) {
            return null;
        }
        int colon = json.indexOf(':', idx);
        if (colon < 0) {
            return null;
        }
        int pos = colon + 1;
        while (pos < json.length() && (json.charAt(pos) == ' ' || json.charAt(pos) == '\t')) {
            pos++;
        }
        if (pos >= json.length() || json.charAt(pos) != '"') {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        pos++;
        while (pos < json.length()) {
            char ch = json.charAt(pos++);
            if (ch == '"') {
                break;
            }
            if (ch == '\\' && pos < json.length()) {
                char nxt = json.charAt(pos++);
                switch (nxt) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'u' -> {
                        if (pos + 4 <= json.length()) {
                            sb.append((char) Integer.parseInt(json.substring(pos, pos + 4), 16));
                            pos += 4;
                        }
                    }
                    default -> sb.append(nxt);
                }
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    /**
     * 读取整数字段。
     *
     * @param json JSON 文本
     * @param key  字段名
     * @param def  缺省值
     * @return 字段值
     */
    public static long readLong(String json, String key, long def) {
        int idx = json.indexOf('"' + key + '"');
        if (idx < 0) {
            return def;
        }
        int colon = json.indexOf(':', idx);
        if (colon < 0) {
            return def;
        }
        int pos = colon + 1;
        while (pos < json.length() && (json.charAt(pos) == ' ' || json.charAt(pos) == '\t')) {
            pos++;
        }
        int end = pos;
        if (end < json.length() && json.charAt(end) == '-') {
            end++;
        }
        while (end < json.length() && Character.isDigit(json.charAt(end))) {
            end++;
        }
        if (end == pos) {
            return def;
        }
        try {
            return Long.parseLong(json.substring(pos, end));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /**
     * 读取布尔字段（{@code true} / {@code false} / 0 / 1 均识别）。
     *
     * @param json JSON 文本
     * @param key  字段名
     * @param def  缺省值
     * @return 字段值
     */
    public static boolean readBoolean(String json, String key, boolean def) {
        String value = readRaw(json, key);
        if (value == null) {
            return def;
        }
        value = value.trim();
        return "true".equals(value) || "1".equals(value);
    }

    /**
     * 读取字段原始字面量（公开版，Agent 控制分发用）。
     *
     * @param json JSON 文本
     * @param key  字段名
     * @return 原始字面量，未找到返回 null
     */
    public static String readRawPublic(String json, String key) {
        return readRaw(json, key);
    }

    /**
     * 读取字段原始字面量（不含引号内容）。
     *
     * @param json JSON 文本
     * @param key  字段名
     * @return 原始字面量
     */
    private static String readRaw(String json, String key) {
        int idx = json.indexOf('"' + key + '"');
        if (idx < 0) {
            return null;
        }
        int colon = json.indexOf(':', idx);
        if (colon < 0) {
            return null;
        }
        int pos = colon + 1;
        while (pos < json.length() && (json.charAt(pos) == ' ' || json.charAt(pos) == '\t')) {
            pos++;
        }
        int end = pos;
        while (end < json.length() && ",}] \t\r\n".indexOf(json.charAt(end)) < 0) {
            end++;
        }
        return json.substring(pos, end);
    }

    /**
     * 签发 Client 短时票据：{@code exp.base64url(hmac(secret, nodeId|exp))}。
     *
     * <p>票据只证明“管理端刚签发过”，不回传节点密钥；服务端常数时间比对签名并判过期，
     * Agent 令牌与本票据互不替代。有效期 {@link ComProxyConfig#CLIENT_TICKET_TTL_MS}。</p>
     *
     * @param secret 节点密钥（com-proxy 为 token，com 为节点派生密钥）
     * @param nodeId 节点标识
     * @param nowMs  当前毫秒
     * @return 票据串
     */
    public static String issueTicket(String secret, long nodeId, long nowMs) {
        long exp = nowMs + ComProxyConfig.CLIENT_TICKET_TTL_MS;
        String payload = nodeId + "|" + exp;
        String sig = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(hmac(secret, payload));
        return exp + "." + sig;
    }

    /**
     * 校验 Client 票据：签名一致且未过期（常数时间比对）。
     *
     * @param secret 节点密钥
     * @param nodeId 期望节点标识
     * @param ticket 客户端票据
     * @param nowMs  当前毫秒
     * @return 有效返回 true
     */
    public static boolean validTicket(String secret, long nodeId, String ticket, long nowMs) {
        if (secret == null || secret.isBlank() || ticket == null || ticket.isBlank()) {
            return false;
        }
        int dot = ticket.indexOf('.');
        if (dot <= 0 || dot == ticket.length() - 1) {
            return false;
        }
        long exp;
        try {
            exp = Long.parseLong(ticket.substring(0, dot));
        } catch (NumberFormatException e) {
            return false;
        }
        if (exp < nowMs) {
            return false;
        }
        byte[] expected = hmac(secret, nodeId + "|" + exp);
        byte[] actual;
        try {
            actual = Base64.getUrlDecoder().decode(ticket.substring(dot + 1));
        } catch (IllegalArgumentException e) {
            return false;
        }
        return MessageDigest.isEqual(expected, actual);
    }

    /**
     * HMAC-SHA256 签名。
     *
     * @param secret 密钥
     * @param payload 待签内容
     * @return 签名字节
     */
    private static byte[] hmac(String secret, String payload) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(
                    secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("票据签名失败: " + e.getMessage(), e);
        }
    }

    /**
     * 串口历史环形缓冲：按字节总量封顶（缺省 1 MiB），Client 接入时回放。
     *
     * <p>只存 RX 二进制（串口 -> Client 方向），TX 不回放；{@code count} 为已丢弃帧数，
     * 回放帧序严格按序号递增，前端据此显示“有 N 帧未保留”。</p>
     */
    public static final class HistoryRing {

        /**
         * 缺省字节上限。
         */
        public static final int DEFAULT_MAX_BYTES = 1024 * 1024;

        /**
         * 单条记录。
         */
        public record Entry(long seq, byte[] bytes) {
        }

        /**
         * 字节上限
         */
        private final int maxBytes;

        /**
         * 环形队列
         */
        private final Deque<Entry> entries = new ArrayDeque<>();

        /**
         * 已缓冲字节数
         */
        private int buffered;

        /**
         * 已丢弃帧数
         */
        private final AtomicLong dropped = new AtomicLong(0);

        /**
         * 序号发生器
         */
        private final AtomicLong seq = new AtomicLong(0);

        /**
         * 构造环形缓冲。
         *
         * @param maxBytes 字节上限（&lt;=0 回落缺省）
         */
        public HistoryRing(int maxBytes) {
            this.maxBytes = maxBytes > 0 ? maxBytes : DEFAULT_MAX_BYTES;
        }

        /**
         * 追加一帧 RX 字节。
         *
         * @param bytes 字节
         */
        public synchronized void append(byte[] bytes) {
            if (bytes == null || bytes.length == 0) {
                return;
            }
            byte[] copy = bytes.clone();
            while (buffered + copy.length > maxBytes && !entries.isEmpty()) {
                Entry old = entries.pollFirst();
                buffered -= old.bytes().length;
                dropped.incrementAndGet();
            }
            if (copy.length > maxBytes) {
                // 单帧超上限：只留尾部可容纳部分
                copy = java.util.Arrays.copyOfRange(copy, copy.length - maxBytes, copy.length);
            }
            entries.addLast(new Entry(seq.incrementAndGet(), copy));
            buffered += copy.length;
        }

        /**
         * 回放快照（按序号升序的副本列表）。
         *
         * @return 条目列表
         */
        public synchronized List<Entry> snapshot() {
            return new ArrayList<>(entries);
        }

        /**
         * 已丢弃帧数。
         *
         * @return 丢弃数
         */
        public long dropped() {
            return dropped.get();
        }
    }

    /**
     * 有界出站队列（慢客户端背压，与 {@link HistoryRing} 同属串口帧缓冲）。
     *
     * <p>单连接一个写线程顺序落盘：读泵只入队不阻塞在 socket 上；队列超限时丢弃
     * 最旧的二进制帧并计数，计数经 {@link #takeDropped()} 取走后由发送方补发
     * {@code log missed}。文本控制帧走直写路径，不进队列丢弃。</p>
     */
    public static final class OutboundQueue {

        /**
         * 待发二进制帧（已拼好的完整 WS 帧）。
         */
        private final java.util.ArrayDeque<byte[]> frames = new java.util.ArrayDeque<>();

        /**
         * 队列内总字节。
         */
        private long queuedBytes;

        /**
         * 丢弃计数（清零后由发送方消费）。
         */
        private final AtomicLong dropped = new AtomicLong(0);

        /**
         * 帧数上限。
         */
        private final int maxFrames;

        /**
         * 字节上限。
         */
        private final int maxBytes;

        /**
         * 队列关闭标志。
         */
        private boolean closed;

        /**
         * 构造队列。
         *
         * @param maxFrames 帧数上限
         * @param maxBytes 字节上限
         */
        public OutboundQueue(int maxFrames, int maxBytes) {
            this.maxFrames = maxFrames > 0 ? maxFrames : ComProxyConfig.DEFAULT_CLIENT_QUEUE_FRAMES;
            this.maxBytes = maxBytes > 0 ? maxBytes : ComProxyConfig.DEFAULT_CLIENT_QUEUE_BYTES;
        }

        /**
         * 入队一帧二进制；超限丢最旧帧并计数，不阻塞调用方。
         *
         * @param frame 完整 WS 帧字节
         * @return 入队返回 true；单帧本身超过字节上限直接丢弃返回 false
         */
        public synchronized boolean offer(byte[] frame) {
            if (closed || frame == null || frame.length == 0) {
                return false;
            }
            if (frame.length > maxBytes) {
                dropped.incrementAndGet();
                return false;
            }
            while (!frames.isEmpty()
                    && (frames.size() + 1 > maxFrames || queuedBytes + frame.length > maxBytes)) {
                byte[] oldest = frames.pollFirst();
                queuedBytes -= oldest.length;
                dropped.incrementAndGet();
            }
            frames.addLast(frame);
            queuedBytes += frame.length;
            notifyAll();
            return true;
        }

        /**
         * 取下一帧（阻塞到关闭或有帧）。
         *
         * @return 帧字节；队列已关且无帧时返回 null
         * @throws InterruptedException 中断
         */
        public synchronized byte[] take() throws InterruptedException {
            while (frames.isEmpty()) {
                if (closed) {
                    return null;
                }
                wait();
            }
            byte[] frame = frames.pollFirst();
            queuedBytes -= frame.length;
            return frame;
        }

        /**
         * 取走并清零丢弃计数。
         *
         * @return 丢弃数
         */
        public long takeDropped() {
            return dropped.getAndSet(0);
        }

        /**
         * 当前队列帧数。
         *
         * @return 帧数
         */
        public synchronized int size() {
            return frames.size();
        }

        /**
         * 关闭队列（唤醒等待中的写线程）。
         */
        public synchronized void close() {
            closed = true;
            frames.clear();
            queuedBytes = 0;
            notifyAll();
        }
    }

    /**
     * 出站 WebSocket 连接抽象：代理与 Agent 共用同一发送面。
     *
     * <p>服务端连接走原始帧写（见 {@code ComProxyServer.Conn}），
     * 客户端连接走 JDK {@link WebSocket}（自带掩码与分片重组）。</p>
     */
    public interface Sink {

        /**
         * 发送文本帧（JSON 控制）。
         *
         * @param text 文本
         * @throws IOException 发送失败
         */
        void sendText(String text) throws IOException;

        /**
         * 发送二进制帧（串口字节）。
         *
         * @param data 字节
         * @throws IOException 发送失败
         */
        void sendBinary(byte[] data) throws IOException;

        /**
         * 关闭连接。
         *
         * @param code   关闭码
         * @param reason 原因
         */
        void close(int code, String reason);

        /**
         * 是否仍打开。
         *
         * @return 打开返回 true
         */
        boolean isOpen();
    }

    /**
     * JDK WebSocket 适配为 {@link Sink}（Agent 出站连接用）。
     */
    public static final class JdkSink implements Sink {

        /**
         * 底层连接
         */
        private final WebSocket socket;

        /**
         * 关闭标志
         */
        private final AtomicBoolean closed = new AtomicBoolean(false);

        /**
         * 构造适配器。
         *
         * @param socket JDK WebSocket
         */
        public JdkSink(WebSocket socket) {
            this.socket = socket;
        }

        /**
         * 发送文本帧。
         *
         * @param text 文本
         * @throws IOException 发送失败
         */
        @Override
        public void sendText(String text) throws IOException {
            if (!isOpen()) {
                throw new IOException("websocket closed");
            }
            socket.sendText(text, true).join();
        }

        /**
         * 发送二进制帧。
         *
         * @param data 字节
         * @throws IOException 发送失败
         */
        @Override
        public void sendBinary(byte[] data) throws IOException {
            if (!isOpen()) {
                throw new IOException("websocket closed");
            }
            socket.sendBinary(ByteBuffer.wrap(data), true).join();
        }

        /**
         * 关闭连接。
         *
         * @param code   关闭码
         * @param reason 原因
         */
        @Override
        public void close(int code, String reason) {
            if (closed.compareAndSet(false, true)) {
                try {
                    socket.sendClose(code, reason == null ? "" : reason);
                } catch (Exception ignored) {
                    // 关闭失败不重试，底层连接回收负责兜底
                }
            }
        }

        /**
         * 是否仍打开。
         *
         * @return 打开返回 true
         */
        @Override
        public boolean isOpen() {
            return !closed.get() && !socket.isInputClosed() && !socket.isOutputClosed();
        }
    }

    /**
     * 创建出站 WebSocket 并适配为 {@link Sink}。
     *
     * @param url 连接地址
     * @return Sink
     * @throws IOException 连接失败
     */
    public static Sink connect(String url) throws IOException {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        try {
            WebSocket socket = client.newWebSocketBuilder()
                    .buildAsync(URI.create(url), new WebSocket.Listener() {
                    })
                    .join();
            return new JdkSink(socket);
        } catch (Exception e) {
            throw new IOException("websocket connect failed: " + e.getMessage(), e);
        }
    }

    /**
     * 等待文本帧到达（Agent 读循环用，基于 JDK WebSocket Listener 桥接）。
     *
     * <p>故意非 final：PC 侧 ComAgent 直接继承本类作为 Listener，复用同一套队列。</p>
     */
    public static class TextPump implements WebSocket.Listener {

        /**
         * 待读文本队列
         */
        private final java.util.concurrent.BlockingQueue<String> texts =
                new java.util.concurrent.LinkedBlockingQueue<>();

        /**
         * 待读二进制队列
         */
        private final java.util.concurrent.BlockingQueue<byte[]> binaries =
                new java.util.concurrent.LinkedBlockingQueue<>();

        /**
         * 关闭标志
         */
        private volatile boolean closed;

        /**
         * 文本拼装缓冲（分片重组）。
         */
        private final StringBuilder textBuf = new StringBuilder();

        /**
         * 二进制拼装缓冲（分片重组）。
         */
        private final java.io.ByteArrayOutputStream binBuf = new java.io.ByteArrayOutputStream();

        /**
         * 连接监听器集合（与队列同源同序分发）。
         */
        private final java.util.List<ConnectorListener> connectorListeners = new java.util.concurrent.CopyOnWriteArrayList<>();

        /**
         * 数据监听器集合（与队列同源同序分发）。
         */
        private final java.util.List<DataListener> dataListeners = new java.util.concurrent.CopyOnWriteArrayList<>();

        /**
         * 注册连接监听器。</p>
         *
         * @param listener 监听器
         * @return 取消订阅句柄
         */
        public reactor.core.Disposable addConnectorListener(ConnectorListener listener) {
            if (listener == null) {
                return () -> { };
            }
            connectorListeners.add(listener);
            return () -> connectorListeners.remove(listener);
        }

        /**
         * 注册数据监听器。</p>
         *
         * @param listener 监听器
         * @return 取消订阅句柄
         */
        public reactor.core.Disposable addDataListener(DataListener listener) {
            if (listener == null) {
                return () -> { };
            }
            dataListeners.add(listener);
            return () -> dataListeners.remove(listener);
        }

        /**
         * 安全触发连接回调（单监听器异常隔离）。</p>
         */
        private void fireConnected() {
            for (ConnectorListener listener : connectorListeners) {
                try {
                    listener.onConnected();
                } catch (Throwable ignored) {
                    // 单监听器异常隔离
                }
            }
        }

        /**
         * 安全触发断开回调。</p>
         */
        private void fireDisconnected(int code, String reason) {
            for (ConnectorListener listener : connectorListeners) {
                try {
                    listener.onDisconnected(code, reason);
                } catch (Throwable ignored) {
                    // 单监听器异常隔离
                }
            }
        }

        /**
         * 安全触发连接失败回调。</p>
         */
        private void fireConnectFailed(Throwable error) {
            for (ConnectorListener listener : connectorListeners) {
                try {
                    listener.onConnectFailed(error);
                } catch (Throwable ignored) {
                    // 单监听器异常隔离
                }
            }
        }

        /**
         * 分发数据回调（状态/信号/错误/日志/审批/回执/控制/原始字节）。</p>
         */
        private void dispatchData(String text, byte[] binary) {
            if (binary != null) {
                byte[] copy = binary.clone();
                for (DataListener listener : dataListeners) {
                    try {
                        listener.onData(copy);
                    } catch (Throwable ignored) {
                        // 单监听器异常隔离
                    }
                }
                return;
            }
            String command = ComProxyFrames.readString(text, "c");
            if (command == null || "__closed".equals(command)) {
                return;
            }
            for (DataListener listener : dataListeners) {
                try {
                    switch (command) {
                        case "state" -> listener.onState(
                                ComProxyFrames.readString(text, "state"),
                                ComProxyFrames.readString(text, "error"), text);
                        case "signals" -> listener.onSignals(text);
                        case "error" -> listener.onError(
                                ComProxyFrames.readString(text, "code"),
                                ComProxyFrames.readString(text, "msg"), text);
                        case "log" -> listener.onLog(text);
                        case "approval" -> listener.onApproval(text);
                        case "approved" -> listener.onApproved(text);
                        case "control" -> listener.onControl(
                                ComProxyFrames.readBoolean(text, "controller", false), text);
                        case "params" -> listener.onParams(text);
                        case "ports" -> listener.onPorts(text);
                        default -> listener.onData(text.getBytes(StandardCharsets.UTF_8));
                    }
                } catch (Throwable ignored) {
                    // 单监听器异常隔离
                }
            }
        }

        /**
         * 收到文本分片。
         *
         * @param webSocket 连接
         * @param data      分片文本
         * @param last      是否末片
         * @return 完成阶段
         */
        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            textBuf.append(data);
            if (last) {
                String completed = textBuf.toString();
                texts.offer(completed);
                textBuf.setLength(0);
                dispatchData(completed, null);
            }
            return WebSocket.Listener.super.onText(webSocket, data, last);
        }

        /**
         * 收到二进制分片。
         *
         * @param webSocket 连接
         * @param data      分片字节
         * @param last      是否末片
         * @return 完成阶段
         */
        @Override
        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            byte[] chunk = new byte[data.remaining()];
            data.get(chunk);
            binBuf.write(chunk, 0, chunk.length);
            if (last) {
                byte[] completed = binBuf.toByteArray();
                binaries.offer(completed);
                binBuf.reset();
                dispatchData(null, completed);
            }
            return WebSocket.Listener.super.onBinary(webSocket, data, last);
        }

        /**
         * 连接建立（桥接到连接监听器）。
         *
         * @param webSocket 连接
         * @return 完成阶段
         */
        @Override
        public void onOpen(WebSocket webSocket) {
            fireConnected();
            WebSocket.Listener.super.onOpen(webSocket);
        }

        /**
         * 连接关闭。
         *
         * @param webSocket 连接
         * @param statusCode 关闭码
         * @param reason     原因
         * @return 完成阶段
         */
        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closed = true;
            texts.offer("{\"c\":\"__closed\",\"code\":" + statusCode + "}");
            fireDisconnected(statusCode, reason);
            return WebSocket.Listener.super.onClose(webSocket, statusCode, reason);
        }

        /**
         * 传输错误。
         *
         * @param webSocket 连接
         * @param error     错误
         */
        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            closed = true;
            texts.offer("{\"c\":\"__closed\",\"code\":1006}");
            fireConnectFailed(error);
            fireDisconnected(1006, error == null ? "websocket error" : error.getMessage());
        }

        /**
         * 取下一个文本帧（阻塞等待）。
         *
         * @return 文本帧
         * @throws InterruptedException 中断
         */
        public String takeText() throws InterruptedException {
            return texts.take();
        }

        /**
         * 取下一个文本帧（带超时）。
         *
         * @param timeoutMs 超时毫秒
         * @return 文本帧，超时返回 null
         * @throws InterruptedException 中断
         */
        public String pollText(long timeoutMs) throws InterruptedException {
            return texts.poll(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        }

        /**
         * 取下一个二进制帧（阻塞等待）。
         *
         * @return 二进制帧
         * @throws InterruptedException 中断
         */
        public byte[] takeBinary() throws InterruptedException {
            return binaries.take();
        }

        /**
         * 取下一个二进制帧（带超时）。
         *
         * @param timeoutMs 超时毫秒
         * @return 二进制帧，超时返回 null
         * @throws InterruptedException 中断
         */
        public byte[] pollBinary(long timeoutMs) throws InterruptedException {
            return binaries.poll(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        }

        /**
         * 是否已关闭。
         *
         * @return 关闭返回 true
         */
        public boolean isClosed() {
            return closed;
        }
    }
}
