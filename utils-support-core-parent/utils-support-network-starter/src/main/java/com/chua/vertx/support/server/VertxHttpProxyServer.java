package com.chua.vertx.support.server;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.proxy.ProxyTargetResolver;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.spi.annotations.Spi;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.VertxOptions;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerOptions;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import lombok.extern.slf4j.Slf4j;

import java.net.InetSocketAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 基于 Vert.x 事件循环的 HTTP 反向代理服务器，与
 * {@link com.chua.common.support.network.server.proxy.TcpProxyServer} 对齐。
 *
 * <p>接收前端 HTTP 请求 → 按 {@link ProxyTargetResolver} 解析后端地址 →
 * 经 HTTP客户端 转发后端 → 回传响应。全链路事件循环异步，天然高吞吐。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi("vertx-http-proxy")
public class VertxHttpProxyServer extends AbstractServer {

    /**
     * 后端地址解析器
     */
    private final ProxyTargetResolver<InetSocketAddress> targetResolver;

    /**
     * Vertx
    */
    private Vertx vertx;
    /**
     * 服务器
    */
    private HttpServer server;
    /**
     * 共享同一端口的监听实例集合（单实例只用一个 event loop，需要多实例摊负载）
     */
    private final java.util.List<HttpServer> servers = new java.util.concurrent.CopyOnWriteArrayList<>();
    /**
     * HTTP客户端
    */
    private HttpClient httpClient;

    /**
     * 创建 vertxhttp代理服务端 实例
     * @param setting setting
     */
    public VertxHttpProxyServer(ServerSetting setting) {
        super(setting);
 // 与 tcp代理服务端 一致：SPI 加载时 解析器 未提供，拒绝所有连接，调用方自行注入
        this.targetResolver = remote -> null;
    }

    /**
     * 创建 vertxhttp代理服务端 实例
     * @param setting setting
     * @param targetResolver 代理Target解析器
     */
    public VertxHttpProxyServer(ServerSetting setting, ProxyTargetResolver<InetSocketAddress> targetResolver) {
        super(setting);
        this.targetResolver = targetResolver;
    }

    /**
     * 创建 vertxhttp代理服务端 实例
     * @param setting setting
     * @param backend inetSocket地址
     */
    public VertxHttpProxyServer(ServerSetting setting, InetSocketAddress backend) {
        super(setting);
        this.targetResolver = remote -> backend;
    }

