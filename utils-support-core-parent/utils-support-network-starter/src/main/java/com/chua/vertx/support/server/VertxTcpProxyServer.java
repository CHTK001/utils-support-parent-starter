package com.chua.vertx.support.server;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.proxy.ProxyTargetResolver;
import com.chua.common.support.spi.annotations.Spi;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.VertxOptions;
import io.vertx.core.net.NetClient;
import io.vertx.core.net.NetClientOptions;
import io.vertx.core.net.NetServer;
import io.vertx.core.net.NetServerOptions;
import io.vertx.core.net.NetSocket;
import lombok.extern.slf4j.Slf4j;

import java.net.InetSocketAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 基于 Vert.x 事件循环的 TCP 代理服务器,与 {@link com.chua.common.support.network.server.proxy.TcpProxyServer}
 * 能力对齐,但转发完全走事件循环(netSocket.管道转为 双向泵送),无每连接虚拟线程开销:
 * <ul>
 *   <li>前端连接接入后,通过 {@link ProxyTargetResolver} 解析后端地址</li>
 *   <li>{@link NetClient} 建立后端连接,双向 {@code pipeTo} 转发(背压自动处理)</li>
 *   <li>任一方关闭,另一方随之关闭</li>
 * </ul>
 *
 * @author CH
 * @since 2026/08/16
 */
@Slf4j
@Spi("vertx-tcp-proxy")
public class VertxTcpProxyServer extends AbstractServer {

    /**
     * 目标解析器
    */
    private final ProxyTargetResolver<InetSocketAddress> targetResolver;
    /**
     * Vertx
    */
    private Vertx vertx;
    /**
     * NET服务器
    */
    private NetServer netServer;
    /**
     * 共享同一端口的监听实例集合（单实例只用一个 event loop，需要多实例摊负载）
     */
    private final java.util.List<NetServer> netServers = new java.util.concurrent.CopyOnWriteArrayList<>();
    /**
     * NET客户端
    */
    private NetClient netClient;

    /**
     * 创建 vertxtcp代理服务端 实例
     * @param setting setting
     */
    public VertxTcpProxyServer(ServerSetting setting) {
        super(setting);
 // 与 tcp代理服务端 一致:SPI 加载时 解析器 未提供,拒绝所有连接,调用方自行注入
        this.targetResolver = remote -> null;
    }

    /**
     * 创建 vertxtcp代理服务端 实例
     * @param setting setting
     * @param targetResolver 代理Target解析器
     */
    public VertxTcpProxyServer(ServerSetting setting, ProxyTargetResolver<InetSocketAddress> targetResolver) {
        super(setting);
        this.targetResolver = targetResolver;
    }

    /**
     * 创建 vertxtcp代理服务端 实例
     * @param setting setting
     * @param backend inetSocket地址
     */
    public VertxTcpProxyServer(ServerSetting setting, InetSocketAddress backend) {
        super(setting);
        this.targetResolver = remote -> backend;
    }

