package com.chua.nats.support.server;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.ThreadUtils;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 轻量级嵌入式 NATS 核心协议服务端。
 *
 * <p>面向开发/单机/测试场景，实现 NATS 1.x 核心协议的 <b>PUB / SUB / UNSUB / MSG /
 * PING / PONG / INFO / CONNECT</b>，支持主题通配符（{@code *}、{@code >}）、队列组与
 * request/reply（reply-to 原样透传）。不实现 JetStream、KV、Object Store、TLS、
 * 账号鉴权与集群路由 —— 这些能力应由独立部署的 nats-server 提供。</p>
 *
 * <p>使用方式：</p>
 * <pre>{@code
 * ServerSetting setting = ServerSetting.defaults();
 * setting.setPort(4222);
 * NatsServer server = new NatsServer(setting);
 * server.start();
 * // jnats 客户端连 nats://127.0.0.1:4222 即可收发
 * server.stop();
 * }</pre>
 *
 * <p><b>安全边界</b>：默认接受任意 CONNECT，不校验账号密码；绑定非回环地址时输出告警，
 * 生产环境请使用官方 nats-server 并配置鉴权。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Spi("nats")
@Slf4j
public class NatsServer extends AbstractServer {

    /**
     * 单条消息最大负载（与 INFO 通告一致）
     */
    private static final int MAX_PAYLOAD = 1024 * 1024;

    /**
     * 单行最大长度（命令/头部）
     */
    private static final int MAX_LINE = 8192;

    /**
     * 服务端唯一标识
     */
    private final String serverId = UUID.randomUUID().toString().replace("-", "");

    /**
     * 已连接会话
     */
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    /**
     * 全部订阅（按主题模式存放，方便投递时遍历）
     */
    private final List<Subscription> subscriptions = new ArrayList<>();

    /**
     * 队列组轮转游标
     */
    private final Map<String, AtomicInteger> queueCursor = new ConcurrentHashMap<>();

    /**
     * 监听套接字
     */
    private ServerSocket serverSocket;

    /**
     * 会话读线程池
     */
    private ExecutorService workerPool;

    /**
     * 创建实例
     *
     * @param setting 服务端配置
     */
    public NatsServer(ServerSetting setting) {
        super(setting);
    }

