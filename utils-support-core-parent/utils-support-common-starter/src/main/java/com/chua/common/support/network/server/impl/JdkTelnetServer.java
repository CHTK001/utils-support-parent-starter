package com.chua.common.support.network.server.impl;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 基于 JDK 的 Telnet 服务器实现。
 *
 * <p>支持 Telnet 协议协商、命令处理、会话管理。
 * 内置命令处理器，可通过 registerCommand 注册自定义命令。</p>
 *
 * <h2>使用方式</h2>
 * <pre>{@code
 * ServerSetting setting = ServerSetting.defaults();
 * setting.setPort(2323);
 * JdkTelnetServer server = new JdkTelnetServer(setting);
 *
 * // 注册命令
 * server.registerCommand("help", (session, args) -> {
 *     session.println("可用命令: help, whoami, time, echo");
 * });
 * server.registerCommand("whoami", (session, args) -> {
 *     session.println("你是: " + session.getClientId());
 * });
 * server.registerCommand("time", (session, args) -> {
 *     session.println("当前时间: " + java.time.LocalDateTime.now());
 * });
 * server.registerCommand("echo", (session, args) -> {
 *     session.println(String.join(" ", args));
 * });
 *
 * server.start();
 * }</pre>
 *
 * <h2>Telnet 客户端连接</h2>
 * <pre>{@code
 * telnet 127.0.0.1 2323
 * > help
 * 可用命令: help, whoami, time, echo
 * > whoami
 * 你是: /127.0.0.1:54321
 * > time
 * 当前时间: 2026-07-18T21:00:00
 * > echo Hello Telnet
 * Hello Telnet
 * </pre>
 *
 * <p>runtime-shell 里另有一个面向诊断运维的 Telnet 入口
 * {@code com.chua.runtime.shell.TelnetServer}（默认绑定 127.0.0.1:4567，
 * 注册 APM/线程/内存等内置命令）；本类面向通用网络服务 SPI 场景，两者互不替代。</p>
 *
 * @author CH
 * @since 2026/07/18
 */
@Slf4j
@Spi({"jdk-telnet"})
public class JdkTelnetServer extends AbstractServer {

    /**
     * Telnet 协议选项：回显
     */
    private static final int TELNET_OPTION_ECHO = 1;
    /**
     * Telnet 协议选项：抑制回显
     */
    private static final int TELNET_OPTION_SGA = 3;
    /**
     * Telnet 协议选项：窗口大小
     */
    private static final int TELNET_OPTION_NAWS = 31;

    /**
     * Telnet 协议命令：IAC
     */
    private static final int TELNET_IAC = 255;
    /**
     * Telnet 协议命令：WILL
     */
    private static final int TELNET_WILL = 251;
    /**
     * Telnet 协议命令：WONT
     */
    private static final int TELNET_WONT = 252;
    /**
     * Telnet 协议命令：DO
     */
    private static final int TELNET_DO = 253;
    /**
     * Telnet 协议命令：DONT
     */
    private static final int TELNET_DONT = 254;

    /**
     * 服务器Socket
     */
    private ServerSocket serverSocket;
    /**
     * Worker池
     */
    private ExecutorService workerPool;
    /**
     * commands
     */
    private final Map<String, TelnetCommand> commands = new ConcurrentHashMap<>();
    /**
     * sessions
     */
    private final Map<String, TelnetSession> sessions = new ConcurrentHashMap<>();

    /**
     * 创建 JdkTelnetServer 实例
     * @param setting setting
     */
    public JdkTelnetServer(ServerSetting setting) {
        super(setting);
    }

    /**
     * Do开始
     */
    @Override
    protected void doStart() {
        rejectStreamEncryption("Telnet 明文协议未实现传输加密，需要加密请改用 SSH");
        try {
            serverSocket = new ServerSocket();
            serverSocket.setReuseAddress(true);
            serverSocket.bind(new InetSocketAddress(setting.getHost(), setting.getPort()),
                    setting.resolveBacklog(1024));
            // 回写实际端口：port=0 时由内核分配，不回写的话 getPort() 恒为 0，
            // 调用方（含测试）拿不到真实端口。家族里其余实现都是这个口径。
            setting.setPort(serverSocket.getLocalPort());
            // Telnet 是长连接：旧实现用固定平台线程池（workerThreads），
            // 每条连接独占一个平台线程，连接数一多就卡在池容量上排队。
            // 改为虚拟线程池，连接数与平台线程数解耦（百万连接目标的前提）。
            workerPool = Executors.newVirtualThreadPerTaskExecutor();
            running = true;

            // 内置命令
            registerBuiltinCommands();

            workerPool.submit(this::acceptLoop);
            log.info("JDK TelnetServer started on {}:{}", setting.getHost(), setting.getPort());
        } catch (IOException e) {
            throw new RuntimeException("Telnet 服务器启动失败", e);
        }
    }

    /**
     * Do停止
     */
    @Override
    protected void doStop() {
        running = false;
        // 关闭所有会话
        for (TelnetSession session : sessions.values()) {
            session.close();
        }
        sessions.clear();
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
                // NOTHING
            }
            log.info("JDK TelnetServer stopped");
        }
        if (workerPool != null) {
            workerPool.shutdown();
            try {
                if (!workerPool.awaitTermination(setting.getShutdownQuietPeriod(), TimeUnit.SECONDS)) {
                    workerPool.shutdownNow();
                }
            } catch (InterruptedException e) {
                workerPool.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * 获取ProtocolType
     */
    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.TCP;
    }

    /**
     * AcceptLoop
     */
    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                if (!accepting) {
                    // 优雅关闭中：不再接纳新连接
                    socket.close();
                    continue;
                }
                if (!tryAcquireConnection()) {
                    log.warn("Telnet 连接数超限 (max={})，拒绝 {}", setting.getMaxConnections(),
                            socket.getRemoteSocketAddress());
                    socket.close();
                    continue;
                }
                try {
                    applySocketOptions(socket);
                    workerPool.submit(() -> handleConnection(socket));
                } catch (java.util.concurrent.RejectedExecutionException e) {
                    // 停止中任务被拒：连接不会被处理，必须在这里归还预算
                    socket.close();
                    releaseConnection();
                }
            } catch (IOException e) {
                if (running) {
                    log.error("接受连接异常", e);
                }
            }
        }
    }

    /**
     * 处理Connection
     * @param socket socket
     */
    private void handleConnection(Socket socket) {
        String clientId = socket.getRemoteSocketAddress().toString();
        log.info("Telnet 连接: {}", clientId);

        TelnetSession session;
        try {
            session = new TelnetSession(clientId, socket);
        } catch (IOException e) {
            log.error("创建会话失败: {}", e.getMessage(), e);
            try {
                socket.close();
            } catch (IOException ignored) {
                // NOTHING
            }
            releaseConnection();
            return;
        }
        sessions.put(clientId, session);

        try {
            // Telnet 协商
            session.negotiate();

            // 发送欢迎消息
            session.println("=== Telnet Server ===");
            session.println("输入 help 查看可用命令");
            session.print("> ");

            // 命令循环
            while (running && !socket.isClosed()) {
                String line = session.readLine();
                if (line == null) {
                    break;
                }

                line = line.trim();
                if (line.isEmpty()) {
                    session.print("> ");
                    continue;
                }

                // 解析命令（索引切分代替 split 的正则与数组分配；命令小写化、参数按空白切分语义不变）
                int sp = -1;
                for (int i = 0; i < line.length(); i++) {
                    char c = line.charAt(i);
                    if (c == ' ' || c == '\t') {
                        sp = i;
                        break;
                    }
                }
                String cmdName = (sp < 0 ? line : line.substring(0, sp)).toLowerCase();
                String[] args;
                if (sp < 0) {
                    args = new String[0];
                } else {
                    int a = sp;
                    while (a < line.length() && (line.charAt(a) == ' ' || line.charAt(a) == '\t')) {
                        a++;
                    }
                    if (a >= line.length()) {
                        args = new String[0];
                    } else {
                        java.util.List<String> list = new java.util.ArrayList<>();
                        int s = a;
                        while (s < line.length()) {
                            int e = s;
                            while (e < line.length() && line.charAt(e) != ' ' && line.charAt(e) != '\t') {
                                e++;
                            }
                            list.add(line.substring(s, e));
                            s = e;
                            while (s < line.length() && (line.charAt(s) == ' ' || line.charAt(s) == '\t')) {
                                s++;
                            }
                        }
                        args = list.toArray(new String[0]);
                    }
                }

                // 查找并执行命令
                TelnetCommand cmd = commands.get(cmdName);
                if (cmd != null) {
                    try {
                        cmd.execute(session, args);
                    } catch (Exception e) {
                        session.println("错误: " + e.getMessage());
                    }
                } else {
                    session.println("未知命令: " + cmdName + "，输入 help 查看帮助");
                }

                session.print("> ");
            }
        } catch (Exception e) {
            log.debug("Telnet 会话异常: {}", e.getMessage());
        } finally {
            sessions.remove(clientId);
            session.close();
            releaseConnection();
            log.info("Telnet 断开: {}", clientId);
        }
    }

    /**
     * 注册BuiltinCommands
     */
    private void registerBuiltinCommands() {
        /**
         * register Command
         * @param "help" 参数
         * @param args 参数
         * @return 返回值
        */
        registerCommand("help", (session, args) -> {
            session.println("可用命令:");
            for (String name : commands.keySet()) {
                session.println("  " + name);
            }
        });

        /**
         * register Command
         * @param "whoami" 参数
         * @param args 参数
         * @return 返回值
        */
        registerCommand("whoami", (session, args) -> {
            session.println("会话ID: " + session.getClientId());
        });

        /**
         * register Command
         * @param "time" 参数
         * @param args 参数
         * @return 返回值
        */
        registerCommand("time", (session, args) -> {
            session.println("时间: " + java.time.LocalDateTime.now());
        });

        /**
         * register Command
         * @param "echo" 参数
         * @param args 参数
         * @return 返回值
        */
        registerCommand("echo", (session, args) -> {
            session.println(String.join(" ", args));
        });

        /**
         * register Command
         * @param "quit" 参数
         * @param args 参数
         * @return 返回值
        */
        registerCommand("quit", (session, args) -> {
            session.println("再见!");
            session.close();
        });
    }

    /**
     * 注册 Telnet 命令。
     *
     * @param name    命令名称
     * @param command 命令处理器
     * @return JdkTelnet服务端 对象
     */
    public JdkTelnetServer registerCommand(String name, TelnetCommand command) {
        commands.put(name.toLowerCase(), command);
        return this;
    }

    /**
     * 获取所有活跃会话。
     *
     * @return 会话 ID → 会话对象
     */
    public Map<String, TelnetSession> getSessions() {
        return Map.copyOf(sessions);
    }

    /**
     * 获取会话数量。
     * @return 结果数值
     */
    public int getSessionCount() {
        return sessions.size();
    }

    /**
     * 广播消息到所有会话。
     *
     * @param message 消息内容
     */
    public void broadcast(String message) {
        for (TelnetSession session : sessions.values()) {
            try {
                session.println(message);
            } catch (Exception e) {
                log.debug("广播消息失败: {}", e.getMessage());
            }
        }
    }

    /**
     * Telnet 命令接口。
     */
    @FunctionalInterface
    public interface TelnetCommand {
        /**
         * 执行命令。
         *
         * @param session 当前会话
         * @param args    命令参数
         */
        void execute(TelnetSession session, String[] args) throws Exception;
    }

    /**
     * Telnet 会话，封装客户端 Socket 和读写操作。
     */
    public static class TelnetSession {
        /**
         * 客户端 ID
         */
        private final String clientId;
        /**
         * Socket
         */
        private final Socket socket;
        /**
         * 读取器
         */
        private final BufferedReader reader;
        /**
         * 写入器
         */
        private final DataOutputStream writer;

        /**
         * Telnet Session
         * @param clientId 字符串
         * @param socket 参数
         * @return 返回值
         * @throws IOException 异常
        */
        TelnetSession(String clientId, Socket socket) throws IOException {
            this.clientId = clientId;
            this.socket = socket;
            this.reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            this.writer = new DataOutputStream(socket.getOutputStream());
        }

        /**
         * Telnet 协商（纯文本模式，不发送控制序列）。
         *
         * <p>直接使用原始文本模式，避免 Telnet 协商字节干扰 UTF-8 编码。</p>
         */
        void negotiate() throws IOException {
            // 纯文本模式，不发送任何协商字节
        }

        /**
         * 读取一行（过滤 Telnet 控制序列，保留 UTF-8 文本）。
         */
        String readLine() throws IOException {
            StringBuilder sb = new StringBuilder();
            while (true) {
                int b = reader.read();
                if (b == -1) {
                    return null;
                }

                // 跳过 Telnet IAC 序列
                if (b == TELNET_IAC) {
                    int cmd = reader.read();
                    if (cmd == TELNET_WILL || cmd == TELNET_WONT ||
                        cmd == TELNET_DO || cmd == TELNET_DONT) {
                        // reader.read(); // 跳过选项字节

                    }
                    continue;
                }

                // 换行符
                if (b == '\n') {
                    break;
                }
                if (b == '\r') {
                    continue;
                }

                // 跳过其他控制字符
                if (b < 0x20 && b != '\t') {
                    continue;
                }

                sb.append((char) b);
            }
            return sb.toString().trim();
        }

        /**
         * 输出文本（UTF-8 编码）。
         * @param text 字符串
         * @return 返回值
         * @throws IOException 异常
        */
        public void print(String text) throws IOException {
            writer.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            writer.flush();
        }

        /**
         * 输出文本并换行（UTF-8 编码）。
         * @param text 字符串
         * @return 返回值
         * @throws IOException 异常
        */
        public void println(String text) throws IOException {
            writer.write((text + "\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            writer.flush();
        }

        /**
         * 获取客户端 ID。
         * @return 返回值
        */
        public String getClientId() {
            return clientId;
        }

        /**
         * 关闭会话。
         */
        public void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
                // NOTHING
            }
        }

        /**
         * 判断会话是否活跃。
         * @return 返回值
        */
        public boolean isActive() {
            return socket != null && !socket.isClosed() && socket.isConnected();
        }
    }}