    /**
     * 执行开始
    */
    @Override
    protected void doStart() {
        rejectStreamEncryption("字节透传代理，加解密必须由端点完成");
        try {
            var opts = new VertxOptions()
                    .setEventLoopPoolSize(Math.max(Runtime.getRuntime().availableProcessors(), 2))
                    .setWorkerPoolSize(Math.max(setting.getWorkerThreads(),
                            Runtime.getRuntime().availableProcessors() * 4))
                    .setPreferNativeTransport(true);
            vertx = Vertx.vertx(opts);
            netClient = vertx.createNetClient(new NetClientOptions()
                    .setTcpNoDelay(setting.isTcpNoDelay())
                    .setConnectTimeout(setting.getReadTimeout())
 // 后端连接 TCP 性能优化:fast打开 加速握手,quickACK 减 ACK 延迟
                    // 注意:不使用 TCP_CORK——小报文场景下它延迟发送最多 200ms,吞吐暴跌
                    .setTcpFastOpen(true)
                    .setTcpQuickAck(true)
                    .setReconnectAttempts(0));

            var options = new NetServerOptions()
                    .setHost(setting.getHost())
                    .setPort(setting.getPort())
                    .setTcpNoDelay(setting.isTcpNoDelay())
                    .setAcceptBacklog(Math.max(setting.getBacklog(), 2048))
                    .setReuseAddress(setting.isSoReuseAddr())
                    // 收发缓冲：显式 so*Buf 优先，未显式回落协议下限
                    .setReceiveBufferSize(setting.resolveSoRcvBuf(Math.max(setting.getBufferSize(), 16384)))
                    .setSendBufferSize(setting.resolveSoSndBuf(Math.max(setting.getBufferSize(), 16384)))
                    .setTcpQuickAck(true)
                    .setTcpFastOpen(true)
                    .setTcpKeepAlive(true);
            // 多实例共享监听：与 VertxHttpProxyServer / VertxHttpServer 同口径。
            // Vert.x 5 单个 NetServer 只用一个 event loop，单实例会把所有连接压到同一
            // loop（实测 64 并发 p50 6.3ms、QPS 7~9K）。每个实例必须在独立线程里进入
            // runOnContext —— Vert.x 对非 Vert.x 线程按 threadId 做 sticky 绑定。
            int maxInstances = 8;
            int defaultInstances = Math.max(1,
                    Math.min(Runtime.getRuntime().availableProcessors(), maxInstances));
            int configuredInstances = Integer.getInteger("plugin.vertx.tcp.proxy.instances", 0);
            int instances = configuredInstances > 0 ? configuredInstances : defaultInstances;
            final int listenPort = setting.getPort();
            var latch = new CountDownLatch(instances);
            var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
            for (int i = 0; i < instances; i++) {
                Thread starter = new Thread(() -> vertx.runOnContext(ignored -> {
                    try {
                        NetServer one = vertx.createNetServer(options);
                        one.connectHandler(this::handleProxy)
                                .listen(listenPort, setting.getHost())
                                .onComplete(ar -> {
                                    if (ar.succeeded()) {
                                        netServers.add(one);
                                    } else {
                                        failure.compareAndSet(null, ar.cause());
                                    }
                                    latch.countDown();
                                });
                    } catch (Throwable t) {
                        failure.compareAndSet(null, t);
                        latch.countDown();
                    }
                }), "vertx-tcp-proxy-starter-" + i);
                starter.setDaemon(true);
                starter.start();
            }
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new RuntimeException("Vertx TcpProxyServer 监听启动超时");
            }
            if (failure.get() != null) {
                throw new RuntimeException("Vertx TcpProxyServer 监听失败: " + failure.get().getMessage(),
                        failure.get());
            }
            if (!netServers.isEmpty()) {
                setting.setPort(netServers.get(0).actualPort());
            }
            log.info("Vertx TcpProxyServer started on {}:{} (instances={}, eventLoops={}, reactive=true)",
                    setting.getHost(), setting.getPort(), netServers.size(),
                    Runtime.getRuntime().availableProcessors());
        } catch (Exception e) {
            throw new RuntimeException("Vertx TcpProxyServer 启动失败", e);
        }
    }

    /**
     * 执行停止
    */
    @Override
    protected void doStop() {
        for (NetServer one : netServers) {
            try {
                one.close();
            } catch (Exception e) {
                log.debug("[vertx] 关闭服务失败，已忽略: {}", e.getMessage());
            }
        }
        if (!netServers.isEmpty()) {
            log.info("Vertx TcpProxyServer stopped (instances={})", netServers.size());
            netServers.clear();
        }
        if (netServer != null) {
            try {
                netServer.close();
            } catch (Exception e) {
                log.debug("[vertx] 关闭服务失败，已忽略: {}", e.getMessage());
            }
        }
        if (netClient != null) {
            try {
                netClient.close();
            } catch (Exception e) {
                log.debug("[vertx] 关闭服务失败，已忽略: {}", e.getMessage());
            }
        }
        if (vertx != null) {
            try {
                vertx.close();
            } catch (Exception e) {
                log.debug("[vertx] 关闭服务失败，已忽略: {}", e.getMessage());
            }
        }
    }

    /**
     * 获取协议类型
    */
    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.TCP;
    }

    /**
     * 处理代理
     *
     * @param front front
     */
    private void handleProxy(NetSocket front) {
        InetSocketAddress backend;
        try {
            InetSocketAddress remote = front.remoteAddress() != null
                    ? new InetSocketAddress(front.remoteAddress().host(), front.remoteAddress().port())
                    : null;
            backend = targetResolver.resolve(remote);
        } catch (Exception e) {
            log.warn("vertx-tcp-proxy 解析后端地址失败: {}", e.getMessage(), e);
            front.close();
            return;
        }
        if (backend == null || backend.getPort() <= 0) {
            log.warn("vertx-tcp-proxy 后端地址无效: {}", backend);
            front.close();
            return;
        }
        // 关键:先暂停前端,防止客户端数据在 pipeTo 安装前(后端连接建立期间)于
 // 流 模式下被丢弃——数据早于 on成功 到达 front 时会丢失,后端收不到
 // 完整请求 → 不回显 → 客户端挂起。连接成功后 resume 交由 管道转为 消费。
        front.pause();
        Future<NetSocket> connectFuture = netClient.connect(backend.getPort(), backend.getHostString());
        connectFuture.onSuccess(back -> {
            // 双向字节泵：显式 handler + 背压（与 VertxHttpProxyServer 同构）。
            // 不用 pipeTo：它的流管道状态机在 1KiB 小包下比直接 write 多一层开销，
            // 而这里只需要「读到就写、写不动就 pause、drain 后 resume」这一条最小回路。
            front.handler(buf -> {
                back.write(buf);
                if (back.writeQueueFull()) {
                    front.pause();
                    back.drainHandler(v -> front.resume());
                }
            });
            back.handler(buf -> {
                front.write(buf);
                if (front.writeQueueFull()) {
                    back.pause();
                    front.drainHandler(v -> back.resume());
                }
            });
            // 关闭传播：任一端关闭/异常即关两端（pipeTo 的 EOF 语义由 closeHandler 承担）
            front.closeHandler(v -> back.close());
            back.closeHandler(v -> front.close());
            front.exceptionHandler(e -> {
                front.close();
                back.close();
            });
            back.exceptionHandler(e -> {
                front.close();
                back.close();
            });
            front.resume();
            log.debug("vertx-tcp-proxy: {} -> {}:{}", front.remoteAddress(), backend.getHostString(),
                      backend.getPort());
        }).onFailure(err -> {
            log.debug("vertx-tcp-proxy 连接后端 {}:{} 失败: {}", backend.getHostString(), backend.getPort(),
                      err.getMessage());
            front.close();
        });
    }
}