    /**
     * 协议类型
     *
     * @return NATS
     */
    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.NATS;
    }

    /**
     * 启动监听
     */
    @Override
    protected void doStart() {
        rejectStreamEncryption("NATS 终端只协商 TLS，本实现未接入 TLS 监听；请用反向代理终结 TLS 后再转发到明文端口");
        try {
            InetSocketAddress addr = new InetSocketAddress(setting.getHost(), setting.getPort());
            serverSocket = new ServerSocket();
            serverSocket.setReuseAddress(setting.isSoReuseAddr());
            serverSocket.bind(addr, Math.max(setting.getBacklog(), 128));
            setting.setPort(serverSocket.getLocalPort());
            workerPool = ThreadUtils.newVirtualThreadPerTaskExecutor();
            running = true;
            workerPool.submit(this::acceptLoop);
            log.info("NATS 服务端启动: {}:{} (core protocol, maxPayload={})",
                    setting.getHost(), setting.getPort(), MAX_PAYLOAD);
            warnIfInsecure();
        } catch (IOException e) {
            running = false;
            throw new RuntimeException("NATS 服务端启动失败", e);
        }
    }

    /**
     * 非回环监听且无鉴权时告警
     */
    private void warnIfInsecure() {
        String host = setting.getHost();
        boolean loopback = StringUtils.isEmpty(host) || "127.0.0.1".equals(host)
                || "localhost".equals(host) || "::1".equals(host);
        if (!loopback) {
            log.warn("NATS 服务端监听 {}:{} 且未启用鉴权，任意客户端均可连接并发布消息", host, setting.getPort());
        }
    }

    /**
     * 停止监听与全部会话
     */
    @Override
    protected void doStop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException e) {
                log.debug("[nats] 关闭监听失败，已忽略: {}", e.getMessage());
            }
        }
        if (workerPool != null) {
            workerPool.shutdownNow();
        }
        for (Session session : sessions.values()) {
            session.close();
        }
        sessions.clear();
        synchronized (subscriptions) {
            subscriptions.clear();
        }
        queueCursor.clear();
    }

    /**
     * accept 循环
     */
    private void acceptLoop() {
        while (running && !serverSocket.isClosed()) {
            try {
                Socket socket = serverSocket.accept();
                socket.setTcpNoDelay(true);
                applySocketOptions(socket);
                Session session = new Session(socket);
                sessions.put(session.id, session);
                session.sendLine(infoLine());
                workerPool.submit(session);
            } catch (IOException e) {
                if (!running) {
                    return;
                }
                log.debug("[nats] accept 异常: {}", e.getMessage());
            }
        }
    }

    /**
     * INFO 行
     *
     * @return 协议通告
     */
    private String infoLine() {
        return "INFO {\"server_id\":\"" + serverId + "\",\"version\":\"0.1.0\",\"proto\":1,\"go\":\"java\","
                + "\"host\":\"" + setting.getHost() + "\",\"port\":" + setting.getPort()
                + ",\"max_payload\":" + MAX_PAYLOAD + ",\"headers\":true,\"client_id\":1}";
    }

    /**
     * 投递消息给匹配订阅
     *
     * @param subject 主题
     * @param replyTo 回复主题
     * @param body    消息体
     */
    private void route(String subject, String replyTo, byte[] body) {
        List<Subscription> direct = new ArrayList<>();
        Map<String, List<Subscription>> queues = new LinkedHashMap<>();
        synchronized (subscriptions) {
            for (Subscription sub : subscriptions) {
                if (!matches(sub.pattern, subject)) {
                    continue;
                }
                if (StringUtils.isEmpty(sub.queue)) {
                    direct.add(sub);
                } else {
                    queues.computeIfAbsent(sub.queue, k -> new ArrayList<>()).add(sub);
                }
            }
        }
        for (Subscription sub : direct) {
            sub.session.deliver(subject, sub.sid, replyTo, body);
        }
        for (Map.Entry<String, List<Subscription>> entry : queues.entrySet()) {
            List<Subscription> group = entry.getValue();
            if (group.isEmpty()) {
                continue;
            }
            int index = Math.floorMod(queueCursor.computeIfAbsent(entry.getKey(), k -> new AtomicInteger())
                    .getAndIncrement(), group.size());
            group.get(index).session.deliver(subject, group.get(index).sid, replyTo, body);
        }
    }

    /**
     * 主题通配匹配：{@code *} 匹配单个 token，{@code >} 匹配剩余全部。
     *
     * @param pattern 订阅模式
     * @param subject 实际主题
     * @return 是否匹配
     */
    static boolean matches(String pattern, String subject) {
        String[] p = pattern.split("\\.");
        String[] s = subject.split("\\.");
        for (int i = 0; i < p.length; i++) {
            if (">".equals(p[i])) {
                return true;
            }
            if (i >= s.length) {
                return false;
            }
            if (!"*".equals(p[i]) && !p[i].equals(s[i])) {
                return false;
            }
        }
        return p.length == s.length;
    }

    /**
     * 移除会话及其订阅
     *
     * @param session 会话
     */
    private void cleanup(Session session) {
        sessions.remove(session.id);
        synchronized (subscriptions) {
            subscriptions.removeIf(sub -> sub.session == session);
        }
    }

    /**
     * 单条订阅
     */
    private final class Subscription {
        /**
         * 订阅会话
         */
        private final Session session;
        /**
         * 订阅模式
         */
        private final String pattern;
        /**
         * 队列组名
         */
        private final String queue;
        /**
         * 订阅 ID
         */
        private final String sid;

        /**
         * 创建订阅
         *
         * @param session 会话
         * @param pattern 模式
         * @param queue   队列组
         * @param sid     订阅 ID
         */
        private Subscription(Session session, String pattern, String queue, String sid) {
            this.session = session;
            this.pattern = pattern;
            this.queue = queue;
            this.sid = sid;
        }
    }

    /**
     * 客户端会话（一个 TCP 连接）
     */
    private final class Session implements Runnable, AutoCloseable {
        /**
         * 会话 ID
         */
        private final String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        /**
         * 客户端地址
         */
        private final Socket socket;
        /**
         * 输入
         */
        private final InputStream in;
        /**
         * 输出（写入需同步）
         */
        private final OutputStream out;
        /**
         * 连接级 flush 锁
         */
        private final Object writeLock = new Object();

        /**
         * 创建会话
         *
         * @param socket 套接字
         * @throws IOException 初始化流失败
         */
        private Session(Socket socket) throws IOException {
            this.socket = socket;
            this.in = new BufferedInputStream(socket.getInputStream(), 8192);
            this.out = new BufferedOutputStream(socket.getOutputStream(), 8192);
        }

        /**
         * 读循环：按行解析命令
         */
        @Override
        public void run() {
            try {
                String line;
                while (running && (line = readLine()) != null) {
                    if (line.isEmpty()) {
                        continue;
                    }
                    int space = line.indexOf(' ');
                    String cmd = (space < 0 ? line : line.substring(0, space)).toUpperCase();
                    String rest = space < 0 ? "" : line.substring(space + 1).trim();
                    switch (cmd) {
                        case "CONNECT" -> sendLine("+OK");
                        case "PING" -> sendLine("PONG");
                        case "PONG" -> {
                            // 保活响应，无需处理
                        }
                        case "SUB" -> handleSub(rest);
                        case "UNSUB" -> handleUnsub(rest);
                        case "PUB" -> handlePub(rest);
                        default -> sendLine("-ERR 'Unknown Protocol Operation'");
                    }
                }
            } catch (EOFException ignored) {
                // 客户端正常断开
            } catch (Exception e) {
                if (running) {
                    log.debug("[nats] 会话 {} 读取结束: {}", id, e.getMessage());
                }
            } finally {
                cleanup(this);
                close();
            }
        }

        /**
         * 处理 SUB {@code <subject> [queue] <sid>}
         *
         * @param rest 参数串
         * @throws IOException 写失败
         */
        private void handleSub(String rest) throws IOException {
            String[] parts = rest.split("\\s+");
            if (parts.length < 2) {
                sendLine("-ERR 'Invalid Subscription'");
                return;
            }
            String pattern = parts[0];
            String queue = parts.length >= 3 ? parts[1] : "";
            String sid = parts[parts.length - 1];
            synchronized (subscriptions) {
                subscriptions.add(new Subscription(this, pattern, queue, sid));
            }
            sendLine("+OK");
        }

        /**
         * 处理 UNSUB {@code <sid>}
         *
         * @param rest 参数串
         * @throws IOException 写失败
         */
        private void handleUnsub(String rest) throws IOException {
            String sid = rest.split("\\s+")[0];
            synchronized (subscriptions) {
                subscriptions.removeIf(sub -> sub.session == this && sub.sid.equals(sid));
            }
            sendLine("+OK");
        }

        /**
         * 处理 PUB {@code <subject> [reply] <size>} 与紧随其后的消息体
         *
         * @param rest 参数串
         * @throws IOException 读写失败
         */
        private void handlePub(String rest) throws IOException {
            String[] parts = rest.split("\\s+");
            if (parts.length < 2) {
                sendLine("-ERR 'Invalid Publish'");
                return;
            }
            int size;
            String replyTo = "";
            try {
                size = Integer.parseInt(parts[parts.length - 1]);
            } catch (NumberFormatException e) {
                sendLine("-ERR 'Invalid Payload Size'");
                return;
            }
            if (size < 0 || size > MAX_PAYLOAD) {
                sendLine("-ERR 'Maximum Payload Violation'");
                close();
                return;
            }
            if (parts.length == 3) {
                replyTo = parts[1];
            }
            byte[] body = readBody(size);
            route(parts[0], replyTo, body);
        }

        /**
         * 投递一条消息
         *
         * @param subject 主题
         * @param sid     订阅 ID
         * @param replyTo 回复主题
         * @param body    消息体
         */
        private void deliver(String subject, String sid, String replyTo, byte[] body) {
            StringBuilder header = new StringBuilder("MSG ").append(subject).append(' ').append(sid).append(' ');
            if (StringUtils.isNotEmpty(replyTo)) {
                header.append(replyTo).append(' ');
            }
            header.append(body.length).append("\r\n");
            synchronized (writeLock) {
                try {
                    out.write(header.toString().getBytes(StandardCharsets.UTF_8));
                    out.write(body);
                    out.write('\r');
                    out.write('\n');
                    out.flush();
                } catch (IOException e) {
                    log.debug("[nats] 投递失败，关闭会话 {}: {}", id, e.getMessage());
                    close();
                }
            }
        }

        /**
         * 读一行（\r\n 或 \n 结尾）
         *
         * @return 行内容；EOF 返回 null
         * @throws IOException 读取失败
         */
        private String readLine() throws IOException {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream(128);
            int b;
            while ((b = in.read()) >= 0) {
                if (b == '\n') {
                    byte[] bytes = buffer.toByteArray();
                    int len = bytes.length;
                    if (len > 0 && bytes[len - 1] == '\r') {
                        len--;
                    }
                    return new String(bytes, 0, len, StandardCharsets.UTF_8);
                }
                buffer.write(b);
                if (buffer.size() > MAX_LINE) {
                    throw new IOException("命令行超长");
                }
            }
            return null;
        }

        /**
         * 读固定长度消息体并跳过尾部 CRLF
         *
         * @param size 长度
         * @return 消息体
         * @throws IOException 读取失败
         */
        private byte[] readBody(int size) throws IOException {
            byte[] body = new byte[size];
            int read = 0;
            while (read < size) {
                int n = in.read(body, read, size - read);
                if (n < 0) {
                    throw new EOFException("消息体未收齐");
                }
                read += n;
            }
            int cr = in.read();
            int lf = in.read();
            if (cr != '\r' || lf != '\n') {
                throw new IOException("消息体缺少 CRLF 结尾");
            }
            return body;
        }

        /**
         * 写一行
         *
         * @param line 内容
         */
        private void sendLine(String line) {
            synchronized (writeLock) {
                try {
                    out.write(line.getBytes(StandardCharsets.UTF_8));
                    out.write('\r');
                    out.write('\n');
                    out.flush();
                } catch (IOException e) {
                    close();
                }
            }
        }

        /**
         * 关闭连接
         */
        @Override
        public void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
                // 已关闭
            }
        }
    }
}