    /**
     * 执行开始
    */
    @Override
    protected void doStart() {
        rejectStreamEncryption("HTTP 代理按明文 CONNECT/转发设计，加密请让端点或下游自行处理");
        try {
            var opts = new VertxOptions()
                    .setEventLoopPoolSize(Math.max(Runtime.getRuntime().availableProcessors(), 2))
                    .setWorkerPoolSize(Math.max(setting.getWorkerThreads(),
                            Runtime.getRuntime().availableProcessors() * 4))
                    .setPreferNativeTransport(true);
            vertx = Vertx.vertx(opts);
            // 后端连接池大小：Vert.x 5 把池配置从 HttpClientOptions 移到 PoolOptions，
            // 默认 http1MaxSize=5。不显式放大时 64 并发全部堵在 5 条后端连接上
            // （实测代理 QPS 380~1159、p50 45~195ms，纯粹是排队而不是转发成本）。
            // 池大小与前端并发同量级，避免成为瓶颈。
            int http1PoolSize = Integer.getInteger("plugin.vertx.http.proxy.poolSize",
                    Math.max(setting.getMaxConcurrency(), 64));
            var poolOptions = new io.vertx.core.http.PoolOptions()
                    .setHttp1MaxSize(http1PoolSize);
            httpClient = vertx.createHttpClient(new HttpClientOptions()
                    .setTcpNoDelay(true)
                    .setConnectTimeout(setting.getReadTimeout())
                    .setKeepAlive(true)
                    .setKeepAliveTimeout(60)
                    .setPipelining(true)
                    .setPipeliningLimit(16)
                    .setProtocolVersion(io.vertx.core.http.HttpVersion.HTTP_1_1)
                    .setTcpFastOpen(true)
                    .setTcpQuickAck(true), poolOptions);
            log.info("vertx-http-proxy 后端连接池 http1MaxSize={}", http1PoolSize);

            var options = new HttpServerOptions()
                    .setHost(setting.getHost())
                    .setPort(setting.getPort())
                    .setAcceptBacklog(Math.max(setting.getBacklog(), 2048))
                    .setReuseAddress(setting.isSoReuseAddr())
                    .setMaxHeaderSize(16384)
                    .setTcpNoDelay(setting.isTcpNoDelay())
                    // 吞吐优化:TCP_QUICKACK/FastOpen/KeepAlive(不用 TCP_CORK,理由同前)
                    .setReceiveBufferSize(Math.max(setting.getBufferSize(), 16384))
                    .setSendBufferSize(Math.max(setting.getBufferSize(), 16384))
                    .setTcpQuickAck(true)
                    .setTcpFastOpen(true)
                    .setTcpKeepAlive(true);
            // 多实例共享监听：Vert.x 5 的单个 HttpServer 只用一个 event loop，
            // 所有连接都会压到同一个 loop 上（实测 4 并发 p50 5.9ms、64 并发 p50 78ms，
            // 完全被串行化）。每个实例必须在独立线程里进入 runOnContext —— Vert.x 对
            // 非 Vert.x 线程按 threadId 做 sticky event-loop 绑定，同一线程多次调用仍
            // 落同一个 loop。
            int maxInstances = 8;
            int defaultInstances = Math.max(1,
                    Math.min(Runtime.getRuntime().availableProcessors(), maxInstances));
            int configuredInstances = Integer.getInteger("plugin.vertx.http.proxy.instances", 0);
            int instances = configuredInstances > 0 ? configuredInstances : defaultInstances;
            final int listenPort = setting.getPort();
            var latch = new CountDownLatch(instances);
            var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
            for (int i = 0; i < instances; i++) {
                Thread starter = new Thread(() -> vertx.runOnContext(ignored -> {
                    try {
                        HttpServer one = vertx.createHttpServer(options);
                        one.requestHandler(this::handleProxy)
                                .listen(listenPort, setting.getHost())
                                .onComplete(ar -> {
                                    if (ar.succeeded()) {
                                        servers.add(one);
                                    } else {
                                        failure.compareAndSet(null, ar.cause());
                                    }
                                    latch.countDown();
                                });
                    } catch (Throwable t) {
                        failure.compareAndSet(null, t);
                        latch.countDown();
                    }
                }), "vertx-http-proxy-starter-" + i);
                starter.setDaemon(true);
                starter.start();
            }
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new RuntimeException("Vertx HttpProxyServer 监听启动超时");
            }
            if (failure.get() != null) {
                throw new RuntimeException("Vertx HttpProxyServer 监听失败: " + failure.get().getMessage(),
                        failure.get());
            }
            if (!servers.isEmpty()) {
                setting.setPort(servers.get(0).actualPort());
            }
            log.info("Vertx HttpProxyServer started on {}:{} (instances={}, eventLoops={}, reactive=true, pool={})",
                    setting.getHost(), setting.getPort(), servers.size(),
                    Runtime.getRuntime().availableProcessors(), http1PoolSize);
        } catch (Exception e) {
            throw new RuntimeException("Vertx HttpProxyServer 启动失败", e);
        }
    }

    /**
     * 代理处理：解析后端 → HTTP客户端 转发 → 回传响应。
     *
     * @param front 前端请求
     */
    private void handleProxy(HttpServerRequest front) {
        // 关键：本方法要到 httpClient.request() 的回调里才建立请求体管道，而这属于
        // 后续事件循环回合。若不在此处先 pause()，Vert.x 会在这段窗口内把请求体读完
        // 并丢弃（isEnded() 变 true），pipeTo 只能拿到 0 字节 —— 实测 POST 全部
        // 回空体（curl 200:0，上游只收到 64 个首包），GET 因无体所以正常。
        front.pause();
        InetSocketAddress backend;
        try {
            backend = targetResolver.resolve(null);
        } catch (Exception e) {
            log.warn("vertx-http-proxy 解析后端地址失败: {}", e.getMessage(), e);
            abortResponse(front.response(), e.getMessage());
            return;
        }
        if (backend == null || backend.getPort() <= 0) {
            log.warn("vertx-http-proxy 后端地址无效: {}", backend);
            abortResponse(front.response(), "后端地址无效");
            return;
        }
        // 转发到后端：方法/路径/查询串透传，请求体管道，响应回传
        Future<HttpClientRequest> reqFuture = httpClient.request(front.method(),
                backend.getPort(), backend.getHostString(), front.uri());
        reqFuture.onSuccess(req -> {
 // 请求头透传（主机 保留后端）
            // 必须跳过受限/逐跳头：把 Content-Length 复制到 HttpClientRequest 上，
            // Vert.x 会抛 "You must not set the Content-Length header"，异常在
            // promise 回调里被吞掉，前端就永远等不到响应（实测 GET 正常、POST 必挂死）。
            front.headers().forEach((name, value) -> {
                if (isForwardableRequestHeader(name)) {
                    req.putHeader(name, value);
                }
            });
            HttpServerResponse resp = front.response();
            // 统一走 pipeTo 透传请求体：Source 为空（GET/HEAD）时 PipeImpl 会在流结束
            // 时直接 end 目标，等价于 send()；入口已 pause()，pipeTo 内部自行 resume。
            front.pipeTo(req).onFailure(err -> abortResponse(resp, err.getMessage()));
            req.response().onSuccess(backResp -> forwardResponse(resp, backResp))
                    .onFailure(err -> abortResponse(resp, err.getMessage()));
        }).onFailure(err -> abortResponse(front.response(), err.getMessage()));
    }

    /**
     * 回传后端响应。
     *
     * @param resp      前端响应
     * @param backResp  后端响应
     */
    private void forwardResponse(HttpServerResponse resp,
                                 io.vertx.core.http.HttpClientResponse backResp) {
        resp.setStatusCode(backResp.statusCode());
        backResp.headers().forEach((name, value) -> {
            // 响应侧必须转发后端真实的 Content-Length：严格按长度读响应的客户端
            // 依赖它；不转发会让所有响应退化为 chunked，这类客户端全部失败。
            // Transfer-Encoding/Connection 等逐跳头由本端重新决定（见 isForwardableResponseHeader）。
            if (isForwardableResponseHeader(name)) {
                resp.putHeader(name, value);
            }
        });
        backResp.pipeTo(resp).onFailure(err -> abortResponse(resp, err.getMessage()));
    }

    /**
     * 请求侧：该头是否可转发到后端。
     *
     * <p>{@code Content-Length} 不能复制到 {@code HttpClientRequest}（Vert.x 会抛
     * "You must not set the Content-Length header"，异常被 promise 吞掉后前端永久挂起）；
     * {@code Transfer-Encoding} 由框架按实际写出量生成分帧；{@code Connection} /
     * {@code Keep-Alive} / {@code Host} / {@code Upgrade} 是逐跳/连接级语义，
     * 必须由本端重新决定。</p>
     *
     * @param name 头名
     * @return true 表示可转发
     */
    private boolean isForwardableRequestHeader(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase();
        return !("content-length".equals(lower)
                || "transfer-encoding".equals(lower)
                || "connection".equals(lower)
                || "keep-alive".equals(lower)
                || "host".equals(lower)
                || "upgrade".equals(lower));
    }

    /**
     * 响应侧：该头是否可转发到前端。
     *
     * <p>与请求侧的关键差异：{@code Content-Length} 必须原样转发——后端给出了响应体长度，
     * 严格按长度读取响应的客户端依赖它；不转发会让所有响应退化为 chunked，这类客户端
     * 全部失败。{@code Transfer-Encoding} 仍由 Vert.x 管理分帧（后端 chunked 时前端默认
     * 也按 chunked 写出），{@code Connection} / {@code Keep-Alive} / {@code Upgrade}
     * 是逐跳头，由本端重新决定。</p>
     *
     * @param name 头名
     * @return true 表示可转发
     */
    private boolean isForwardableResponseHeader(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase();
        return !("transfer-encoding".equals(lower)
                || "connection".equals(lower)
                || "keep-alive".equals(lower)
                || "upgrade".equals(lower));
    }

    /**
     * 统一失败收尾：响应未开始则补 502；头已写出则断开连接。
     *
     * <p>避免在响应已结束后再次 {@code end()} 触发
     * "Response has already been written" 异常洪流。</p>
     *
     * @param resp   前端响应
     * @param reason 失败原因
     */
    private void abortResponse(HttpServerResponse resp, String reason) {
        log.debug("vertx-http-proxy 转发失败: {}", reason);
        if (resp == null || resp.ended() || resp.closed()) {
            return;
        }
        try {
            if (resp.headWritten()) {
                resp.reset();
            } else {
                resp.setStatusCode(502).end();
            }
        } catch (Exception e) {
            log.debug("vertx-http-proxy 中止响应失败: {}", e.getMessage());
        }
    }

    /**
     * 执行停止
    */
    @Override
    protected void doStop() {
        // 先关多实例监听，再关客户端与 Vert.x 本身
        for (HttpServer one : servers) {
            try {
                one.close();
            } catch (Exception e) {
                log.debug("[vertx] 操作失败，已忽略: {}", e.getMessage());
            }
        }
        if (!servers.isEmpty()) {
            log.info("Vertx HttpProxyServer stopped (instances={})", servers.size());
            servers.clear();
        }
        if (server != null) {
            try {
                server.close();
            } catch (Exception e) {
                log.debug("[vertx] 操作失败，已忽略: {}", e.getMessage());
            }
        }
        if (httpClient != null) {
            try {
                httpClient.close();
            } catch (Exception e) {
                log.debug("[vertx] 操作失败，已忽略: {}", e.getMessage());
            }
        }
        if (vertx != null) {
            try {
                vertx.close();
            } catch (Exception e) {
                log.debug("[vertx] 操作失败，已忽略: {}", e.getMessage());
            }
        }
    }

    /**
     * 获取协议类型
    */
    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.HTTP;
    }
}