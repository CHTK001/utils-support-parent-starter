package com.chua.common.support.network.server.proxy;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.filter.ServerFilter;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import com.chua.common.support.utils.StringUtils;

/**
 * 基于原生 JDK {@link java.net.ServerSocket} 的 SOCKS5 代理服务器。
 *
 * <p>继承 {@link AbstractProxyServer}，自动获得多 acceptor 并行、Semaphore 连接限流、
 * TCP_NODELAY、32KB ThreadLocal 转发缓冲、CompletableFuture 双向转发等高并发基础设施。</p>
 *
 * <p>实现 RFC 1928 标准协议，支持：</p>
 * <ul>
 *     <li>无认证（{@code 0x00}）与用户名/口令认证（{@code 0x02}）</li>
 *     <li>{@code CONNECT} 命令（IPv4、域名、IPv6）</li>
 *     <li>{@code BIND} 与 {@code UDP ASSOCIATE} 命令框架（仅占位，详细处理可在子类扩展）</li>
 * </ul>
 *
 * <h2>使用方式</h2>
 * <pre>{@code
 * Socks5ProxyServer server = new Socks5ProxyServer(setting, "user", "pass");
 * server.start();
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi({"socks5-proxy"})
public class Socks5ProxyServer extends AbstractProxyServer {

    // ==================== SOCKS5 协议常量 ====================

    /**
     * 版本
     */
    protected static final byte VERSION = 0x05;
    /**
     * Method_no_auth
     */
    protected static final byte METHOD_NO_AUTH = 0x00;
    /**
     * Method_user_pass
     */
    protected static final byte METHOD_USER_PASS = 0x02;
    /**
     * Method_no_acceptable
     */
    protected static final byte METHOD_NO_ACCEPTABLE = (byte) 0xFF;
    /**
     * User_pass_version
     */
    protected static final byte USER_PASS_VERSION = 0x01;
    /**
     * User_pass_ok
     */
    protected static final byte USER_PASS_OK = 0x00;
    /**
     * User_pass_fail
     */
    protected static final byte USER_PASS_FAIL = 0x01;
    /**
     * Cmd_connect
     */
    protected static final byte CMD_CONNECT = 0x01;
    /**
     * Cmd_bind
     */
    protected static final byte CMD_BIND = 0x02;
    /**
     * Cmd_udp_associate
     */
    protected static final byte CMD_UDP_ASSOCIATE = 0x03;
    /**
     * Atyp_ipv4
     */
    protected static final byte ATYP_IPV4 = 0x01;
    /**
     * Atyp_domain
     */
    protected static final byte ATYP_DOMAIN = 0x03;
    /**
     * Atyp_ipv6
     */
    protected static final byte ATYP_IPV6 = 0x04;
    /**
     * Rep_success
     */
    protected static final byte REP_SUCCESS = 0x00;
    /**
     * Rep_general_failure
     */
    protected static final byte REP_GENERAL_FAILURE = 0x01;
    /**
     * Rep_not_allowed
     */
    protected static final byte REP_NOT_ALLOWED = 0x02;
    /**
     * Rep_network_unreachable
     */
    protected static final byte REP_NETWORK_UNREACHABLE = 0x03;
    /**
     * Rep_host_unreachable
     */
    protected static final byte REP_HOST_UNREACHABLE = 0x04;
    /**
     * Rep_refused
     */
    protected static final byte REP_REFUSED = 0x05;
    /**
     * Rep_ttl_expired
     */
    protected static final byte REP_TTL_EXPIRED = 0x06;
    /**
     * Rep_cmd_unsupported
     */
    protected static final byte REP_CMD_UNSUPPORTED = 0x07;
    /**
     * Rep_atyp_unsupported
     */
    protected static final byte REP_ATYP_UNSUPPORTED = 0x08;

    // ==================== 实例字段 ====================

    /**
     * Username
     */
    protected final String username;
    /**
     * 密码
     */
    protected final String password;
    /**
     * Connect超时MS
     */
    protected final int connectTimeoutMs;
    /**
     * Read超时MS
     */
    protected final int readTimeoutMs;

    /**
     * 域名解析超时（毫秒）。
     */
    private static final long DNS_TIMEOUT_MS = 3000L;

    /**
     * 域名解析专用平台线程池（start 创建、stop 关闭）。
     *
     * <p>{@code ATYP_DOMAIN} 由代理解析：直接在连接处理线程里
     * {@code new InetSocketAddress(domain, port)} 会同步调用 getaddrinfo，
     * 虚拟线程上这是原生阻塞并会**pin 住载体线程**——恶意客户端并发灌入大量
     * 不可解析域名就能把所有载体线程钉死，其余连接全部停摆。这里用固定大小的
     * 平台线程池 + 超时隔离，既不让 pinning 扩散，也给解析设上界。</p>
     */
    private java.util.concurrent.ThreadPoolExecutor dnsPool;

    // ==================== 构造函数 ====================

    /**
     * 创建 Socks5ProxyServer 实例
     * @param setting setting
     */
    public Socks5ProxyServer(ServerSetting setting) {
        this(setting, null, null);
    }

    /**
     * 创建 Socks5ProxyServer 实例
     * @param setting setting
     * @param username 用户名，不允许为 null
     * @param password 密码，不允许为 null
     */
    public Socks5ProxyServer(ServerSetting setting, String username, String password) {
        this(setting, username, password, 5000, 30000);
    }

    /**
     * 创建 Socks5ProxyServer 实例
     * @param setting setting
     * @param username username
     * @param password password
     * @param connectTimeoutMs connectTimeoutMs
     * @param readTimeoutMs readTimeoutMs
     */
    public Socks5ProxyServer(ServerSetting setting, String username, String password,
                             int connectTimeoutMs, int readTimeoutMs) {
        super(setting);
        this.username = username;
        this.password = password;
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
    }

    /**
     * 添加过滤
     */
    @Override
    public Socks5ProxyServer addFilter(ServerFilter filter) {
        super.addFilter(filter);
        return this;
    }

    /**
     * 启动：先建域名解析池，再交给父类开始监听。
     */
    @Override
    protected void doStart() {
        // core=0 + 有界队列：忙时拒绝（AbortPolicy）而不是无限排队占内存
        dnsPool = new java.util.concurrent.ThreadPoolExecutor(0, 4, 60L,
                java.util.concurrent.TimeUnit.SECONDS,
                new java.util.concurrent.ArrayBlockingQueue<>(64),
                r -> {
                    Thread t = new Thread(r, "socks5-dns");
                    t.setDaemon(true);
                    return t;
                },
                new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
        try {
            super.doStart();
        } catch (RuntimeException e) {
            dnsPool.shutdownNow();
            dnsPool = null;
            throw e;
        }
    }

    /**
     * 停止：关监听并回收域名解析池。
     */
    @Override
    protected void doStop() {
        super.doStop();
        if (dnsPool != null) {
            dnsPool.shutdownNow();
            dnsPool = null;
        }
    }

    /**
     * 解析域名（线程池隔离 + 超时）。
     *
     * @param host 域名
     * @param port 端口
     * @return 目标地址；空域名/解析失败/超时/排队已满返回 null
     */
    protected InetSocketAddress resolveDomain(String host, int port) {
        if (StringUtils.isEmpty(host)) {
            return null;
        }
        java.util.concurrent.ThreadPoolExecutor pool = dnsPool;
        if (pool == null) {
            // 未经 start() 直接调用（单元测试/内嵌使用）：退化为同步解析
            try {
                return new InetSocketAddress(host, port);
            } catch (Exception e) {
                return null;
            }
        }
        java.util.concurrent.Future<InetAddress> future;
        try {
            future = pool.submit(() -> InetAddress.getByName(host));
        } catch (java.util.concurrent.RejectedExecutionException e) {
            log.debug("[socks5] 域名解析排队已满，拒绝 {}: {}", host, e.getMessage());
            return null;
        }
        try {
            return new InetSocketAddress(future.get(DNS_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS),
                    port);
        } catch (java.util.concurrent.TimeoutException e) {
            future.cancel(true);
            log.debug("[socks5] 域名解析超时: {}", host);
            return null;
        } catch (Exception e) {
            log.debug("[socks5] 域名解析失败 {}: {}", host, e.getMessage());
            return null;
        }
    }

    /**
     * 获取ProtocolType
     */
    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.TCP;
    }

    // ==================== 连接处理 ====================

    /**
     * 处理单个客户端连接：SOCKS5 认证协商 → 读取请求 → 建立后端连接 → 双向转发。
     * <p>复用父类 {@link AbstractProxyServer#forwardBidirectional} 进行高效双向传输。</p>
     */
    @Override
    protected void handleConnection(Socket clientSocket) {
        InetSocketAddress remote = (InetSocketAddress) clientSocket.getRemoteSocketAddress();
        try {
            // IP 名单/防火墙过滤器（若挂载）：SOCKS5 没有可直接复用的状态码，
            // 与 tcp-proxy 同口径直接断开；必须放在握手之前，避免向被拒来源泄露任何协议信息。
            if (!allowClient(clientSocket)) {
                log.debug("[socks5] 客户端被 IP 过滤器拒绝: {}", remote);
                return;
            }
            InputStream in = clientSocket.getInputStream();
            OutputStream out = clientSocket.getOutputStream();
            clientSocket.setSoTimeout(readTimeoutMs);
            if (!negotiateAuth(in, out)) {
                return;
            }
            Socks5Request request = readRequest(in);
            if (request == null) {
                return;
            }
            handleCommand(clientSocket, in, out, request);
        } catch (Exception e) {
            log.debug("[socks5] 处理异常: {}", e.getMessage());
        } finally {
            closeQuietly(clientSocket);
            log.debug("[socks5] 连接关闭: {}", remote);
        }
    }

    // ==================== SOCKS5 协议实现 ====================

    /**
     * NegotiateAuth
     * @param in 方法入参 in
     * @param out 方法入参 out
     * @return 是否成功（true 表示成功）
     * @throws IOException 异常
    */
    protected boolean negotiateAuth(InputStream in, OutputStream out) throws IOException {
        int ver = in.read();
        if (ver != VERSION) {
            return false;
        }
        int nMethods = in.read();
        if (nMethods <= 0) {
            return false;
        }
        byte[] methods = readBytes(in, nMethods);
        boolean authEnabled = StringUtils.isNotEmpty(username);
        if (authEnabled) {
            boolean supports = false;
            for (byte m : methods) {
                if (m == METHOD_USER_PASS) {
                    supports = true;
                    break;
                }
            }
            if (!supports) {
                out.write(new byte[]{VERSION, METHOD_NO_ACCEPTABLE});
                out.flush();
                return false;
            }
            out.write(new byte[]{VERSION, METHOD_USER_PASS});
            out.flush();
            return doUserPassAuth(in, out);
        }
        boolean supports = false;
        for (byte m : methods) {
            if (m == METHOD_NO_AUTH) {
                supports = true;
                break;
            }
        }
        if (!supports) {
            out.write(new byte[]{VERSION, METHOD_NO_ACCEPTABLE});
            out.flush();
            return false;
        }
        out.write(new byte[]{VERSION, METHOD_NO_AUTH});
        out.flush();
        return true;
    }

    /**
     * DoUserPassAuth
     * @param in 方法入参 in
     * @param out 方法入参 out
     * @return 是否成功（true 表示成功）
     * @throws IOException 异常
    */
    protected boolean doUserPassAuth(InputStream in, OutputStream out) throws IOException {
        int ver = in.read();
        if (ver != USER_PASS_VERSION) {
            return false;
        }
        int ulen = in.read();
        if (ulen <= 0) {
            return false;
        }
        byte[] uBytes = readBytes(in, ulen);
        int plen = in.read();
        if (plen <= 0) {
            return false;
        }
        byte[] pBytes = readBytes(in, plen);
        String u = new String(uBytes, java.nio.charset.StandardCharsets.UTF_8);
        String p = new String(pBytes, java.nio.charset.StandardCharsets.UTF_8);
        boolean ok = username.equals(u) && (password == null ? p == null : password.equals(p));
        out.write(new byte[]{USER_PASS_VERSION, ok ? USER_PASS_OK : USER_PASS_FAIL});
        out.flush();
        return ok;
    }

    /**
     * 读取Request
     * @param in 方法入参 in
     * @return Socks5请求 对象
     * @throws IOException 异常
    */
    protected Socks5Request readRequest(InputStream in) throws IOException {
        int ver = in.read();
        int cmd = in.read();
        int rsv = in.read();
        if (ver != VERSION || rsv != 0x00) {
            return null;
        }
        int atyp = in.read();
        InetSocketAddress target;
        switch (atyp) {
            case ATYP_IPV4:
                byte[] ipv4 = readBytes(in, 4);
                int port = readPort(in);
                try { target = new InetSocketAddress(InetAddress.getByAddress(ipv4), port); }
                catch (UnknownHostException e) {
                    log.warn("SOCKS5 域名/IPv4 解析失败 [{}]: {}", atyp, e.getMessage());
                    target = null;
                }
                break;
            case ATYP_DOMAIN:
                int len = in.read();
                if (len <= 0) {
                    return null;
                }
                byte[] domainBytes = readBytes(in, len);
                String domain = new String(domainBytes, java.nio.charset.StandardCharsets.UTF_8);
                int port2 = readPort(in);
                target = resolveDomain(domain, port2);
                break;
            case ATYP_IPV6:
                byte[] ipv6 = readBytes(in, 16);
                int port3 = readPort(in);
                try { target = new InetSocketAddress(InetAddress.getByAddress(ipv6), port3); }
                catch (UnknownHostException e) {
                    log.warn("SOCKS5 域名/IPv6 解析失败 [{}]: {}", atyp, e.getMessage());
                    target = null;
                }
                break;
            default:
                return null;
        }
        return new Socks5Request((byte) cmd, target);
    }

    /**
     * 处理Command
     * @param clientSocket clientSocket
     * @param in in
     * @param out out
     * @param request request
     */
    protected void handleCommand(Socket clientSocket, InputStream in, OutputStream out,
                                 Socks5Request request) throws IOException {
        if (request.command == CMD_CONNECT) {
            handleConnect(clientSocket, out, request.target);
        } else {
            writeReply(out, REP_CMD_UNSUPPORTED, new InetSocketAddress(0));
        }
    }

    /**
     * 处理连接
     * @param clientSocket 客户端Socket，不允许为 null
     * @param out 方法入参 out
     * @param target 目标，不允许为 null
     * @return 返回值
     * @throws IOException 异常
    */
    protected void handleConnect(Socket clientSocket, OutputStream out, InetSocketAddress target) throws IOException {
        if (target == null || target.isUnresolved()) {
            writeReply(out, REP_HOST_UNREACHABLE, new InetSocketAddress(0));
            return;
        }
        Socket backend;
        try {
            backend = new Socket();
            backend.connect(target, connectTimeoutMs);
            backend.setSoTimeout(readTimeoutMs);
            // 自建后端 Socket 不会走 AbstractProxyServer 的统一 NODELAY 设置
            try {
                backend.setTcpNoDelay(setting.isTcpNoDelay());
            } catch (java.net.SocketException e) {
                log.debug("[socks5-proxy] 设置后端 TCP_NODELAY 失败: {}", e.getMessage());
            }
        } catch (IOException e) {
            byte rep;
            if (e instanceof java.net.ConnectException) {
                rep = REP_REFUSED;
            } else if (e instanceof java.net.NoRouteToHostException) {
                rep = REP_HOST_UNREACHABLE;
            } else {
                rep = REP_NETWORK_UNREACHABLE;
            }
            writeReply(out, rep, new InetSocketAddress(0));
            return;
        }
        writeReply(out, REP_SUCCESS, new InetSocketAddress(0));
        forwardBidirectional(clientSocket, backend);
    }

    /**
     * 写入Reply
     * @param bindAddr 绑定Addr，不允许为 null
     * @param out 方法入参 out
     * @param rep 方法入参 rep
     * @return 返回值
     * @throws IOException 异常
    */
    protected void writeReply(OutputStream out, byte rep, InetSocketAddress bindAddr) throws IOException {
        out.write(new byte[]{VERSION, rep, 0x00, ATYP_IPV4, 0, 0, 0, 0, 0, 0});
        out.flush();
    }

    /**
     * SOCKS5 客户端请求。
     * @param command 方法入参 command
     * @param target 目标，不允许为 null
     * @return 结果值
     */
    public record Socks5Request(byte command, InetSocketAddress target) {
    }
}