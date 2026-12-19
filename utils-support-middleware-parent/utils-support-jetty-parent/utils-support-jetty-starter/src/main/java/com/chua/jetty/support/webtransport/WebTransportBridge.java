package com.chua.jetty.support.webtransport;

import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * WebTransport 本地桥。
 *
 * <p>HTTP/3 引擎以独立进程运行（Jetty 12.1 的 HTTP/3 模块没有 WebTransport 帧层，
 * 详见模块 README §6）；本类在回环地址上监听一条 TCP 长连接，引擎连上来之后
 * 双方用**行协议**交换会话事件，Java 侧不接触 QUIC/HTTP/3 细节。</p>
 *
 * <p>行协议（UTF-8，一行一条，字段以单个空格分隔，二进制一律 Base64，空字段写 {@code -}）：
 * <pre>
 * 引擎 → Java：OPEN &lt;sid&gt; &lt;peer&gt; &lt;origin&gt;
 *              MSG  &lt;sid&gt; &lt;payload&gt;
 *              CLOSE &lt;sid&gt; &lt;code&gt; &lt;reason&gt;
 * Java → 引擎：SEND &lt;sid&gt; &lt;payload&gt;
 *              CLOSE &lt;sid&gt; &lt;code&gt; &lt;reason&gt;
 *              REJECT &lt;sid&gt;
 * </pre>
 * </p>
 *
 * <p>安全：只绑定回环地址；不监听公网，不承载业务鉴权（会话准入由引擎侧的 Origin 校验与宿主决定）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public final class WebTransportBridge implements AutoCloseable {

    /**
     * 引擎事件：会话建立
     */
    private static final String EVENT_OPEN = "OPEN";

    /**
     * 引擎事件：消息
     */
    private static final String EVENT_MSG = "MSG";

    /**
     * 引擎事件：会话关闭
     */
    private static final String EVENT_CLOSE = "CLOSE";

    /**
     * Java 命令：发送
     */
    private static final String CMD_SEND = "SEND";

    /**
     * Java 命令：会话超限
     */
    private static final String CMD_REJECT = "REJECT";

    /**
     * 空字段占位
     */
    private static final String EMPTY_FIELD = "-";

    /**
     * 行字段分隔符
     */
    private static final String FIELD_SEPARATOR = " ";

    /**
     * 字段拆分上限（reason 里允许出现空格）
     */
    private static final int FIELD_LIMIT = 4;

    /**
     * 配置
     */
    private final WebTransportSettings settings;

    /**
     * 会话表
     */
    private final Map<String, WebTransportSession> sessions = new ConcurrentHashMap<>();

    /**
     * 监听器
     */
    private final List<WebTransportListener> listeners = new CopyOnWriteArrayList<>();

    /**
     * 回环监听
     */
    private ServerSocket serverSocket;

    /**
     * 引擎写通道
     */
    private volatile OutputStream engineOut;

    /**
     * 运行标志
     */
    private volatile boolean running;

    /**
     * 构造桥。
     *
     * @param settings 配置
     */
    public WebTransportBridge(WebTransportSettings settings) {
        this.settings = settings;
    }

    /**
     * 启动回环监听。
     *
     * @throws IOException 绑定失败时抛出
     */
    public void start() throws IOException {
        ServerSocket socket = new ServerSocket();
        socket.setReuseAddress(true);
        socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), Math.max(settings.getBridgePort(), 0)), 16);
        this.serverSocket = socket;
        this.running = true;
        Thread.ofVirtual().name("webtransport-bridge-accept").start(this::acceptLoop);
        log.info("WebTransport 桥已启动: 127.0.0.1:{}", socket.getLocalPort());
    }

    /**
     * 获取桥端口。
     *
     * @return 实际绑定端口；未启动返回 0
     */
    public int getPort() {
        ServerSocket socket = serverSocket;
        return socket == null ? 0 : socket.getLocalPort();
    }

    /**
     * 桥是否就绪（引擎已接入）。
     *
     * @return 就绪返回 true
     */
    public boolean isOpen() {
        return running && engineOut != null;
    }

    /**
     * 添加监听器（启动前添加即可，启动中也允许）。
     *
     * @param listener 监听器
     */
    public void addListener(WebTransportListener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    /**
     * 移除监听器。
     *
     * @param listener 监听器
     */
    public void removeListener(WebTransportListener listener) {
        listeners.remove(listener);
    }

    /**
     * 获取全部会话快照。
     *
     * @return 会话列表
     */
    public List<WebTransportSession> getSessions() {
        return List.copyOf(sessions.values());
    }

    /**
     * 向指定会话发送消息。
     *
     * @param sessionId 会话标识
     * @param payload   消息内容
     * @return 写出成功返回 true
     */
    public boolean send(String sessionId, byte[] payload) {
        if (sessionId == null || payload == null) {
            return false;
        }
        return writeLine(CMD_SEND + FIELD_SEPARATOR + sessionId + FIELD_SEPARATOR
                + Base64.getEncoder().encodeToString(payload));
    }

    /**
     * 关闭指定会话。
     *
     * @param sessionId 会话标识
     * @param code      关闭码
     * @param reason    关闭原因
     */
    public void closeSession(String sessionId, int code, String reason) {
        if (sessionId == null) {
            return;
        }
        writeLine(EVENT_CLOSE + FIELD_SEPARATOR + sessionId + FIELD_SEPARATOR + code
                + FIELD_SEPARATOR + encodeField(reason));
    }

    /**
     * 停止桥。
     */
    @Override
    public void close() {
        running = false;
        engineOut = null;
        ServerSocket socket = serverSocket;
        serverSocket = null;
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException e) {
                log.debug("关闭 WebTransport 桥监听失败: {}", e.getMessage());
            }
        }
        sessions.values().forEach(WebTransportSession::markClosed);
        sessions.clear();
    }

    /**
     * 接受引擎连接。
     */
    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                handleEngineConnection(socket);
            } catch (IOException e) {
                if (running) {
                    log.warn("WebTransport 桥 accept 失败: {}", e.getMessage());
                }
            }
        }
    }

    /**
     * 处理引擎连接（单连接模型：引擎断开后等待重连）。
     *
     * @param socket 引擎连接
     */
    private void handleEngineConnection(Socket socket) {
        try (socket;
             BufferedReader reader = new BufferedReader(
                     new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {
            engineOut = socket.getOutputStream();
            log.info("WebTransport 引擎已接入桥: {}", socket.getRemoteSocketAddress());
            String line;
            while (running && (line = reader.readLine()) != null) {
                handleLine(line);
            }
        } catch (IOException e) {
            if (running) {
                log.warn("WebTransport 桥连接中断: {}", e.getMessage());
            }
        } finally {
            engineOut = null;
            sessions.values().forEach(WebTransportSession::markClosed);
            sessions.clear();
        }
    }

    /**
     * 处理一行引擎事件。
     *
     * @param line 原始行
     */
    private void handleLine(String line) {
        String trimmed = line == null ? "" : line.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        String[] parts = trimmed.split(FIELD_SEPARATOR, FIELD_LIMIT);
        switch (parts[0]) {
            case EVENT_OPEN -> handleOpen(parts);
            case EVENT_MSG -> handleMessage(parts);
            case EVENT_CLOSE -> handleClose(parts);
            default -> log.debug("WebTransport 未知引擎事件: {}", trimmed);
        }
    }

    /**
     * 处理会话建立。
     *
     * @param parts 已拆分字段
     */
    private void handleOpen(String[] parts) {
        if (parts.length < 2) {
            return;
        }
        String sessionId = parts[1];
        if (sessions.size() >= settings.getMaxSessions()) {
            writeLine(CMD_REJECT + FIELD_SEPARATOR + sessionId);
            log.warn("WebTransport 会话数已达上限 {}，拒绝 {}", settings.getMaxSessions(), sessionId);
            return;
        }
        String peer = parts.length > 2 ? decodeField(parts[2]) : "";
        String origin = parts.length > 3 ? decodeField(parts[3]) : "";
        WebTransportSession session = new WebTransportSession(sessionId, peer, origin, this);
        WebTransportSession previous = sessions.put(sessionId, session);
        if (previous != null) {
            previous.markClosed();
        }
        for (WebTransportListener listener : listeners) {
            invokeSafely(() -> listener.onOpen(session), "onOpen", session);
        }
    }

    /**
     * 处理消息事件。
     *
     * @param parts 已拆分字段
     */
    private void handleMessage(String[] parts) {
        if (parts.length < 3) {
            return;
        }
        WebTransportSession session = sessions.get(parts[1]);
        if (session == null) {
            log.debug("WebTransport 收到未知会话的消息: {}", parts[1]);
            return;
        }
        byte[] payload;
        try {
            payload = Base64.getDecoder().decode(parts[2]);
        } catch (IllegalArgumentException e) {
            log.warn("WebTransport 消息不是合法 Base64: session={}", parts[1]);
            return;
        }
        for (WebTransportListener listener : listeners) {
            invokeSafely(() -> listener.onMessage(session, payload), "onMessage", session);
        }
    }

    /**
     * 处理会话关闭。
     *
     * @param parts 已拆分字段
     */
    private void handleClose(String[] parts) {
        if (parts.length < 2) {
            return;
        }
        WebTransportSession session = sessions.remove(parts[1]);
        if (session == null) {
            return;
        }
        session.markClosed();
        int code = parts.length > 2 ? parseInt(parts[2]) : 0;
        String reason = parts.length > 3 ? decodeField(parts[3]) : "";
        for (WebTransportListener listener : listeners) {
            invokeSafely(() -> listener.onClose(session, code, reason), "onClose", session);
        }
    }

    /**
     * 执行监听器回调并隔离异常（单个监听器失败不影响其它监听器）。
     *
     * @param action  回调
     * @param name    回调名（日志用）
     * @param session 会话
     */
    private void invokeSafely(Runnable action, String name, WebTransportSession session) {
        try {
            action.run();
        } catch (RuntimeException e) {
            log.warn("WebTransport 监听器 {} 执行失败: session={}, error={}", name, session.getId(), e.getMessage(), e);
        }
    }

    /**
     * 写一行命令到引擎。
     *
     * @param line 命令行
     * @return 写出成功返回 true
     */
    private boolean writeLine(String line) {
        OutputStream out = engineOut;
        if (out == null) {
            return false;
        }
        synchronized (this) {
            try {
                out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
                return true;
            } catch (IOException e) {
                log.warn("WebTransport 桥写出失败: {}", e.getMessage());
                return false;
            }
        }
    }

    /**
     * 编码字段：空值写占位符，非空写 Base64。
     *
     * @param value 原始值
     * @return 协议字段
     */
    private static String encodeField(String value) {
        if (value == null || value.isEmpty()) {
            return EMPTY_FIELD;
        }
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 解码字段：占位符还原为空串。
     *
     * @param field 协议字段
     * @return 原始值
     */
    private static String decodeField(String field) {
        if (field == null || field.isEmpty() || EMPTY_FIELD.equals(field)) {
            return "";
        }
        try {
            return new String(Base64.getDecoder().decode(field), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    /**
     * 解析整型字段。
     *
     * @param value 字段值
     * @return 解析失败返回 0
     */
    private static int parseInt(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
