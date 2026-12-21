package com.chua.ssh.support.client;

import com.chua.common.support.network.client.Client;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.client.session.forward.PortForwardingTracker;
import org.apache.sshd.common.channel.PtyChannelConfiguration;
import org.apache.sshd.common.util.net.SshdSocketAddress;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import com.chua.common.support.utils.StringUtils;

/**
 * SSH 链式客户端，基于 Apache MINA SSHD 3.x。
 *
 * <pre>{@code
 * SshClient ssh = SshClient.builder()
 *     .host("192.168.1.100").port(22)
 *     .username("root").password("pass")
 *     .build();
 *
 * // 执行命令
 * String result = ssh.exec().command("ls -la").executeAndGetOutput();
 *
 * // 交互式 Shell
 * ssh.shell().connect().send("ls -la").readAll();
 *
 * // 正向隧道（本地端口转发）: 本地 8080 → 远程 127.0.0.1:80
 * ssh.connect().forward().local(8080, "127.0.0.1", 80).start();
 *
 * // 反向隧道（远程端口转发）: 远程 9090 → 本地 127.0.0.1:3000
 * ssh.connect().forward().remote(9090, "127.0.0.1", 3000).start();
 *
 * // 动态隧道（SOCKS5 代理）
 * ssh.connect().forward().dynamic(1080).start();
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Getter
@Slf4j
public class SshClient implements Client {

    /**
     * 主机地址
     */
    private final String host;
    /**
     * 端口号
     */
    private final int port;
    /**
     * 登录用户名
     */
    private final String username;
    /**
     * 登录密码
     */
    private final String password;
    /**
     * private Key Path
     */
    private final String privateKeyPath;
    /**
     * 连接超时时间（秒）
     */
    private final int connectTimeout;
    /**
     * 会话超时时间（秒）
     */
    private final int sessionTimeout;
    /**
     * 命令执行/读取超时时间（秒）：等待 exit-status/CLOSED 的上限，慢链路可调大
     */
    private final long execTimeoutSeconds;
    /**
     * 主机密钥校验策略
     */
    private final HostKeyPolicy hostKeyPolicy;
    /**
     * 已知主机密钥库路径
     */
    private final java.nio.file.Path knownHostsPath;
    /**
     * 认证类型（归一化大写；空表示连接时按凭据可用性推断，与既有行为一致）
     */
    private final String authType;
    /**
     * ssh-agent 套接字路径（仅 {@code SSH_AGENT} 用；空则读 {@code SSH_AUTH_SOCK}）
     */
    private final String agentSocket;
    /**
     * 本次连接实际使用的认证提供者（连接后供关闭收口用）
     */
    private SshAuthProvider appliedAuthProvider;

    /**
     * exec 通道打开超时（秒）
    */
    private static final long EXEC_OPEN_TIMEOUT_SECONDS = 10L;
    /**
     * 取到退出码后等待输出流 EOF 的排空窗口（毫秒），仅在通道仍被后台进程占着时才会用满
    */
    private static final long EXEC_OUTPUT_DRAIN_MILLIS = 250L;
    /**
     * 客户端心跳间隔（毫秒）：定期发送 SSH_MSG_IGNORE 保活，穿透 NAT/防火墙并快速暴露死连接
     */
    private static final int HEARTBEAT_INTERVAL_MILLIS = 30_000;

    /**
     * ssh Client
     */
    private org.apache.sshd.client.SshClient sshClient;
    /**
     * 会话对象
     */
    private ClientSession session;

    /**
     * 创建 SshClient 实例
     * @param b b
     */
    private SshClient(Builder b) {
        this.host = b.host;
        this.port = b.port;
        this.username = b.username;
        this.password = b.password;
        this.privateKeyPath = b.privateKeyPath;
        this.connectTimeout = b.connectTimeout;
        this.sessionTimeout = b.sessionTimeout;
        this.execTimeoutSeconds = b.execTimeoutSeconds;
        this.hostKeyPolicy = b.hostKeyPolicy;
        this.knownHostsPath = b.knownHostsPath;
        this.authType = b.authType;
        this.agentSocket = b.agentSocket;
    }

    // ==================== 工厂方法 ====================

    /**
     * Builder
     * @return 返回值
    */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * 创建
     * @param host 主机，不允许为 null
     * @param username 用户名，不允许为 null
     * @param password 密码，不允许为 null
     * @return Ssh客户端 对象
     */
    public static SshClient create(String host, String username, String password) {
        return builder().host(host).username(username).password(password).build();
    }

    // ==================== 连接管理 ====================

    /**
     * 连接
     * @return Ssh客户端 对象
     */
    public SshClient connect() {
        try {
            sshClient = org.apache.sshd.client.SshClient.setUpDefaultClient();
            // 主机密钥校验：MINA 未设置 verifier 时默认 AcceptAllServerKeyVerifier，
            // 即接受任意密钥（仅打一条 WARN），对投放制品的场景等于不设防，故此处显式装配
            sshClient.setServerKeyVerifier(buildServerKeyVerifier());
            // MINA 默认 ForwardingFilter 为 RejectAllForwardingFilter, 会静默拒绝服务端下发的
            // forwarded-tcpip 通道, 导致反向隧道(-R)注册成功但数据面不通; 此处显式放行
            sshClient.setForwardingFilter(org.apache.sshd.server.forward.AcceptAllForwardingFilter.INSTANCE);
            sshClient.start();

            session = sshClient.connect(username, host, port)
                    .verify(connectTimeout, TimeUnit.SECONDS)
                    .getSession();

            applyAuthentication();

            session.auth().verify(sessionTimeout, TimeUnit.SECONDS);
            org.apache.sshd.core.CoreModuleProperties.HEARTBEAT_INTERVAL.set(session,
                    java.time.Duration.ofMillis(HEARTBEAT_INTERVAL_MILLIS));
            log.info("SSH 连接成功: {}@{}:{}", username, host, port);
        } catch (Exception e) {
            // 半途失败时 sshClient 已 start，不 stop 则其 Nio2 线程池永久残留
            disconnect();
            if (e instanceof SshClientException alreadyWrapped) {
                throw alreadyWrapped;
            }
            throw new SshClientException("SSH 连接失败: " + host + ":" + port + "，" + rootReason(e), e);
        }
        return this;
    }

    /**
     * 依据 {@link #hostKeyPolicy} 装配主机密钥校验器。
     *
     * <p>已知主机密钥统一落在 {@link #knownHostsPath}，ACCEPT_NEW 与 STRICT 共用同一份文件，
     * 因此策略可以从 ACCEPT_NEW 收紧到 STRICT 而无需重新播种。</p>
     *
     * @return 主机密钥校验器
     */
    private org.apache.sshd.client.keyverifier.ServerKeyVerifier buildServerKeyVerifier() {
        return HostKeyVerifiers.of(hostKeyPolicy, knownHostsPath, host, port);
    }

    /**
     * 按认证类型经 SPI 挂载身份（门户 {@code SshAuthProvider}）。
     *
     * <p>类型显式给了就按名取实现（未命中明确报错，不静默回落）；类型为空时
     * 按凭据可用性推断——有私钥走公钥、否则有口令走密码、都没有走免密。
     * 公钥认证同时带口令时两个身份都挂（与 {@link SshSessions} 的落盘口径一致：
     * 私钥口令在 {@code password} 字段、登录口令同传）。</p>
     *
     * @throws Exception SPI 取用/挂载失败
     */
    private void applyAuthentication() throws Exception {
        SshAuthContext auth = new SshAuthContext(
                authType, password, privateKeyPath, agentSocket);
        String type = auth.normalizedType();
        if (type.isEmpty()) {
            type = StringUtils.isNotEmpty(privateKeyPath)
                    ? SshAuthContext.TYPE_PUBLIC_KEY
                    : password != null ? SshAuthContext.TYPE_PASSWORD : SshAuthContext.TYPE_NONE;
            auth = auth.withType(type);
        }
        SshAuthProvider provider = resolveAuthProvider(type, auth);
        appliedAuthProvider = provider;
        provider.apply(session, auth);
        if (SshAuthContext.TYPE_PUBLIC_KEY.equals(type) && password != null
                && !sameAsKeyPassword(auth)) {
            // 公钥 + 口令同传：口令身份一并挂上（历史双带口径）
            session.addPasswordIdentity(password);
        }
    }

    /**
     * 判断口令是否就是私钥口令（{@link SshSessions} 落盘时二者同值传入，避免重复挂载）。
     *
     * @param auth 认证上下文
     * @return 同值或无口令返回 true
     */
    private boolean sameAsKeyPassword(SshAuthContext auth) {
        return password == null || password.equals(auth.password());
    }

    /**
     * 按认证类型取 SPI 实现。
     *
     * @param type 归一化认证类型
     * @param auth 认证上下文
     * @return 认证提供者
     * @throws SshClientException 未命中任何实现时抛出（不回落其它认证方式）
     */
    private SshAuthProvider resolveAuthProvider(String type, SshAuthContext auth) {
        String spiName = switch (type) {
            case SshAuthContext.TYPE_PASSWORD -> "password";
            case SshAuthContext.TYPE_PUBLIC_KEY -> "public-key";
            case SshAuthContext.TYPE_SSH_AGENT -> "ssh-agent";
            case SshAuthContext.TYPE_NONE -> "none";
            default -> type.toLowerCase(java.util.Locale.ROOT).replace('_', '-');
        };
        SshAuthProvider provider = com.chua.common.support.spi.ServiceProvider
                .of(SshAuthProvider.class).getExtension(spiName);
        if (provider == null) {
            throw new SshClientException("SSH 认证SPI未装配: " + spiName
                    + "（认证类型 " + type + "；请确认已引入 utils-support-ssh-starter）", null);
        }
        return provider;
    }

    /**
     * 取异常链最内层的可读原因。
     *
     * <p>MINA 的认证失败逐层包装，最外层 message 往往为空或只有类名，可读信息在最里层。</p>
     *
     * @param e 原始异常
     * @return 非空原因文本
     */
    private static String rootReason(Throwable e) {
        Throwable t = e;
        String last = "";
        while (t != null) {
            String msg = t.getMessage();
            if (StringUtils.isNotBlank(msg)) {
                last = msg;
            }
            t = t.getCause();
        }
        return last.isEmpty() ? e.getClass().getSimpleName() : last;
    }

    /**
     * 断开
     *
     * @return 当前实例，支持链式调用
    */
    @Override
    public SshClient disconnect() {
        try {
            if (appliedAuthProvider != null && session != null) {
                try {
                    appliedAuthProvider.close(session);
                } catch (Exception ignored) {
                    // agent 句柄关闭失败不阻断断开收口
                }
                appliedAuthProvider = null;
            }
            if (session != null) {
                session.close();
            }
            if (sshClient != null) {
                sshClient.stop();
            }
            log.info("SSH 断开: {}@{}:{}", username, host, port);
        } catch (Exception e) {
            log.warn("SSH 断开异常: {}", e.getMessage(), e);
        }
        return this;
    }

    /**
     * 关闭
    */
    @Override
    public void close() {
        disconnect();
    }

    // ==================== 操作入口 ====================

    /**
     * 执行命令
     * @return 返回值
    */
    public ExecOperation exec() {
        return new ExecOperation(this);
    }

    /**
     * 交互式 Shell（同步读取全部输出）
     * @return 返回值
    */
    public ShellOperation shell() {
        return new ShellOperation(this);
    }

    /**
     * PTY 交互式终端（实时输入输出）
     * @return 返回值
    */
    public TerminalOperation terminal() {
        return new TerminalOperation(this);
    }

    /**
     * 隧道操作（正向/反向/动态）
     * @return 返回值
    */
    public ForwardOperation forward() {
        return new ForwardOperation(this);
    }

    /**
     * 在既有连接上新开 SFTP 通道（复用当前已认证会话，不新建立连接）。
     * <p>
     * 返回的通道 {@code close} 只关闭 SFTP 通道，不关闭会话本身；
     * 会话生命周期由调用方（SSH 连接池）统一管理，适用于批量操作复用同一连接。
     * </p>
     *
     * @return SFTP 客户端（复用会话）
     * @throws IllegalStateException 会话未建立或已关闭
     */
    public SftpClient sftp() {
        return SftpClient.of(getSession(), username, host, port);
    }

    /**
     * 是否已建立有效连接（会话存在且未关闭）
     *
     * @return true 表示已连接
     */
    public boolean isConnected() {
        ClientSession s = session;
        return s != null && !s.isClosed();
    }

    ClientSession getSession() {
        return session;
    }

    // ==================== ExecOperation ====================

    @Getter
    public static class ExecOperation {
        /**
         * 客户端实例
         */
        private final SshClient client;
        /**
         * command
         */
        private String command;
        /**
         * 本次命令执行/读取超时时间（毫秒）；为空时使用客户端默认值。
         */
        private Long timeoutMillis;

        /**
         * Exec Operation
         * @param client SSH 客户端
         * @return 返回值
        */
        ExecOperation(SshClient client) {
            this.client = client;
        }

        /**
         * Command
         * @param cmd 字符串
         * @return 返回值
        */
        public ExecOperation command(String cmd) {
            this.command = cmd;
            return this;
        }

        /**
         * 设置本次命令执行/读取超时时间。
         *
         * @param timeoutMs 超时时间（毫秒）
         * @return 命令操作
         */
        public ExecOperation timeout(long timeoutMs) {
            if (timeoutMs <= 0) {
                throw new IllegalArgumentException("命令超时时间必须大于 0 毫秒");
            }
            this.timeoutMillis = timeoutMs;
            return this;
        }

        /**
         * 执行
         * @return 返回值
        */
        public ExecResult execute() {
            try {
                var channel = client.getSession().createExecChannel(command);
                // MINA SSHD 标准用法: 先绑定输出流再打开通道,
                // exec 通道的 inverted 流在部分版本下不可用, 统一使用显式流收集输出
                var stdoutBuf = new java.io.ByteArrayOutputStream();
                var stderrBuf = new java.io.ByteArrayOutputStream();
                channel.setOut(stdoutBuf);
                channel.setErr(stderrBuf);

                channel.open().verify(EXEC_OPEN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                // 只等 CLOSED 会让「启动后台进程后立刻退出」的命令卡满等待上限：
                // 后台子进程仍持有通道管道，通道要等它退出才关闭，而退出码其实早已送达。
                // 先等 exit-status，再给数据流一个短暂的 EOF 窗口，兼顾输出完整与响应速度。
                java.util.Set<org.apache.sshd.client.channel.ClientChannelEvent> completed = channel.waitFor(
                        java.util.EnumSet.of(org.apache.sshd.client.channel.ClientChannelEvent.EXIT_STATUS,
                                org.apache.sshd.client.channel.ClientChannelEvent.CLOSED), executionTimeoutMillis());
                if (completed.contains(org.apache.sshd.client.channel.ClientChannelEvent.TIMEOUT)) {
                    channel.close();
                    throw new SshClientException("SSH 命令执行超时: " + command, null);
                }
                channel.waitFor(java.util.EnumSet.of(org.apache.sshd.client.channel.ClientChannelEvent.EOF),
                        EXEC_OUTPUT_DRAIN_MILLIS);
                Integer status = channel.getExitStatus();
                int exitCode = status == null ? -1 : status;
                channel.close();
                return new ExecResult(exitCode, stdoutBuf.toString(StandardCharsets.UTF_8),
                        stderrBuf.toString(StandardCharsets.UTF_8));
            } catch (Exception e) {
                throw new SshClientException("SSH 命令执行失败: " + command, e);
            }
        }

        /**
         * 取本次命令的等待上限。
         *
         * @return 毫秒
         */
        private long executionTimeoutMillis() {
            return timeoutMillis == null
                    ? TimeUnit.SECONDS.toMillis(client.execTimeoutSeconds)
                    : timeoutMillis;
        }

        /**
         * 执行And获取Output
         * @return 返回值
        */
        public String executeAndGetOutput() {
            return execute().stdout();
        }
        /**
         * 执行And获取ExitCode
         * @return 返回值
        */
        public int executeAndGetExitCode() {
            return execute().exitCode();
        }

        /**
         * 流式执行（阻塞到命令结束）：stdout / stderr 逐行回调，同时保留完整输出。
         * <p>用于需要实时滚动输出的长命令（安装、打包、备份等）。</p>
         *
         * @param stdoutLine stdout 每一行的回调（null 表示不回调）
         * @param stderrLine stderr 每一行的回调（null 表示不回调）
         * @return 执行结果（exitCode + 完整 stdout/stderr）
         */
        public ExecResult stream(Consumer<String> stdoutLine, Consumer<String> stderrLine) {
            try {
                var channel = client.getSession().createExecChannel(command);
                var stdoutBuf = new java.io.ByteArrayOutputStream();
                var stderrBuf = new java.io.ByteArrayOutputStream();
                // 同时写入完整缓冲与按行回调（tee）
                channel.setOut(new TeeOutputStream(stdoutBuf,
                        stdoutLine == null ? null : new LineOutputStream(stdoutLine)));
                channel.setErr(new TeeOutputStream(stderrBuf,
                        stderrLine == null ? null : new LineOutputStream(stderrLine)));

                channel.open().verify(EXEC_OPEN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                java.util.Set<org.apache.sshd.client.channel.ClientChannelEvent> completed = channel.waitFor(
                        java.util.EnumSet.of(org.apache.sshd.client.channel.ClientChannelEvent.EXIT_STATUS,
                                org.apache.sshd.client.channel.ClientChannelEvent.CLOSED), executionTimeoutMillis());
                if (completed.contains(org.apache.sshd.client.channel.ClientChannelEvent.TIMEOUT)) {
                    channel.close();
                    throw new SshClientException("SSH 流式命令执行超时: " + command, null);
                }
                channel.waitFor(java.util.EnumSet.of(org.apache.sshd.client.channel.ClientChannelEvent.EOF),
                        EXEC_OUTPUT_DRAIN_MILLIS);
                Integer status = channel.getExitStatus();
                int exitCode = status == null ? -1 : status;
                channel.close();
                return new ExecResult(exitCode, stdoutBuf.toString(StandardCharsets.UTF_8),
                        stderrBuf.toString(StandardCharsets.UTF_8));
            } catch (Exception e) {
                throw new SshClientException("SSH 流式命令执行失败: " + command, e);
            }
        }

        /**
         * 流式执行（阻塞）：stdout / stderr 合并逐行回调。
         *
         * @param lineConsumer 每一行输出（含 stderr）的回调
         * @return 执行结果
         */
        public ExecResult stream(Consumer<String> lineConsumer) {
            return stream(lineConsumer, lineConsumer);
        }

        /**
         * 持续跟随（非阻塞）：用于 {@code tail -f} 等不主动退出的命令，输出逐行回调，
         * 直到调用方关闭返回的句柄。
         *
         * @param lineConsumer 每一行输出的回调
         * @return 可关闭句柄（关闭即中断远端命令与读取）
         */
        public StreamHandle follow(Consumer<String> lineConsumer) {
            try {
                var channel = client.getSession().createExecChannel(command);
                var lineStream = new LineOutputStream(lineConsumer);
                channel.setOut(lineStream);
                channel.setErr(lineStream);
                channel.open().verify(EXEC_OPEN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                return new StreamHandle(channel);
            } catch (Exception e) {
                throw new SshClientException("SSH follow 失败: " + command, e);
            }
        }
    }

    // ==================== ShellOperation ====================

    @Getter
    public static class ShellOperation {
        /**
         * 客户端实例
         */
        private final SshClient client;
        /**
         * channel
         */
        private ChannelShell channel;

        /**
         * Shell Operation
         * @param client SSH 客户端
         * @return 返回值
        */
        ShellOperation(SshClient client) {
            this.client = client;
        }

        /**
         * 连接
         * @return 返回值
        */
        public ShellOperation connect() {
            try {
                channel = client.getSession().createShellChannel();
                channel.setupSensibleDefaultPty();
                channel.open().verify(client.sessionTimeout, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new SshClientException("Shell 连接失败", e);
            }
            return this;
        }

        /**
         * 发送
         * @param command 字符串
         * @return 返回值
         * @throws IOException 异常
        */
        public ShellOperation send(String command) throws IOException {
            channel.getInvertedIn().write((command + "\n").getBytes());
            channel.getInvertedIn().flush();
            return this;
        }

        /**
         * 读取All
         * @return 返回值
         * @throws IOException 异常
        */
        public String readAll() throws IOException {
            StringBuilder sb = new StringBuilder();
            try (InputStream in = channel.getInvertedOut()) {
                byte[] buf = new byte[8192];
                int len;
                while ((len = in.read(buf)) != -1) {
                    sb.append(new String(buf, 0, len));
                }
            }
            return sb.toString();
        }

        /**
         * 关闭
        */
        public void close() {
            try {
                channel.close();
            } catch (Exception e) {
                log.debug("[ssh] 关闭通道失败，已忽略: {}", e.getMessage());
            }
        }
    }

    // ==================== ForwardOperation（正向/反向/动态隧道） ====================

    @Getter
    public static class ForwardOperation {
        /**
         * 客户端实例
         */
        private final SshClient client;
        /**
         * local Port
         */
        private int localPort;
        /**
         * remote Host
         */
        private String remoteHost;
        /**
         * remote Port
         */
        private int remotePort;
        /**
         * dynamic
         */
        private boolean dynamic;
        /**
         * is Remote
         */
        private boolean remote;
        /**
         * bind Address
         */
        private String bindAddress = "127.0.0.1";
        /**
         * actual Port
         */
        private int actualPort = -1;

        /**
         * Forward Operation
         * @param client SSH 客户端
         * @return 返回值
        */
        ForwardOperation(SshClient client) {
            this.client = client;
        }

        /**
         * 正向隧道（本地端口转发） <p>将本地端口的流量转发到远程主机端口。</p>
         * @param localPort 整数
         * @param remoteHost 字符串
         * @param remotePort 整数
         * @return 返回值
        */
        public ForwardOperation local(int localPort, String remoteHost, int remotePort) {
            this.localPort = localPort;
            this.remoteHost = remoteHost;
            this.remotePort = remotePort;
            this.dynamic = false;
            this.remote = false;
            return this;
        }

        /**
         * 反向隧道（远程端口转发） <p>将远程端口的流量转发到本地主机端口。适用于将内网服务暴露到外网。</p>
         * @param localHost 字符串
         * @param localPort 整数
         * @param remotePort 整数
         * @return 返回值
        */
        public ForwardOperation remote(int remotePort, String localHost, int localPort) {
            this.localPort = localPort;
            this.remoteHost = localHost;
            this.remotePort = remotePort;
            this.dynamic = false;
            this.remote = true;
            return this;
        }

        /**
         * 动态隧道（SOCKS5 代理） <p>将本地端口作为 SOCKS5 代理，所有通过该端口的连接都经由 SSH 转发。</p>
         * @param localPort 整数
         * @return 返回值
        */
        public ForwardOperation dynamic(int localPort) {
            this.localPort = localPort;
            this.dynamic = true;
            this.remote = false;
            return this;
        }

        /**
         * 绑定Address
         * @param address 字符串
         * @return 返回值
        */
        public ForwardOperation bindAddress(String address) {
            this.bindAddress = address;
            return this;
        }

        /**
         * 开始
         * @return 返回值
        */
        public AutoCloseable start() {
            try {
                if (dynamic) {
                    return startDynamic();
                }
                if (remote) {
                    return startRemote();
                }
                return startLocal();
            } catch (Exception e) {
                throw new SshClientException("隧道启动失败", e);
            }
        }

        /**
         * 开始Local
         * @return 返回值
         * @throws IOException 异常
        */
        private AutoCloseable startLocal() throws IOException {
            SshdSocketAddress bindAddr = new SshdSocketAddress(bindAddress, localPort);
            SshdSocketAddress remoteAddr = new SshdSocketAddress(remoteHost, remotePort);
            PortForwardingTracker tracker = client.getSession().createLocalPortForwardingTracker(bindAddr, remoteAddr);
            this.actualPort = resolveActualPort(tracker, localPort);
            log.info("正向隧道启动: {}:{} → {}:{}", bindAddress, actualPort, remoteHost, remotePort);
            return tracker;
        }

        /**
         * 开始Remote
         * @return 返回值
         * @throws IOException 异常
        */
        private AutoCloseable startRemote() throws IOException {
            SshdSocketAddress remoteAddr = new SshdSocketAddress(bindAddress, remotePort);
            SshdSocketAddress localAddr = new SshdSocketAddress(remoteHost, localPort);
            AutoCloseable tracker = client.getSession().createRemotePortForwardingTracker(remoteAddr, localAddr);
            // 反向隧道不能像 startLocal 那样回填真实端口：监听发生在**远端**，
            // 本地拿不到 sshd 实际绑定的端口。请求传 0 时这里仍是 0，
            // 属于「调用方要知道该去连哪」就必须自己指定固定端口的约束，
            // 不是回填漏了 —— 日志里也照实打印请求值，不编造一个本地端口出来。
            this.actualPort = localPort;
            log.info("反向隧道启动: 远程{}:{} → 本地{}:{}（反向隧道端口在远端分配，{} 不可回填）",
                    bindAddress, remotePort, remoteHost, localPort, "actualPort");
            return tracker;
        }

        /**
         * 开始Dynamic
         * @return 返回值
         * @throws IOException 异常
        */
        private AutoCloseable startDynamic() throws IOException {
            SshdSocketAddress bindAddr = new SshdSocketAddress(bindAddress, localPort);
            PortForwardingTracker tracker = client.getSession().createDynamicPortForwardingTracker(bindAddr);
            this.actualPort = resolveActualPort(tracker, localPort);
            log.info("动态隧道(SOCKS5)启动: {}:{}", bindAddress, actualPort);
            return tracker;
        }

        /**
         * 取实际绑定的本地端口。
         *
         * <p>端口写 0（或负数）表示「让系统分配」。此时<b>不能</b>把 0 当成端口记下来：
         * 调用方拿到的会是 0，随后连本地端口时必然连不上 —— 表现是
         * 「隧道开了但用不了」，且没有任何报错。</p>
         *
         * <p>MINA 的 {@link PortForwardingTracker#getBoundAddress()} 给出的是真正
         * bind 成功的地址，这里据此回填；只有它拿不到端口时才退回请求值，
         * 并且此时如果请求值本身就是 0，就明确报错而不是静默留 0。</p>
         *
         * @param tracker     端口转发跟踪器
         * @param requestedPort 调用方请求的端口（0/负数 = 自动分配）
         * @return 实际端口
         */
        private static int resolveActualPort(PortForwardingTracker tracker, int requestedPort) {
            try {
                SshdSocketAddress bound = tracker.getBoundAddress();
                int port = bound == null ? -1 : bound.getPort();
                if (port > 0) {
                    return port;
                }
            } catch (Exception e) {
                log.debug("[ssh] 读取实际绑定端口失败，回退请求值", e);
            }
            if (requestedPort <= 0) {
                throw new IllegalStateException(
                        "隧道已建立但无法确定实际本地端口（请求端口=" + requestedPort + "）");
            }
            return requestedPort;
        }
    }

    // ==================== TunnelDefinition（隧道定义） ====================

    @Getter
    public static class TunnelDefinition {
        public enum Type { LOCAL, REMOTE, DYNAMIC }

        /**
         * 类型
         */
        private final Type type;
        /**
         * local Port
         */
        private final int localPort;
        /**
         * remote Host
         */
        private final String remoteHost;
        /**
         * remote Port
         */
        private final int remotePort;

        /**
         * 创建 TunnelDefinition 实例
         * @param type type
         * @param int int
         * @param String String
         * @param int int
         */
        private TunnelDefinition(Type type, int localPort, String remoteHost, int remotePort) {
            this.type = type;
            this.localPort = localPort;
            this.remoteHost = remoteHost;
            this.remotePort = remotePort;
        }

        /**
         * 正向隧道: 本地 localPort → 远程 remoteHost:remotePort
         * @param localPort 整数
         * @param remoteHost 字符串
         * @param remotePort 整数
         * @return 返回值
        */
        public static TunnelDefinition local(int localPort, String remoteHost, int remotePort) {
            return new TunnelDefinition(Type.LOCAL, localPort, remoteHost, remotePort);
        }

        /**
         * 反向隧道: 远程 remotePort → 本地 remoteHost:localPort
         * @param localHost 字符串
         * @param localPort 整数
         * @param remotePort 整数
         * @return 返回值
        */
        public static TunnelDefinition remote(int remotePort, String localHost, int localPort) {
            return new TunnelDefinition(Type.REMOTE, localPort, localHost, remotePort);
        }

        /**
         * 动态隧道: 本地 SOCKS5 代理
         * @param localPort 整数
         * @return 返回值
        */
        public static TunnelDefinition dynamic(int localPort) {
            return new TunnelDefinition(Type.DYNAMIC, localPort, null, 0);
        }
    }

    // ==================== TerminalOperation（PTY 实时终端） ====================

    @Getter
    public static class TerminalOperation {
        /**
         * 客户端实例
         */
        private final SshClient client;
        /**
         * pty
         */
        private boolean pty = true;
        /**
         * width
         */
        private int width = 80;
        /**
         * height
         */
        private int height = 24;
        /**
         * 终端类型（TERM）。远端据此决定颜色数量与转义序列能力。
         *
         * <p>原来固定 {@code vt100}：那是 8 色、无 Unicode 宽度概念的终端，
         * `ls --color`、vim、htop 都会退化。默认值保持不变以免静默改变现有调用方，
         * 平台侧通过 {@link #ptyType(String)} 显式下发（配置项 {@code ssh.terminal-type}）。
         */
        private String ptyType = "vt100";
        /**
         * channel
         */
        private ChannelShell channel;
        /**
         * input Stream
         */
        private InputStream inputStream;
        /**
         * output Stream
         */
        private OutputStream outputStream;
        /**
         * 是否已连接
         */
        private volatile boolean connected = false;
        /**
         * output Callback
         */
        private Consumer<String> outputCallback;
        /**
         * close Callback
         */
        private Runnable closeCallback;
        /**
         * reader Thread
         */
        private Thread readerThread;
        /**
         * output Buffer
         */
        private final StringBuilder outputBuffer = new StringBuilder();
        /**
         * waiting For Prompt
         */
        private volatile boolean waitingForPrompt = false;
        /**
         * expected Prompt
         */
        private String expectedPrompt = "";
        /**
         * prompt Latch
         */
        private CountDownLatch promptLatch = new CountDownLatch(1);

        /**
         * Terminal Operation
         * @param client SSH 客户端
         * @return 返回值
        */
        TerminalOperation(SshClient client) {
            this.client = client;
        }

        /**
         * Pty
         * @param v 布尔值
         * @return 返回值
        */
        public TerminalOperation pty(boolean v) {
            this.pty = v;
            return this;
        }
        /**
         * Width
         * @param w 整数
         * @return 返回值
        */
        public TerminalOperation width(int w) {
            this.width = w;
            return this;
        }
        /**
         * Height
         * @param h 整数
         * @return 返回值
        */
        public TerminalOperation height(int h) {
            this.height = h;
            return this;
        }
        /**
         * 终端类型（TERM），如 xterm-256color / xterm / screen-256color / vt100。
         *
         * @param v 终端类型；空值或空串时沿用 {@code vt100}
         * @return 返回值
        */
        public TerminalOperation ptyType(String v) {
            this.ptyType = v;
            return this;
        }
        /**
         * OnOutput
         * @param callback 参数
         * @return 返回值
        */
        public TerminalOperation onOutput(Consumer<String> callback) {
            this.outputCallback = callback;
            return this;
        }
        /**
         * On关闭
         * @param callback 可运行任务
         * @return 返回值
        */
        public TerminalOperation onClose(Runnable callback) {
            this.closeCallback = callback;
            return this;
        }

        /**
         * 连接
         * @return 返回值
        */
        public TerminalOperation connect() {
            try {
                PtyChannelConfiguration ptyConfig = new PtyChannelConfiguration();
                ptyConfig.setPtyType(StringUtils.isBlank(ptyType) ? "vt100" : ptyType);
                ptyConfig.setPtyColumns(width);
                ptyConfig.setPtyLines(height);

                channel = client.getSession().createShellChannel(ptyConfig, null);
                channel.setUsePty(pty);
                channel.open().verify(client.sessionTimeout, TimeUnit.SECONDS);

                inputStream = channel.getInvertedOut();
                outputStream = channel.getInvertedIn();
                connected = true;
                startReaderThread();
                log.info("PTY 终端连接成功: {}x{} term={}", width, height, ptyConfig.getPtyType());
            } catch (Exception e) {
                throw new SshClientException("PTY 连接失败", e);
            }
            return this;
        }

        /**
         * 开始ReaderThread
         * <p>
         * 使用阻塞式 read：连接建立后远端立即下发的 MOTD / 提示符会被立刻取到。
         * 不能用 available() 轮询——MINA inverted 流在刚连接时 available() 可能为 0，
         * 会导致首批输出要等到按键或 resize 才出现。通道关闭时 read() 返回 -1 退出。
         */
        private void startReaderThread() {
// 守护/后台线程：有独立生命周期，不适合交给通用执行器
            readerThread = new Thread(() -> {
                byte[] buf = new byte[4096];
                try {
                    int len;
                    while (connected && (len = inputStream.read(buf)) != -1) {
                        if (len > 0) {
                            String data = new String(buf, 0, len, StandardCharsets.UTF_8);
                            synchronized (outputBuffer) {
                                outputBuffer.append(data);
                            }
                            if (outputCallback != null) {
                                outputCallback.accept(data);
                            }
                            if (waitingForPrompt && outputBuffer.toString().contains(expectedPrompt)) {
                                promptLatch.countDown();
                            }
                        }
                    }
                } catch (Exception e) {
                    if (connected) {
                        log.debug("终端读取异常: {}", e.getMessage());
                    }
                }
                if (closeCallback != null) {
                    closeCallback.run();
                }
            }, "ssh-terminal-reader");
            readerThread.setDaemon(true);
            readerThread.start();
        }

        /**
         * 发送
         * @param command 字符串
         * @return 返回值
         * @throws IOException 异常
        */
        public TerminalOperation send(String command) throws IOException {
            if (!connected) {
                throw new SshClientException("终端未连接", null);
            }
            outputStream.write((command + "\n").getBytes());
            outputStream.flush();
            return this;
        }

        /**
         * 发送Raw
         * @param input 字符串
         * @return 返回值
         * @throws IOException 异常
        */
        public TerminalOperation sendRaw(String input) throws IOException {
            if (!connected) {
                throw new SshClientException("终端未连接", null);
            }
            outputStream.write(input.getBytes());
            outputStream.flush();
            return this;
        }

        /**
         * 发送Key
         * @param key 字符串
         * @return 返回值
         * @throws IOException 异常
        */
        public TerminalOperation sendKey(String key) throws IOException {
            if (!connected) {
                throw new SshClientException("终端未连接", null);
            }
            switch (key.toLowerCase()) {
                case "ctrl+c" -> outputStream.write(new byte[]{3});
                case "ctrl+d" -> outputStream.write(new byte[]{4});
                case "ctrl+z" -> outputStream.write(new byte[]{26});
                case "enter" -> outputStream.write(new byte[]{13});
                case "tab" -> outputStream.write(new byte[]{9});
                default -> outputStream.write(key.getBytes());
            }
            outputStream.flush();
            return this;
        }

        /**
         * 读取Buffer
         * @return 返回值
        */
        public String readBuffer() {
            synchronized (outputBuffer) {
                String data = outputBuffer.toString();
                outputBuffer.setLength(0);
                return data;
            }
        }

        /**
         * 读取Until
         * @param expected 字符串
         * @param timeoutMs 长整数
         * @return 返回值
         * @throws InterruptedException 异常
        */
        public String readUntil(String expected, long timeoutMs) throws InterruptedException {
            waitingForPrompt = true;
            expectedPrompt = expected;
            promptLatch = new CountDownLatch(1);
            boolean found = promptLatch.await(timeoutMs, TimeUnit.MILLISECONDS);
            waitingForPrompt = false;
            String output = readBuffer();
            if (!found) {
                log.warn("等待超时: {}", expected);
            }
            return output;
        }

        /**
         * 关闭
        */
        public void close() {
            connected = false;
            try {
                if (channel != null) {
                    channel.close();
                }
            } catch (Exception e) {
                log.debug("PTY 关闭异常: {}", e.getMessage());
            }
            if (closeCallback != null) {
                closeCallback.run();
            }
        }

        /**
         * 是否Connected
         * @return 返回值
        */
        public boolean isConnected() {
            return connected;
        }
    }

    // ==================== 流式辅助 ====================

    /**
     * 按行切分输出流：累积字节，遇到换行即回调一行（兼容 \n 与 \r\n）。
     */
    static final class LineOutputStream extends OutputStream {
        /**
         * 行缓冲
         */
        private final java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        /**
         * 行回调
         */
        private final Consumer<String> consumer;

        /**
         * Line Output Stream
         * @param consumer 参数
         * @return 返回值
        */
        LineOutputStream(Consumer<String> consumer) {
            this.consumer = consumer;
        }

        @Override
        public synchronized void write(int b) {
            if (b == '\n') {
                flushLine();
            } else if (b != '\r') {
                buffer.write(b);
            }
        }

        @Override
        public synchronized void write(byte[] bytes, int off, int len) {
            for (int i = off; i < off + len; i++) {
                int c = bytes[i] & 0xFF;
                if (c == '\n') {
                    flushLine();
                } else if (c != '\r') {
                    buffer.write(c);
                }
            }
        }

        /**
         * 输出当前缓冲的一行
         */
        private void flushLine() {
            String line = buffer.toString(StandardCharsets.UTF_8);
            buffer.reset();
            try {
                consumer.accept(line);
            } catch (Exception e) {
                // 回调异常不影响通道读取
                log.debug("[ssh] 行回调消费失败，已忽略: {}", e.getMessage());
            }
        }

        /**
         * 输出末尾残余（无换行结尾的最后一行）
         */
        synchronized void flushRemaining() {
            if (buffer.size() > 0) {
                flushLine();
            }
        }
    }

    /**
     * 分流输出流：写入同时转发到主缓冲与可选的第二输出流。
     */
    static final class TeeOutputStream extends OutputStream {
        /**
         * 主输出（完整缓冲）
         */
        private final OutputStream main;
        /**
         * 第二输出（按行回调），可为 null
         */
        private final OutputStream second;

        /**
         * Tee Output Stream
         * @param main 输出流
         * @param second 输出流
         * @return 返回值
        */
        TeeOutputStream(OutputStream main, OutputStream second) {
            this.main = main;
            this.second = second;
        }

        @Override
        public void write(int b) throws IOException {
            main.write(b);
            if (second != null) {
                second.write(b);
            }
        }

        @Override
        public void write(byte[] bytes, int off, int len) throws IOException {
            main.write(bytes, off, len);
            if (second != null) {
                second.write(bytes, off, len);
            }
        }

        @Override
        public void flush() throws IOException {
            main.flush();
            if (second != null) {
                second.flush();
            }
        }
    }

    /**
     * follow 句柄：关闭即中断远端命令通道。
     */
    public static final class StreamHandle implements AutoCloseable {
        /**
         * exec 通道
         */
        private final org.apache.sshd.client.channel.ChannelExec channel;

        /**
         * Stream Handle
         * @param channel 参数
         * @return 返回值
        */
        StreamHandle(org.apache.sshd.client.channel.ChannelExec channel) {
            this.channel = channel;
        }

        @Override
        public void close() {
            try {
                if (channel != null && !channel.isClosed()) {
                    channel.close(false);
                }
            } catch (Exception e) {
                log.debug("[ssh] 关闭通道失败，已忽略: {}", e.getMessage());
            }
        }
    }

    // ==================== ExecResult ====================

    /**
     * ExecResult
     * @param exitCode exit编码，不允许为 null
     * @param stdout 方法入参 stdout
     * @param stderr 方法入参 stderr
     * @return 结果值
     */
    public record ExecResult(int exitCode, String stdout, String stderr) {
        /**
         * 获取Output
         * @return 返回值
        */
        public String getOutput() {
            return stdout;
        }
    }

    // ==================== Builder ====================

    public static class Builder {
        /**
         * 主机地址
         */
        private String host;
        /**
         * 端口号
         */
        private int port = 22;
        /**
         * 登录用户名
         */
        private String username;
        /**
         * 登录密码
         */
        private String password;
        /**
         * private Key Path
         */
        private String privateKeyPath;
        /**
         * 连接超时时间（毫秒）
         */
        private int connectTimeout = 30;
        /**
         * 会话超时时间
         */
        private int sessionTimeout = 30;
        /**
         * 命令执行/读取超时时间（秒），默认 60s，慢链路可调大
         */
        private long execTimeoutSeconds = 60L;
        /**
         * 主机密钥校验策略，默认 accept-new
         */
        private HostKeyPolicy hostKeyPolicy = HostKeyPolicy.ACCEPT_NEW;
        /**
         * 已知主机密钥库路径
         */
        private java.nio.file.Path knownHostsPath = HostKeyVerifiers.defaultKnownHostsPath();
        /**
         * 认证类型（PASSWORD / PUBLIC_KEY / SSH_AGENT / NONE；空则连接时推断）
         */
        private String authType;
        /**
         * ssh-agent 套接字路径（仅 SSH_AGENT 用）
         */
        private String agentSocket;

        /**
         * 设置主机密钥校验策略。
         *
         * @param p 策略
         * @return 链式句柄
         */
        public Builder hostKeyPolicy(HostKeyPolicy p) {
            this.hostKeyPolicy = p == null ? HostKeyPolicy.ACCEPT_NEW : p;
            return this;
        }

        /**
         * 指定 known_hosts 路径（同一客户端管理多套指纹时区分）。
         *
         * @param p 路径
         * @return 链式句柄
         */
        public Builder knownHostsPath(java.nio.file.Path p) {
            this.knownHostsPath = p;
            return this;
        }

        /**
         * Host
         * @param h 字符串
         * @return 返回值
        */
        public Builder host(String h) {
            this.host = h;
            return this;
        }
        /**
         * Port
         * @param p 整数
         * @return 返回值
        */
        public Builder port(int p) {
            this.port = p;
            return this;
        }
        /**
         * Username
         * @param u 字符串
         * @return 返回值
        */
        public Builder username(String u) {
            this.username = u;
            return this;
        }
        /**
         * Password
         * @param p 字符串
         * @return 返回值
        */
        public Builder password(String p) {
            this.password = p;
            return this;
        }
        /**
         * PrivateKey
         * @param path 字符串
         * @return 返回值
        */
        public Builder privateKey(String path) {
            this.privateKeyPath = path;
            return this;
        }
        /**
         * AuthType（PASSWORD / PUBLIC_KEY / SSH_AGENT / NONE）
         * @param t 字符串
         * @return 返回值
         */
        public Builder authType(String t) {
            this.authType = t;
            return this;
        }
        /**
         * AgentSocket（ssh-agent 套接字路径，空则读 SSH_AUTH_SOCK）
         * @param p 路径
         * @return 返回值
         */
        public Builder agentSocket(String p) {
            this.agentSocket = p;
            return this;
        }
        /**
         * 连接Timeout
         * @param t 整数
         * @return 返回值
        */
        public Builder connectTimeout(int t) {
            this.connectTimeout = t;
            return this;
        }
        /**
         * SessionTimeout
         * @param t 整数
         * @return 返回值
        */
        public Builder sessionTimeout(int t) {
            this.sessionTimeout = t;
            return this;
        }
        /**
         * 命令执行/读取 Timeout（秒）
         * @param t 长整数
         * @return 返回值
        */
        public Builder execTimeout(long t) {
            this.execTimeoutSeconds = t;
            return this;
        }

        /**
         * 构建
         * @return 返回值
        */
        public SshClient build() {
            if (host == null) {
                throw new IllegalArgumentException("host 不能为空");
            }
            if (username == null) {
                throw new IllegalArgumentException("username 不能为空");
            }
            return new SshClient(this);
        }
    }

    public static class SshClientException extends RuntimeException {
        /**
         * 创建 SshClientException 实例
         * @param msg msg
         * @param Throwable Throwable
         */
        public SshClientException(String msg, Throwable cause) {
            super(msg, cause);
        }
    }
}
