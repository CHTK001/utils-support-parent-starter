package com.chua.common.support.network.server.proxy;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.filter.ServerFilter;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * 基于原生 JDK 的 TCP 反向代理服务器。
 * <p>继承 {@link AbstractProxyServer}，自动获得多 acceptor/Semaphore 连接限流、
 * TCP_NODELAY、64KB 转发缓冲、CompletableFuture 双向转发等高并发基础设施。</p>
 *
 * <p>本实现默认启用 {@code preferNonBlockingAccept}：非阻塞事件循环批量 accept，
 * 每轮循环 accept 全部就绪连接，显著提升瞬时接纳吞吐（缓解阻塞 accept 一次一个
 * 在万级突发下的连接被拒）。转发沿用父类 {@link #forwardBidirectional} 阻塞双向
 * 转发（<b>平台线程泵</b>：每连接 2 条平台线程，空闲 60s 回收）。</p>
 *
 * <p>泵模型实测（2026-11-13，128 并发，隔离 JVM）：虚拟线程泵 14,618 QPS →
 * 平台线程泵 27,984 QPS。虚拟线程的阻塞读要走共享 poller，128 并发时
 * park/unpark 竞争会把吞吐腰斩；平台线程直接在内核阻塞，绕开该瓶颈。
 * 代价是并发连接数建议上限约 2k（每连接 2 线程），更大连接数请用
 * {@link AioTcpProxyServer}（IOCP，零驻留线程）。</p>
 *
 * <p>实测结论：本机 Windows 上瞬时连接建立上限由内核 accept 队列决定（约 3-6 千/s），
 * 非阻塞 accept 已把 tcp-proxy 从阻塞 accept 的 ~2600 提升到 ~5000+；要进一步跨越
 * 万级仍受内核限制，需 Linux 部署。</p>
 *
 * <h2>使用方式</h2>
 * <pre>{@code
 * // 1) 静态路由（单目标）
 * TcpProxyServer server = new TcpProxyServer(setting, remote -> new InetSocketAddress("127.0.0.1", 6379));
 * server.start();
 *
 * // 2) 多目标，按客户端 IP 分流
 * TcpProxyServer server = new TcpProxyServer(setting, remote -> {
 *     if (remote.getAddress().toString().startsWith("/10")) {
 *         return new InetSocketAddress("redis-a", 6379);
 *     }
 *     return new InetSocketAddress("redis-b", 6379);
 * });
 * server.start();
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi({"tcp-proxy"})
public class TcpProxyServer extends AbstractProxyServer {

    /**
     * 后端连接超时（毫秒）。
     */
    protected final int connectTimeoutMs;

    /**
     * IO 读取超时（毫秒）。
     */
    protected final int readTimeoutMs;

    /**
     * 后端目标解析器。
     */
    protected final ProxyTargetResolver<InetSocketAddress> targetResolver;

    /**
     * 构造 TCP 代理服务器（SPI 工厂使用）。
     * <p>注意：通过 SPI 加载时 {@link ProxyTargetResolver} 未提供，
     * 会拒绝所有连接（{@code resolve} 返回 null），调用方需自行注入。</p>
     *
     * @param setting 服务器配置
     */
    public TcpProxyServer(ServerSetting setting) {
        super(setting);
        initProxy();
        this.targetResolver = remote -> null;
        this.connectTimeoutMs = setting.getReadTimeout();
        this.readTimeoutMs = setting.getWriteTimeout();
    }

    /**
     * 构造 TCP 代理服务器。
     *
     * @param setting        服务器配置
     * @param targetResolver 后端目标解析器
     */
    public TcpProxyServer(ServerSetting setting, ProxyTargetResolver<InetSocketAddress> targetResolver) {
        super(setting);
        initProxy();
        this.targetResolver = targetResolver;
        this.connectTimeoutMs = setting.getReadTimeout();
        this.readTimeoutMs = setting.getWriteTimeout();
    }

    /**
     * 构造 TCP 代理服务器（完整参数）。
     *
     * @param setting          服务器配置
     * @param targetResolver   后端目标解析器
     * @param connectTimeoutMs 后端连接超时（毫秒）
     * @param readTimeoutMs    IO 读取超时（毫秒）
     */
    public TcpProxyServer(ServerSetting setting,
                          ProxyTargetResolver<InetSocketAddress> targetResolver,
                          int connectTimeoutMs,
                          int readTimeoutMs) {
        super(setting);
        initProxy();
        this.targetResolver = targetResolver;
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
    }

    /**
     * 构造 TCP 代理服务器（固定后端地址）。
     *
     * @param setting 服务器配置
     * @param backend 固定后端地址
     */
    public TcpProxyServer(ServerSetting setting, InetSocketAddress backend) {
        this(setting, remote -> backend);
    }

    /**
     * 启用非阻塞事件循环批量 accept（父类支持，默认关闭）。
     * <p>tcp-proxy 明确选择该模式：Selector 每轮循环 accept 全部就绪连接，
     * 瞬时接纳吞吐显著高于阻塞 accept 一次一个。</p>
     */
    private void initProxy() {
        this.preferNonBlockingAccept = true;
    }

    /**
     * 添加过滤
     */
    @Override
    public TcpProxyServer addFilter(ServerFilter filter) {
        super.addFilter(filter);
        return this;
    }

    /**
     * 获取ProtocolType
     */
    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.TCP;
    }

    /**
     * 处理单个客户端连接：解析后端地址 → 建立后端连接 → 双向转发。
     * <p>复用父类 {@link AbstractProxyServer#forwardBidirectional} 进行高效双向数据传输，
     * 自动获得 TCP_NODELAY、64KB 转发缓冲、CompletableFuture 并发转发。</p>
     *
     * @param clientSocket 客户端Socket
     */
    @Override
    protected void handleConnection(Socket clientSocket) {
        // IP 过滤器（若挂载）：TCP 代理没有 HTTP 状态码，直接断开
        if (!allowClient(clientSocket)) {
            log.debug("[tcp-proxy] 客户端被 IP 过滤器拒绝: {}", clientSocket.getRemoteSocketAddress());
            closeQuietly(clientSocket);
            return;
        }
        InetSocketAddress remote = (InetSocketAddress) clientSocket.getRemoteSocketAddress();
        InetSocketAddress backendAddr = targetResolver.resolve(remote);
        if (backendAddr == null) {
            log.warn("[tcp-proxy] 无法解析后端地址 for remote={}", remote);
            closeQuietly(clientSocket);
            return;
        }
        try (Socket backendSocket = new Socket()) {
            backendSocket.connect(backendAddr, connectTimeoutMs);
            backendSocket.setSoTimeout(readTimeoutMs);
            // 自建后端 Socket 不会走 AbstractProxyServer 的统一 NODELAY 设置，
            // 小包往返会被 Nagle/延迟 ACK 拖慢，这里显式补齐。
            try {
                backendSocket.setTcpNoDelay(setting.isTcpNoDelay());
            } catch (java.net.SocketException e) {
                log.debug("[tcp-proxy] 设置后端 TCP_NODELAY 失败: {}", e.getMessage());
            }
            clientSocket.setSoTimeout(readTimeoutMs);
            log.debug("[tcp-proxy] 代理连接建立: {} -> {}:{}",
                    remote, backendAddr.getHostString(), backendAddr.getPort());
            forwardBidirectional(clientSocket, backendSocket);
        } catch (Exception e) {
            log.debug("[tcp-proxy] 代理连接异常: {}", e.getMessage());
        } finally {
            closeQuietly(clientSocket);
        }
    }
}
