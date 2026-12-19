package com.chua.vertx.support.server;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.http.HttpHeader;
import com.chua.common.support.network.http.HttpMethod;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.server.ServerAttribute;
import com.chua.common.support.network.server.filter.ServerFilter;
import com.chua.common.support.network.server.filter.proxy.VertxWebSocketProxyServerFilter;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.request.FormFile;
import com.chua.common.support.network.server.request.ServerRequest;
import com.chua.common.support.network.server.response.ServerResponse;
import com.chua.common.support.network.ssl.SslUtils;
import com.chua.common.support.spi.annotations.Spi;
import io.vertx.core.Vertx;
import io.vertx.core.VertxOptions;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpServerOptions;
import io.vertx.core.net.PemKeyCertOptions;
import io.vertx.ext.web.Router;
import com.chua.common.support.utils.ThreadUtils;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;
import io.vertx.ext.web.handler.CorsHandler;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import lombok.extern.slf4j.Slf4j;
import java.util.List;
import com.chua.common.support.network.server.ServerAttribute;
import com.chua.common.support.network.server.response.ServerResponse;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.CollectionUtils;

/**
 * 基于 Vert.x 的 HTTP 服务器实现，支持同步阻塞和响应式两种模式。
 *
 * <p>职责：初始化 Vert.x HTTP 服务、网络参数、路由和请求响应适配层，并负责过滤器链执行、连接限制、跨域、WebSocket 消息分发及服务生命周期管理。</p>
 *
 * @author CH
 * @since 2026/07/16
 */
@Slf4j
@Spi({"vertx-http", "http"})
public class VertxHttpServer extends AbstractServer {

    /**
     * Vertx
    */
    private Vertx vertx;
    /**
     * 服务器实例列表。
     *
     * <p>Vert.x 的 HTTP server 单实例只用一个 event loop；多核吞吐必须在同一端口上
     * 创建多个共享监听的实例，由 Vert.x 在连接层轮询分发。</p>
     */
    private final java.util.List<io.vertx.core.http.HttpServer> servers =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    /**
     * 单机最多创建的 server 实例数（与 event loop 数对齐，避免线程过多）
     */
    private static final int MAX_SERVER_INSTANCES = 8;
    /**
     * 当前连接数（多实例共享）
     */
    private final java.util.concurrent.atomic.AtomicInteger activeConnections =
            new java.util.concurrent.atomic.AtomicInteger();
    /**
     * 虚拟线程池:处理器 执行
    */
    private java.util.concurrent.ExecutorService virtualThreadExecutor;
    /**
     * WebSocket 主题处理器映射
    */
    private final Map<String, List<com.chua.common.support.network.server.handler.ServerHandler>> wsTopicHandlers =
            new java.util.concurrent.ConcurrentHashMap<>();
    /**
     * 基准测试模式:跳过虚拟线程,直接在 事件 循环 执行
    */
    private final boolean benchmarkMode = "true".equals(System.getProperty("bench.fast"));

    /**
     * 内联分发：映射与过滤器链直接在事件循环线程内执行（与 NIO 的 `setting.isInlineDispatch()`
     * 同一开关；也可用 `-Dplugin.vertx.http.inline=true` 单独打开）。
     *
     * <p>只适用于非阻塞 handler——阻塞 handler 会占住 event loop，因此默认关闭。
     * 实测（3 核 Linux 容器、64 连接 depth=4 1 KiB）跳线程版 89K RPS / 39 µs，
     * 内联版 **201K RPS / 14 µs**（2.3×、CPU −65%），raw Vert.x 直连上限 294K。</p>
     */
    private final boolean inlineDispatch;

    /**
     * fast-path：绕开 {@code Router} + {@code BodyHandler}，直接从 {@code requestHandler}
     * 聚合请求体后派发（`-Dplugin.vertx.http.fast-path=true`，默认关闭）。
     *
     * <p>只处理「不需要 Router 能力」的请求——WebSocket 升级、multipart 上传、带 {@code Origin}
     * 的跨域请求、contextPath 不匹配的请求一律回退 {@code router.handle(req)}，保留原语义。
     * 收益与回归验证见能力矩阵 / 验收报告；**默认关闭，未做性能 A/B 前不得声称提升**。</p>
     */
    private final boolean fastPath;

    /**
     * 是否需要在请求上暴露 RoutingContext（惰性求值一次）。
     *
     * <p>现有实现里只有 {@code VertxWebSocketProxyServerFilter} 会读
     * {@link ServerAttribute#VERTX_ROUTING_CONTEXT}；没有该过滤器时就不设置，让请求的
     * 属性表保持惰性（省掉每请求一个 {@code ConcurrentHashMap}）。过滤器集合在
     * {@code start()} 时确定，故在 {@code doStart()} 里失效重算。</p>
     */
    private volatile Boolean exposeRoutingContext;

    /**
     * 响应式
    */
    private boolean reactive;

    /**
     * 创建 vertxhttp服务端 实例
     * @param setting setting
     */
    public VertxHttpServer(ServerSetting setting) {
        super(setting);
        this.inlineDispatch = setting.isInlineDispatch()
                || Boolean.parseBoolean(System.getProperty("plugin.vertx.http.inline", "false"));
        this.fastPath = Boolean.parseBoolean(System.getProperty("plugin.vertx.http.fast-path", "false"));
    }

    /**
     * 支持reactor
    */
    @Override
    public boolean supportsReactor() {
        return true;
    }

    /**
     * 获取协议类型
    */
    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.HTTP;
    }

    /**
     * 传输家族：Netty（Vert.x），可选择框架自带的 native 传输。
     *
     * @return NETTY
     */
    @Override
    protected com.chua.common.support.network.server.io.TransportFamily transportFamily() {
        return com.chua.common.support.network.server.io.TransportFamily.NETTY;
    }

    /**
     * 执行开始
    */
    @Override
    protected void doStart() {
        rejectStreamEncryption("HTTP 实现请改用 ServerSetting#ssl（SslConfig.auto 或 keyStore/pem）启用 TLS");
        this.reactive = setting.isReactor();
        // 过滤器集合在 start 时确定：让 needRoutingContext() 重新判定一次
        this.exposeRoutingContext = null;
        int eventLoopPoolSize = setting.resolveEventLoops();
        int workerPoolSize = setting.resolveWorkerThreads();

        var opts = new VertxOptions()
                .setEventLoopPoolSize(eventLoopPoolSize)
                .setWorkerPoolSize(workerPoolSize)
                .setPreferNativeTransport(true);
        vertx = Vertx.vertx(opts);

        boolean isWindows = com.chua.common.support.lang.cmd.WindowsConPtyProcess.isWindows();
        var httpOpts = new HttpServerOptions()
                .setHost(setting.getHost())
                .setPort(setting.getPort())
                // 关键:header/请求行必须用紧凑缓冲,不能直接用 maxRequestSize(默认 10MB),
                // 否则 Vert.x 为每个连接分配 10MB 头缓冲,高并发下内存暴涨、吞吐暴跌
                .setMaxHeaderSize(Math.min(16384, (int) setting.getMaxRequestSize()))
                .setMaxChunkSize((int) setting.getMaxRequestSize())
                .setMaxInitialLineLength(Math.min(8192, (int) setting.getMaxRequestSize()))
                .setAcceptBacklog(Math.max(setting.getBacklog(), 65536))
 // 吞吐优化:TCP_QUICKACK 减少 ACK 延迟,keepalive 复用
                .setTcpQuickAck(true)
                // 注意:不使用 TCP_CORK——它延迟发送最多 200ms 合并小包,小响应(echo/JSON)每次都要
                // 等 200ms 才发出,低并发下吞吐暴跌(实测 Linux 2 核 @256 从 ~5k 掉到 ~1k)。
 // HTTP 头部/主体 合并由 Vert.x 自身缓冲完成,无需内核 cork。
                .setTcpKeepAlive(true)
 // TCP Fast 打开 仅 Linux/macOS 支持,窗口 上无效,避免无效配置
                .setTcpFastOpen(!isWindows)
                .setTcpNoDelay(setting.isTcpNoDelay())
 // SO_REUSEPORT 仅 Linux/macOS 支持,窗口 只有 SO_REUSEADDR,平台条件化
                .setReusePort(!isWindows && setting.isSoReuseAddr())
                .setReuseAddress(setting.isSoReuseAddr())
                .setIdleTimeout((int) Math.max(1, setting.getReadTimeout() / 1000))
                .setIdleTimeoutUnit(TimeUnit.SECONDS)
                .setCompressionSupported(setting.isGzipEnabled())
                .setCompressionLevel(Math.max(1, setting.getGzipLevel()))
                .setCompressionContentSizeThreshold(setting.getGzipMinSize())
                .setMaxWebSocketFrameSize(setting.getMaxFrameSize())
                .setMaxWebSocketMessageSize(setting.getMaxFrameSize() * 4)
                .setLogActivity(false);
        // 收发缓冲:默认不显式设置,让内核自调优(autotuning)。
        //
        // 2026-12-06 JFR 实测:显式 setReceiveBufferSize/setSendBufferSize(256KB)
        // 会让 Vert.x 每次建连/扩缩容都通过 JDK Foreign Memory Arena 分配本地内存,
        // 该帧占事件循环 CPU 的 27.2%(482 采样中 131);去掉后降到 0.0%(635 采样中 0),
        // raw-plain QPS 6,407 → 37,568(+486%),p50 4,299 µs → 734 µs。
        //
        // 大报文/长肥管道场景仍可显式开:-Dplugin.vertx.http.socket-buffer=<字节>(>0 生效)。
        int socketBuffer = Integer.getInteger("plugin.vertx.http.socket-buffer", 0);
        if (socketBuffer > 0) {
            httpOpts.setReceiveBufferSize(socketBuffer).setSendBufferSize(socketBuffer);
        }
        // HTTP/2 (h2c) 流上限放大:Vert.x 5 默认开启 h2c 且 maxConcurrentStreams=100,
 // JDK HTTP客户端 会把高并发虚拟线程请求复用进同一连接的多路流,超过 100 即 RST_流,
        // 实测 256/512 并发下 50%+ 请求失败(IOException: too many concurrent streams)。
        // 放大到与 maxConnections 对齐,使多路复用真正承载高并发(HTTP/1.1 不受影响)。
        httpOpts.setInitialSettings(new io.vertx.core.http.Http2Settings()
                .setMaxConcurrentStreams(Math.max(setting.getMaxConnections(), 1024)));
        // 显式开启 h2c 明文多路复用(HTTP/2 多路流共享单连接,单连接并发吞吐数倍于 HTTP/1.1)
        httpOpts.setHttp2ClearTextEnabled(true);

 // 与 ssl工具.是否ssl已启用 对齐:self标志auto 单独开启也应生效
        if (setting.getSsl() != null && (setting.getSsl().isEnabled() || setting.getSsl().isSelfSignedAuto())) {
            httpOpts.setSsl(true);
            ServerSetting.SslConfig ssl = setting.getSsl();
            if (ssl.getKeyStorePath() != null) {
                httpOpts.setKeyCertOptions(new io.vertx.core.net.JksOptions()
                        .setPath(ssl.getKeyStorePath())
                        .setPassword(ssl.getKeyStorePassword() != null ? ssl.getKeyStorePassword() : ""));
            } else if (ssl.getCertPath() != null && ssl.getKeyPath() != null) {
                httpOpts.setKeyCertOptions(new PemKeyCertOptions()
                        .setKeyPath(ssl.getKeyPath())
                        .setCertPath(ssl.getCertPath()));
            } else if (ssl.isSelfSigned() || ssl.isSelfSignedAuto()) {
 // 自签名证书：通过 ssl工具 自动生成
                try {
                    SslUtils.prepareSslConfig(ssl);
                    java.security.KeyStore ks = SslUtils.loadKeyStore(ssl);
                    java.io.ByteArrayOutputStream bout = new java.io.ByteArrayOutputStream();
                    char[] password = SslUtils.getKeyStorePassword(ssl);
                    ks.store(bout, password);
                    httpOpts.setKeyCertOptions(new io.vertx.core.net.JksOptions()
                            .setValue(Buffer.buffer(bout.toByteArray()))
                            .setPassword(new String(password)));
                } catch (Exception e) {
                    throw new IllegalStateException("自签名证书生成失败", e);
                }
            }
        }

        // Vert.x 的 TCP/HTTP server 是单线程的：单个实例的所有连接都在同一个 event loop 上。
        // 要利用多核，必须在同一端口上创建多个共享监听的实例，由 Vert.x 轮询分发连接；
        // 每个实例在独立 Context 中创建，handler 才会绑定到不同的 event loop。
        virtualThreadExecutor = ThreadUtils.newVirtualThreadPerTaskExecutor();
        startSharedServers(httpOpts);
        log.info("Vertx HTTP Server started on {}:{} (instances={}, eventLoopSize={}, workerPoolSize={}, reactive={})",
                setting.getHost(), setting.getPort(), servers.size(), eventLoopPoolSize, workerPoolSize, reactive);
        var ioSelection = setting.getEffectiveIoBackend();
        if (ioSelection != null) {
            log.info("[io] framework=vertx nativeEnabled={} selection={}",
                    vertx.isNativeTransportEnabled(), ioSelection.summary());
        }
    }

    /**
     * 在同一端口上启动多个共享监听的 HTTP server 实例。
     *
     * <p>Vert.x 只对每个实例使用一个 event loop；多实例时由 Vert.x 在连接层做轮询分发，
     * 这才是 Vert.x 官方的多核用法。实例必须在各自的事件循环 Context 中创建，
     * 否则所有 handler 都会粘在调用线程的 sticky event loop 上（实测 64 连接全落在
     * thread-0，吞吐停在 4~5K）。</p>
     *
     * @param httpOpts 监听参数
     */
    private void startSharedServers(io.vertx.core.http.HttpServerOptions httpOpts) {
        int defaultInstances = Math.max(1, Math.min(Runtime.getRuntime().availableProcessors(), MAX_SERVER_INSTANCES));
        int configuredInstances = Integer.getInteger("plugin.vertx.http.instances", 0);
        int instances = configuredInstances > 0 ? configuredInstances : defaultInstances;
        if (setting.getPort() == 0) {
            // 共享随机端口需要先确定端口再启动其余实例；0 端口场景保持单实例
            instances = 1;
        }
        final int listenPort = setting.getPort();
        final int serverInstances = instances;
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(serverInstances);
        java.util.concurrent.atomic.AtomicReference<Throwable> startFailure =
                new java.util.concurrent.atomic.AtomicReference<>();
        for (int i = 0; i < serverInstances; i++) {
            // 每个实例用一个独立线程进入 runOnContext：Vert.x 对非 Vert.x 线程按 threadId
            // 做 sticky event-loop 绑定，同一线程多次调用会全部落到同一个 loop。
            Thread starter = new Thread(() -> vertx.runOnContext(ignored -> {
                try {
                    Router router = createRouter();
                    io.vertx.core.http.HttpServer httpServer = vertx.createHttpServer(httpOpts);
                    if (setting.getMaxConnections() > 0) {
                        httpServer.connectionHandler(conn -> {
                            int current = activeConnections.incrementAndGet();
                            if (current > setting.getMaxConnections()) {
                                conn.close();
                                activeConnections.decrementAndGet();
                                log.warn("[vertx-http] 超过最大连接数限制, 拒绝新连接: maxConnections={}",
                                        setting.getMaxConnections());
                            } else {
                                conn.closeHandler(v -> activeConnections.decrementAndGet());
                            }
                        });
                    }
                    io.vertx.core.Handler<io.vertx.core.http.HttpServerRequest> requestHandler = fastPath
                            ? req -> handleFastRequest(req, router)
                            : router;
                    httpServer.requestHandler(requestHandler).listen(listenPort, setting.getHost()).onComplete(ar -> {
                        if (ar.succeeded()) {
                            servers.add(httpServer);
                        } else {
                            startFailure.compareAndSet(null, ar.cause());
                        }
                        latch.countDown();
                    });
                } catch (Throwable t) {
                    startFailure.compareAndSet(null, t);
                    latch.countDown();
                }
            }), "vertx-http-starter-" + i);
            starter.setDaemon(true);
            starter.start();
        }
        try {
            if (!latch.await(30, java.util.concurrent.TimeUnit.SECONDS)) {
                startFailure.compareAndSet(null, new IllegalStateException("Vert.x 共享 server 启动超时"));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            startFailure.compareAndSet(null, e);
        }
        if (startFailure.get() != null) {
            closeServers();
            throw new IllegalStateException("Vertx HTTP Server 启动失败", startFailure.get());
        }
        if (servers.isEmpty()) {
            throw new IllegalStateException("Vertx HTTP Server 没有成功监听");
        }
        if (setting.getPort() == 0) {
            setting.setPort(servers.get(0).actualPort());
        }
    }

    /**
     * 创建一份路由表。
     *
     * <p>每个 server 实例调用一次，注册动作发生在该实例自己的 event loop 上，
     * 这样 handler 才会与该实例的 Context 绑定，连接才能分散到多个 event loop。</p>
     *
     * @return 路由表
     */
    /**
     * 是否需要把 RoutingContext 挂到请求属性上（只有 WebSocket 反向代理过滤器需要）。
     *
     * <p>结果按过滤器集合缓存一次；过滤器在 {@code start()} 时确定，所以 {@link #doStart()}
     * 会清空缓存重算。</p>
     *
     * @return true 表示需要暴露
     */
    private boolean needRoutingContext() {
        Boolean cached = exposeRoutingContext;
        if (cached != null) {
            return cached;
        }
        boolean needed = false;
        for (ServerFilter filter : getFilters()) {
            if (filter instanceof VertxWebSocketProxyServerFilter) {
                needed = true;
                break;
            }
        }
        exposeRoutingContext = needed;
        return needed;
    }

    private Router createRouter() {
        Router router = Router.router(vertx);

 // 跨域资源共享 配置
        ServerSetting.CorsConfig cors = setting.getCors();
        if (cors != null && cors.isAllowOrigin()) {
            CorsHandler corsHandler = CorsHandler.create();
            String origins = cors.getAllowedOrigins();
            if (StringUtils.isNotBlank(origins)) {
                for (String origin : origins.split(",")) {
                    corsHandler.addOrigin(origin.trim());
                }
            } else {
                corsHandler.addOrigin("*");
            }
            String methods = cors.getAllowedMethods();
            if (StringUtils.isNotBlank(methods)) {
                for (String m : methods.split(",")) {
                    try {
                        corsHandler.allowedMethod(io.vertx.core.http.HttpMethod.valueOf(m.trim()));
                    } catch (Exception e) {
                        log.debug("[vertx] 设置 CORS 方法失败，已忽略: {}", e.getMessage());
                    }
                }
            }
            String headers = cors.getAllowedHeaders();
            if (StringUtils.isNotBlank(headers)) {
                for (String h : headers.split(",")) {
                    corsHandler.allowedHeader(h.trim());
                }
            }
            router.route().handler(corsHandler);
        }

        // contextPath：非 "/" 时限制路由前缀
        String contextPath = setting.getContextPath();
        boolean hasContextPath = StringUtils.isNotEmpty(contextPath) && !"/".equals(contextPath);

        // 真流式请求体：必须排在 BodyHandler **之前**判定。命中即接管 request 的 Buffer 流，
        // BodyHandler（整块聚合）完全不参与——这是「按 Buffer 增量喂」的落点。
        //
        // 注意：Vert.x 不允许在同一条 Route 上把 USER handler 放到 BODY handler 之前
        // （报 `Cannot add [BODY] handler to route with [USER] handler`），所以流式判定
        // 必须是**独立的一条前置 Route**；未命中时 ctx.next() 交给后面的 BodyHandler 路由。
        // 仅在 streamBody 开启时注册：默认关闭时连这条路由匹配都不发生（默认行为/开销都不变）。
        if (setting.isStreamBody()) {
            io.vertx.ext.web.Route streamRoute = hasContextPath
                    ? router.route(contextPath + "/*")
                    : router.route();
            streamRoute.handler(ctx -> {
                if (!startStreamRequest(ctx.request())) {
                    ctx.next();
                }
            });
        }

        io.vertx.ext.web.Route rootRoute = hasContextPath
                ? router.route(contextPath + "/*")
                : router.route();

        rootRoute.handler(BodyHandler.create()
                .setBodyLimit((int) setting.getMaxRequestSize())
                // 启用文件上传处理:仅当出现 multipart 分件时才落盘,
                // 普通请求(GET/JSON 等)零额外开销;禁用将导致 getFiles() 恒为空
                .setHandleFileUploads(true));

        rootRoute.handler(ctx -> {
            // 捕获当前连接的 event-loop Context：响应写回必须回到同一条 event loop，
            // 用 vertx.runOnContext 会挑任意 loop，跨 loop 桥接在高并发下排队。
            io.vertx.core.Context loopContext = io.vertx.core.Vertx.currentContext();
            // WebSocket 升级检测：切到 Vert.x 原生 WebSocket，按 topic\nbody 路由
            String upg = ctx.request().getHeader("Upgrade");
            if (upg != null && "websocket".equalsIgnoreCase(upg)) {
                ctx.request().toWebSocket().onSuccess(ws -> {
                    ws.textMessageHandler(msg -> dispatchWsMessage(ws, msg.toString()));
                }).onFailure(err -> {
                    log.warn("WebSocket 升级失败: {}", err.getMessage(), err);
                    runOnLoop(loopContext, ctx.vertx(), () -> ctx.response().setStatusCode(500).end());
                });
                return;
            }
            var request = new VertxServerRequest(ctx);
            // 暴露底层 routing 上下文，供 WebSocket 反向代理过滤器完成升级。
            // 只有 VertxWebSocketProxyServerFilter 会读这个属性；没有该过滤器时设置它
            // 会强制把「惰性属性表」变成每请求一个 ConcurrentHashMap，属纯浪费。
            if (needRoutingContext()) {
                request.setAttribute(ServerAttribute.VERTX_ROUTING_CONTEXT, ctx);
            }
            dispatch(request, new VertxServerResponse(ctx), loopContext);
        });
        return router;
    }

    /**
     * 统一派发：映射 + 过滤器链，按 {@code inlineDispatch} / {@code benchmarkMode} 选择执行线程。
     *
     * <p>Router 路径与 fast-path 共用这一段，避免两套执行逻辑分叉。</p>
     *
     * @param request     请求适配，不允许为 null
     * @param response    响应适配，不允许为 null
     * @param loopContext 当前连接的 event-loop，用于把响应写回同一 loop
     */
    private void dispatch(VertxServerRequest request, VertxServerResponse response,
                          io.vertx.core.Context loopContext) {
        if (inlineDispatch) {
            // 内联：映射与过滤器链直接在事件循环线程内完成（与 raw Vert.x 的 requestHandler 同模型）。
            // 实测 raw 直连可达 294K，而跳线程版本只有 ~85K（见能力矩阵 §4），代价主要在
            // 「跳出 event loop + 回到 event loop」两次调度。这里只适用于**非阻塞** handler；
            // 阻塞 handler 会占住 event loop，故 `-Dplugin.vertx.http.inline=true` 默认不开启。
            try {
                handleReactive(request, response).toCompletableFuture().join();
                if (!response.isCommitted()) {
                    response.endVertx();
                }
            } catch (Throwable failure) {
                log.warn("[vertx-http] inline handler execution failed: {}", failure.getMessage(), failure);
                if (!response.isCommitted()) {
                    response.setStatus(500);
                    response.endVertx();
                }
            }
        } else if (benchmarkMode) {
            // 极速路径:工人线程池执行过滤器链,on完成回调在事件循环线程写响应
            vertx.<Void>executeBlocking(() -> {
                handleReactive(request, response).toCompletableFuture().join();
                return null;
            }, false).onComplete(v -> {
                if (!response.isCommitted()) {
                    response.endVertx();
                }
            });
        } else {
            // 正常路径:完整过滤器链在虚拟线程执行,响应写回必须回到事件循环线程
            // (Vert.x HttpServerResponse 只允许 Event Loop 线程操作,虚拟线程跨线程调用会
            //  触发 Vert.x 桥接排队,高并发下桥接队列积压 → 延迟吸附)
            virtualThreadExecutor.execute(() -> {
                try {
                    handleRequestAsync(request, response).whenComplete((v, ex) -> {
                        runOnLoop(loopContext, vertx, () -> {
                            if (!response.isCommitted()) {
                                response.endVertx();
                            }
                        });
                    });
                } catch (Exception e) {
                    log.warn("[vertx-http] handler execution failed: {}", e.getMessage(), e);
                    runOnLoop(loopContext, vertx, () -> {
                        if (!response.isCommitted()) {
                            response.setStatus(500);
                            response.endVertx();
                        }
                    });
                }
            });
        }
    }

    /**
     * fast-path 入口：不为「需要 Router 能力」的请求服务，直接聚合请求体后派发。
     *
     * <p>以下情况回退 {@code router.handle(req)}，语义与未开启时一致：</p>
     * <ul>
     *   <li>WebSocket 升级（需要 Router 的 {@code toWebSocket} 与主题分发）；</li>
     *   <li>{@code multipart/*}（文件上传依赖 {@code BodyHandler} 落盘）；</li>
     *   <li>带 {@code Origin}（跨域预检与响应头由 {@code CorsHandler} 负责）；</li>
     *   <li>contextPath 不匹配（404 交给 Router 统一处理）。</li>
     * </ul>
     *
     * @param req    底层请求，不允许为 null
     * @param router Router 实例（回退用），不允许为 null
     */
    private void handleFastRequest(io.vertx.core.http.HttpServerRequest req, Router router) {
        String upg = req.getHeader("Upgrade");
        String ct = req.getHeader("Content-Type");
        boolean multipart = ct != null && ct.regionMatches(true, 0, "multipart/", 0, 10);
        boolean crossOrigin = req.getHeader("Origin") != null;
        String contextPath = setting.getContextPath();
        boolean pathOk = contextPath == null || contextPath.isEmpty() || "/".equals(contextPath)
                || req.path().startsWith(contextPath);
        if ((upg != null && "websocket".equalsIgnoreCase(upg)) || multipart || crossOrigin || !pathOk) {
            router.handle(req);
            return;
        }
        // 大体积已知长度请求：fast-path 的 req.body() 也是整块聚合，必须先走流式接管
        if (startStreamRequest(req)) {
            return;
        }
        io.vertx.core.Context loopContext = io.vertx.core.Vertx.currentContext();
        req.body().onComplete(ar -> {
            if (ar.failed()) {
                log.warn("[vertx-http] fast-path 读取请求体失败: {}", ar.cause().getMessage());
                req.response().setStatusCode(500).end();
                return;
            }
            var request = new VertxServerRequest(req, ar.result());
            var response = new VertxServerResponse(req.response());
            dispatch(request, response, loopContext);
        });
    }

    /**
     * 关闭全部共享 server 实例。
     */
    private void closeServers() {
        for (io.vertx.core.http.HttpServer httpServer : servers) {
            try {
                httpServer.close().toCompletionStage().toCompletableFuture().join();
            } catch (Exception e) {
                log.debug("[vertx] 关闭 server 失败，已忽略: {}", e.getMessage());
            }
        }
        servers.clear();
    }

    /**
     * 按 topic\nbody 分发 WS 消息。
     *
     * @param ws ws
     * @param text 文本
     */
    /**
     * 在请求所属的 event-loop Context 上执行写回任务。
     *
     * <p>Vert.x 的 HttpServerResponse 只能在 event-loop 线程操作；从虚拟线程写回时，
     * 必须回到<b>该连接所在</b>的 loop。{@code vertx.runOnContext} 会任选一个 loop，
     * 跨 loop 写回要经过 Vert.x 的内部桥接，高并发下形成排队（实测 p50 可达 12 ms）。
     * 优先使用请求进入时捕获的 Context；捕获不到时退回全局调度，语义不变。</p>
     *
     * @param loopContext 请求进入时的 event-loop Context，可为 null
     * @param vertx       Vert.x 实例，兜底调度用
     * @param task        写回任务
     */
    private static void runOnLoop(io.vertx.core.Context loopContext, io.vertx.core.Vertx vertx, Runnable task) {
        if (loopContext != null) {
            loopContext.runOnContext(ignored -> task.run());
        } else {
            vertx.runOnContext(ignored -> task.run());
        }
    }

    private void dispatchWsMessage(io.vertx.core.http.ServerWebSocket ws, String text) {
        String topic = "default";
        String body = text;
        int idx = text.indexOf('\n');
        if (idx > 0) {
            topic = text.substring(0, idx).trim();
            body = text.substring(idx + 1);
        }
        List<com.chua.common.support.network.server.handler.ServerHandler> handlers = wsTopicHandlers.get(topic);
        if (handlers == null) {
            handlers = wsTopicHandlers.get("default");
        }
        if (handlers == null) {
            return;
        }
        for (var handler : handlers) {
            try {
                var wsReq = new VertxWsRequest(topic, body);
                var wsResp = new VertxWsResponse(ws);
                handler.handle(wsReq, wsResp);
                if (wsResp.getResult() != null) {
                    ws.writeTextMessage(wsResp.getResult().toString());
                }
            } catch (Exception e) {
                log.warn("WS handler 异常: {}", e.getMessage(), e);
            }
        }
    }

    /**
     * 订阅 WebSocket 主题。
     *
     * @param topic topic
     * @param handler 处理器
     * @return on订阅的结果
     */
    public VertxHttpServer onSubscribe(String topic,
                                       com.chua.common.support.network.server.handler.ServerHandler handler) {
        wsTopicHandlers.computeIfAbsent(topic, k -> new java.util.concurrent.CopyOnWriteArrayList<>()).add(handler);
        return this;
    }

    /**
     * WebSocket 消息请求（与 niohttp服务端.ws服务端请求 行为一致）。
     */
    private static final class VertxWsRequest implements com.chua.common.support.network.server.request.ServerRequest {
        /**
         * Topic
        */
        private final String topic;
        /**
         * 请求体
        */
        private final String body;
        /**
         * attributes
        */
        private byte[] bodyBytes;
        private Map<String, Object> attributes;

        /**
         * Vertx Ws Request
         * @param body 字符串
         * @param topic 字符串
         * @return 返回值
        */
        VertxWsRequest(String topic, String body) {
            this.topic = topic;
            this.body = body;
        }

        private byte[] bodyBytes() {
            byte[] cached = bodyBytes;
            if (cached == null) {
                cached = body != null ? body.getBytes(StandardCharsets.UTF_8) : new byte[0];
                bodyBytes = cached;
            }
            return cached;
        }

        @Override public String getUri() { return "/ws/" + topic; }
        @Override public String getPath() { return "/ws/" + topic; }
        @Override public HttpMethod getMethod() { return HttpMethod.POST; }
        @Override public String getHeader(String name) { return null; }
        @Override public HttpHeader getHeaders() { return HttpHeader.create(); }
        @Override public Map<String, String> getParams() { return java.util.Collections.emptyMap(); }
        @Override public String getParam(String name) { return null; }
        @Override public String getContentType() { return "text/plain"; }
        @Override public long getContentLength() { return body != null ? bodyBytes().length : -1; }
        @Override public byte[] getBody() { return body != null ? bodyBytes() : new byte[0]; }
        @Override public String getBodyString() { return body; }
        @Override public InputStream getInputStream() { return new java.io.ByteArrayInputStream(getBody()); }
        @Override public String getRemoteAddress() { return "127.0.0.1"; }
        @Override public int getRemotePort() { return 0; }
        @Override public Map<String, Object> getAttributes() {
            Map<String, Object> map = attributes;
            if (map == null) {
                map = new java.util.concurrent.ConcurrentHashMap<>();
                attributes = map;
            }
            return map;
        }
        @Override public Object getAttribute(String name) {
            Map<String, Object> map = attributes;
            return map == null ? null : map.get(name);
        }
        @Override public void setAttribute(String name, Object value) {
            Map<String, Object> map = attributes;
            if (map == null) {
                map = new java.util.concurrent.ConcurrentHashMap<>();
                attributes = map;
            }
            map.put(name, value);
        }
    }

    /**
     * WebSocket 消息响应（持有 Vert.x 服务端webSocket 引用用于回写）。
     */
    private static final class VertxWsResponse implements ServerResponse {
        /**
         * WebSocket 连接
        */
        private final io.vertx.core.http.ServerWebSocket ws;
        /**
         * 状态
        */
        private int status = 200;
        /**
         * 结束
        */
        private boolean ended;
        /**
         * Committed
        */
        private boolean committed;
        /**
         * 结果
        */
        private Object result;

        /**
         * Vertx Ws Response
         * @param ws 参数
         * @return 返回值
        */
        VertxWsResponse(io.vertx.core.http.ServerWebSocket ws) {
            this.ws = ws;
        }

        @Override public int getStatus() { return status; }
        @Override public ServerResponse setStatus(int statusCode) {
            this.status = statusCode;
            return this;
        }
        @Override public ServerResponse setBody(byte[] body) {
            this.result = body;
            return this;
        }
        @Override public ServerResponse setBody(String body) {
            this.result = body;
            return this;
        }
        @Override public ServerResponse setHeader(String name, String value) { return this; }
        @Override public String getHeader(String name) { return null; }
        @Override public HttpHeader getHeaders() { return HttpHeader.create(); }
        @Override public String getContentType() { return null; }
        @Override public ServerResponse setContentType(String contentType) { return this; }
        @Override public byte[] getBody() { return result instanceof byte[] b ? b : null; }
        @Override public OutputStream getOutputStream() { return new java.io.ByteArrayOutputStream(); }
        @Override public ServerResponse sendRedirect(String location) { return this; }
        @Override public ServerResponse sendError(int code, String message) {
            this.status = code;
            this.result = message;
            this.ended = true;
            return this;
        }
        @Override public void flush() { }
        @Override public boolean isCommitted() { return committed; }
        @Override public boolean isEnded() { return ended; }
        @Override public void end() { this.ended = true; }
        @Override public ServerResponse reset() {
            if (!committed) {
                status = 200;
                result = null;
                ended = false;
            }
            return this;
        }
        @Override public void writeRaw(byte[] bytes) {
            ws.writeBinaryMessage(io.vertx.core.buffer.Buffer.buffer(bytes));
        }
        @Override public ServerResponse setResult(Object result) {
            this.result = result;
            return this;
        }
        @Override public Object getResult() { return result; }
        @Override public ServerResponse sse() { return this; }
        @Override public void sseEvent(String event, String data) { }
        @Override public void sseClose() { }
    }

    /**
     * 尝试以「真流式」接管请求体；返回 true 表示已接管，调用方不得再走聚合路径
     * （BodyHandler / {@code req.body()}）。
     *
     * <p>判定条件（全部满足）：{@code setting.isStreamBody()}、{@code Content-Length} 已知且超过
     * {@code streamBodyThreshold}、非 multipart（上传依赖 BodyHandler 落盘）、非 WebSocket 升级。
     * 未命中一律返回 false，行为与未开启时完全一致（默认 {@code streamBody=false}）。</p>
     *
     * @param req 底层请求，不允许为 null
     * @return true 表示已接管流式读取
     */
    private boolean startStreamRequest(io.vertx.core.http.HttpServerRequest req) {
        if (!setting.isStreamBody()) {
            return false;
        }
        String upgrade = req.getHeader("Upgrade");
        if (upgrade != null && "websocket".equalsIgnoreCase(upgrade)) {
            return false;
        }
        String contentType = req.getHeader("Content-Type");
        if (contentType != null && contentType.regionMatches(true, 0, "multipart/", 0, 10)) {
            return false;
        }
        long declared = parseContentLength(req.getHeader("Content-Length"));
        // chunked（无 Content-Length）与小于阈值的一律走原聚合路径：S3 只覆盖已知长度的大体
        if (declared <= setting.getStreamBodyThreshold()) {
            return false;
        }
        io.vertx.core.Context loopContext = io.vertx.core.Vertx.currentContext();
        // 先停流：等 handler 就绪、消费者有空位后再 resume，保证投递前的字节不会漏读
        req.pause();
        var serverRequest = new VertxServerRequest(req, (io.vertx.core.buffer.Buffer) null);
        serverRequest.enableBodyStream(8);
        var serverResponse = new VertxServerResponse(req.response());
        // 响应头写定时按「体是否已消费完」复判 keep-alive（体未读完必须 Connection: close）
        serverResponse.bindBodyOwner(serverRequest);
        StreamState state = new StreamState(req, serverRequest, serverResponse, loopContext);
        serverRequest.bodyChannel().setOnSpaceAvailable(() -> runOnLoop(loopContext, vertx, state::drain));
        req.handler(buffer -> state.enqueue(buffer.getBytes()));
        req.endHandler(ignored -> state.end());
        req.exceptionHandler(state::fail);
        // handler 会阻塞读流，必须离开 event loop（inlineDispatch 对内联只对非阻塞 handler 安全）
        virtualThreadExecutor.execute(state::handle);
        // 启动流：pause() 之后必须有一次 drain() 才会 resume（否则请求体永不投递，
        // 消费者在空通道上等到超时）。当前就在该连接的 event loop 上，可直接调用。
        state.drain();
        return true;
    }

    /**
     * 解析 {@code Content-Length} 头（缺失或非法返回 -1）。
     *
     * @param value 头值
     * @return 字节长度；未知为 -1
     */
    private static long parseContentLength(String value) {
        if (value == null || value.isEmpty()) {
            return -1L;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    /**
     * 单次流式请求的状态机：事件循环线程投递 Buffer、虚拟线程消费 BodyChannel。
     *
     * <p>背压与续读的口径与 Netty 侧同形：通道满即 {@code pause()}，暂存段进 FIFO
     * （不丢字节，乱序投递会破坏体序），消费方腾空后回到 event loop 按序补投并 {@code resume()}。</p>
     */
    private final class StreamState {
        /** 单段切片大小：Vert.x 的分片可能远大于读缓冲，切片后背压才有意义 */
        private static final int SEGMENT_SIZE = 64 * 1024;
        /** 背压期间累计暂存上限（防慢消费者把一条连接堆爆） */
        private static final int MAX_PENDING_BYTES = 64 * 1024 * 1024;

        private final io.vertx.core.http.HttpServerRequest req;
        private final VertxServerRequest serverRequest;
        private final VertxServerResponse serverResponse;
        private final io.vertx.core.Context loopContext;
        /** 已 retain 的待投递段（事件循环内访问；FIFO 保序） */
        private final java.util.ArrayDeque<byte[]> pending = new java.util.ArrayDeque<>(8);
        private int pendingBytes;
        /** 体已收完但还有 pending 未投递 */
        private boolean finishDeferred;
        /** 当前是否处于 pause（避免无谓 resume） */
        private boolean paused;
        /** handler 已收尾或流已失败：不再投递 */
        private volatile boolean finished;

        StreamState(io.vertx.core.http.HttpServerRequest req, VertxServerRequest serverRequest,
                    VertxServerResponse serverResponse, io.vertx.core.Context loopContext) {
            this.req = req;
            this.serverRequest = serverRequest;
            this.serverResponse = serverResponse;
            this.loopContext = loopContext;
            this.paused = true;
        }

        /** 收到一段请求体（事件循环线程）：切片入队后立即尝试投递。 */
        void enqueue(byte[] bytes) {
            if (finished || bytes == null || bytes.length == 0) {
                return;
            }
            int offset = 0;
            while (offset < bytes.length) {
                int n = Math.min(SEGMENT_SIZE, bytes.length - offset);
                byte[] segment = (offset == 0 && n == bytes.length)
                        ? bytes
                        : java.util.Arrays.copyOfRange(bytes, offset, offset + n);
                pending.addLast(segment);
                pendingBytes += n;
                offset += n;
            }
            if (pendingBytes > MAX_PENDING_BYTES) {
                fail(new java.io.IOException("流式请求体积压超限"));
                return;
            }
            drain();
        }

        /** 按序投递暂存段；通道满即暂停读，投空后续读。 */
        void drain() {
            if (finished) {
                return;
            }
            while (!pending.isEmpty()) {
                byte[] segment = pending.peekFirst();
                if (!serverRequest.offerBytes(segment)) {
                    if (!paused) {
                        paused = true;
                        req.pause();
                    }
                    return;
                }
                pending.pollFirst();
                pendingBytes -= segment.length;
            }
            if (finishDeferred) {
                finishDeferred = false;
                serverRequest.finishBodyStream();
            }
            if (paused) {
                paused = false;
                req.resume();
            }
        }

        /** 体收完（事件循环线程）：投完暂存后再 finish。 */
        void end() {
            if (finished) {
                return;
            }
            finishDeferred = true;
            drain();
        }

        /** 读失败/断链/超限：唤醒消费者并关连接（残体不能再被当成下一条请求）。 */
        void fail(Throwable cause) {
            if (finished) {
                return;
            }
            finished = true;
            serverRequest.failBodyStream(cause instanceof java.io.IOException io
                    ? io
                    : new java.io.IOException("请求体读取失败: " + cause.getMessage()));
            pending.clear();
            pendingBytes = 0;
            closeConnection();
        }

        /** 虚拟线程侧：跑完整处理器链并收尾。 */
        void handle() {
            try {
                handleRequest(serverRequest, serverResponse);
            } catch (Throwable failure) {
                log.warn("[vertx-http] 流式请求处理异常: {}", failure.getMessage(), failure);
                if (!serverResponse.isCommitted()) {
                    serverResponse.setStatus(500);
                }
            } finally {
                finished = true;
                boolean consumed = serverRequest.isBodyConsumed();
                // 响应写回必须回到该连接所在的 event loop
                runOnLoop(loopContext, vertx, () -> {
                    if (!serverResponse.isCommitted()) {
                        serverResponse.endVertx();
                    }
                    if (consumed) {
                        return;
                    }
                    // 体没读完就不能复用连接：残体还在路上。必须在响应**真正写完**之后再关，
                    // 否则 `out.end()` 的异步写会被 close 冲掉（客户端只看到 EOF）。
                    io.vertx.core.Future<Void> write = serverResponse.lastWrite();
                    if (write == null) {
                        closeConnection();
                    } else {
                        write.onComplete(ignored -> closeConnection());
                    }
                });
            }
        }

        private void closeConnection() {
            try {
                req.connection().close();
            } catch (RuntimeException e) {
                log.debug("[vertx-http] 关闭流式连接失败，已忽略: {}", e.getMessage());
            }
        }
    }

    /**
     * 执行停止
     */
    @Override
    protected void doStop() {
        closeServers();
        if (virtualThreadExecutor != null) {
            virtualThreadExecutor.shutdownNow();
        }
        if (vertx != null) {
            try {
                vertx.close().toCompletionStage().toCompletableFuture().join();
            } catch (Exception e) {
                log.debug("[vertx] 操作失败，已忽略: {}", e.getMessage());
            }
        }
    }

    static class VertxServerResponse implements ServerResponse {

        /**
         * CTX
        */
        private final RoutingContext ctx;
        /**
         * 末次写出的 Future（`endVertx()` 里 `out.end(...)` 的返回值）。
         *
         * <p>流式路径要在响应**真正写完**之后再关连接：`out.end()` 是异步的，
         * 写完之前 `connection().close()` 会把刚写的响应冲掉（客户端只看到 EOF）。</p>
         */
        private volatile io.vertx.core.Future<Void> lastWrite;
        /**
         * 底层响应（fast-path 无 RoutingContext 时用它；与 resp 同一对象）
         */
        private final io.vertx.core.http.HttpServerResponse resp;
        /**
         * 状态
        */
        private int status = 200;
        /**
         * 请求体
        */
        private byte[] body;
        /**
         * 零拷贝响应体视图（{@link #end(java.nio.ByteBuffer)} 设置；写出时直接包装成
         * Netty ByteBuf，不再物化 byte[]）
         */
        private java.nio.ByteBuffer bodyView;
        // getOutputStream() 写入内容保留在此,响应完成(endVertx)时写回,避免临时流丢字节
        /**
         * 出流
        */
        private java.io.ByteArrayOutputStream outStream;
        /**
         * 头部 - 可能被工人线程池访问,保留并发哈希映射
        */
        private java.util.concurrent.ConcurrentHashMap<String, String> headers;
        private HttpHeader headersSnapshot;
        /**
         * 内容类型
        */
        private String contentType;
        /**
         * Committed
        */
        private boolean committed;
        /**
         * 结束
        */
        private boolean ended;
        /**
         * 结果
        */
        private Object result;
        /**
         * SSE模式
        */
        private boolean sseMode;

        /**
         * 当前请求的适配对象（流式路径绑定）。
         *
         * <p>用于响应头写定时复判「流式体未消费完 → Connection: close」，与 NIO 的
         * {@code NioServerResponse#setBodyOwner} 同口径：头在 handler 内就序列化，
         * 任何「handler 之后才知道」的关闭原因都必须在写头时重新判定。</p>
         */
        private VertxServerRequest bodyOwner;

        /**
         * Vertx Server Response
         * @param ctx 参数
         * @return 返回值
        */
        VertxServerResponse(RoutingContext ctx) {
            this.ctx = ctx;
            this.resp = ctx.response();
        }

        /**
         * fast-path 构造：没有 RoutingContext，直接用底层响应。
         *
         * @param resp Vert.x 响应，不允许为 null
         */
        VertxServerResponse(io.vertx.core.http.HttpServerResponse resp) {
            this.ctx = null;
            this.resp = resp;
        }

        /**
         * 绑定当前请求适配，使响应写定时能按「体是否已消费完」复判 keep-alive。
         *
         * @param owner 请求适配；null 表示不参与复判（非流式路径）
         */
        void bindBodyOwner(VertxServerRequest owner) {
            this.bodyOwner = owner;
        }

        /**
         * 设置状态
        */
        @Override
        public ServerResponse setStatus(int code) {
            if (!committed) {
                this.status = code;
            }
            return this;
        }

        /**
         * 获取状态
        */
        @Override
        public int getStatus() {
            return status;
        }

        /**
         * 设置头部
        */
        @Override
        public ServerResponse setHeader(String name, String value) {
            if (!committed) {
                java.util.concurrent.ConcurrentHashMap<String, String> h = headers;
                if (h == null) {
                    h = new java.util.concurrent.ConcurrentHashMap<>(4);
                    headers = h;
                }
                h.put(name, value);
                headersSnapshot = null;
            }
            return this;
        }

        /**
         * 获取头部
        */
        @Override
        public String getHeader(String name) {
            java.util.concurrent.ConcurrentHashMap<String, String> h = headers;
            return h == null ? null : h.get(name);
        }

        /**
         * 获取头部
        */
        @Override
        public HttpHeader getHeaders() {
            HttpHeader snapshot = headersSnapshot;
            if (snapshot != null) {
                return snapshot.copy();
            }
            HttpHeader h = HttpHeader.create();
            java.util.concurrent.ConcurrentHashMap<String, String> current = headers;
            if (current != null) {
                current.forEach(h::add);
            }
            headersSnapshot = h;
            return h.copy();
        }

        /**
         * 设置内容类型
        */
        @Override
        public ServerResponse setContentType(String ct) {
            this.contentType = ct;
            return this;
        }

        /**
         * 获取内容类型
        */
        @Override
        public String getContentType() {
            return contentType;
        }

        /**
         * 设置主体
        */
        @Override
        public ServerResponse setBody(byte[] b) {
            if (!committed) {
                this.body = b;
                this.bodyView = null;
            }
            return this;
        }

        /**
         * 设置主体
        */
        @Override
        public ServerResponse setBody(String b) {
            if (!committed) {
                this.body = b != null ? b.getBytes(StandardCharsets.UTF_8) : null;
                this.bodyView = null;
            }
            return this;
        }

        /**
         * 零拷贝结束：响应体直接持有只读视图，写出时包装成 Netty ByteBuf，不物化 byte[]。
         *
         * <p>与 {@code end(byte[])} 的差别：不经过 {@link #getBody()}，依赖响应体字节的
         * 过滤器（如 gzip）不会生效。视图需在响应写出前保持有效。</p>
         *
         * @param body 响应体视图
         * @return 当前响应实例
         */
        @Override
        public ServerResponse end(java.nio.ByteBuffer body) {
            if (body == null) {
                return end((byte[]) null);
            }
            if (!committed) {
                this.bodyView = body.duplicate();
                this.body = null;
                this.ended = true;
            }
            return this;
        }

        /**
         * 获取主体
        */
        @Override
        public byte[] getBody() {
            return body;
        }

        /**
         * 获取输出流
        */
        @Override
        public OutputStream getOutputStream() {
            if (outStream == null) {
                outStream = new java.io.ByteArrayOutputStream();
            }
            return outStream;
        }

        /**
         * 设置结果
        */
        @Override
        public ServerResponse setResult(Object result) {
            this.result = result;
            return this;
        }

        /**
         * 获取结果
        */
        @Override
        public Object getResult() {
            return result;
        }

        /**
         * 发送Redirect
        */
        @Override
        public ServerResponse sendRedirect(String location) {
            setStatus(302);
            setHeader("Location", location);
            ended = true;
            endVertx();
            return this;
        }

        /**
         * 发送记录错误
        */
        @Override
        public ServerResponse sendError(int code, String msg) {
            if (ended) {
                return this;
            }
            setStatus(code);
            setBody(msg);
            ended = true;
            endVertx();
            return this;
        }

        /**
         * 刷新
        */
        @Override
        public void flush() {
        }

        /**
         * 是否Committed
        */
        @Override
        public boolean isCommitted() {
            return committed;
        }

        /**
         * 是否结束
        */
        @Override
        public boolean isEnded() {
            return ended;
        }

        /**
         * 结束
        */
        @Override
        public void end() {
            if (ended) {
                return;
            }
            ended = true;
        }

        /**
         * 重置
        */
        @Override
        public ServerResponse reset() {
            if (!committed) {
                status = 200;
                body = null;
                bodyView = null;
                headers = null;
                result = null;
                ended = false;
            }
            return this;
        }

        /**
         * 写入Raw
        */
        @Override
        public void writeRaw(byte[] bytes) {
            if (committed) {
                return;
            }
            resp.write(Buffer.buffer(bytes));
        }

        /**
         * Sse
        */
        @Override
        public ServerResponse sse() {
            this.sseMode = true;
            setContentType("text/event-stream; charset=utf-8");
            setHeader("Cache-Control", "no-cache");
            setHeader("Connection", "keep-alive");
            if (!committed) {
                committed = true;
                ended = false;
                io.vertx.core.http.HttpServerResponse out = resp
                        .setStatusCode(200)
                        .putHeader("Content-Type", "text/event-stream; charset=utf-8")
                        .putHeader("Cache-Control", "no-cache")
                        .putHeader("Connection", "keep-alive")
                        .setChunked(true);
                java.util.concurrent.ConcurrentHashMap<String, String> h = headers;
                if (h != null) {
                    for (Map.Entry<String, String> e : h.entrySet()) {
                        out.putHeader(e.getKey(), e.getValue());
                    }
                }
            }
            return this;
        }

        /**
         * sse事件
        */
        @Override
        public void sseEvent(String event, String data) {
            if (!sseMode) {
                return;
            }
            var sb = new StringBuilder();
            if (StringUtils.isNotEmpty(event)) {
                sb.append("event: ").append(event).append("\n");
            }
            if (data != null) {
                for (String line : data.split("\n")) {
                    sb.append("data: ").append(line).append("\n");
                }
            }
            sb.append("\n");
            resp.write(Buffer.buffer(sb.toString(), StandardCharsets.UTF_8.name()));
        }

        /**
         * Sse关闭
        */
        @Override
        public void sseClose() {
            sseEvent(null, "[DONE]");
            this.ended = true;
            this.committed = true;
            resp.end();
        }

        /**
         * end Vertx
         * @return 返回值
        */
        public void endVertx() {
            if (committed) {
                return;
            }
            committed = true;
            ended = true;
            io.vertx.core.http.HttpServerResponse out = resp.setStatusCode(status);
            java.util.concurrent.ConcurrentHashMap<String, String> h = headers;
            if (h != null && !h.isEmpty()) {
                for (Map.Entry<String, String> e : h.entrySet()) {
                    out.putHeader(e.getKey(), e.getValue());
                }
            }
            if (contentType != null) {
                out.putHeader("Content-Type", contentType);
            }
            // 头与连接生命周期同源：流式体未消费完时残体还在路上，复用会被当成下一条请求
            VertxServerRequest owner = bodyOwner;
            if (owner != null && owner.isBodyStreamed() && !owner.isBodyConsumed()) {
                out.putHeader("Connection", "close");
            }
            byte[] payload = body;
            if (payload == null && outStream != null && outStream.size() > 0) {
                payload = outStream.toByteArray();
            }
            if (payload != null) {
                lastWrite = out.end(Buffer.buffer(payload));
            } else if (bodyView != null) {
                // 零拷贝：视图包装成 Netty ByteBuf 直接写出，不物化 byte[]
                lastWrite = out.end(io.vertx.core.internal.buffer.BufferInternal.buffer(
                        io.netty.buffer.Unpooled.wrappedBuffer(bodyView)));
            } else {
                lastWrite = out.end();
            }
        }

        /**
         * 末次写出的 Future（`endVertx()` 设置；未写过返回 null）。
         *
         * <p>流式路径据此把「关闭连接」挂到写完成之后，避免响应被 close 冲掉。</p>
         *
         * @return 写出 Future；未写出为 null
         */
        io.vertx.core.Future<Void> lastWrite() {
            return lastWrite;
        }
    }

    static class VertxServerRequest implements ServerRequest {

        /**
         * 空字节数组常量
        */
        private static final byte[] EMPTY_BYTES = new byte[0];
        /**
         * CTX
        */
        private final RoutingContext ctx;
        /**
         * 底层 HTTP 请求（fast-path 没有 RoutingContext 时用它；与 req 同一对象）
        */
        private final io.vertx.core.http.HttpServerRequest req;
        /**
         * 请求体bytes（惰性物化：只有调用 getBody()/getInputStream() 才拷贝）
        */
        private byte[] bodyBytes;
        /**
         * Vert.x 内部缓冲（惰性物化的来源；GET/HEAD 为 null）
        */
        private io.vertx.core.buffer.Buffer bodyBuffer;
        /**
         * attributes - 可能被工人线程池访问,保留并发哈希映射;仅首次写入才分配
        */
        private volatile java.util.concurrent.ConcurrentHashMap<String, Object> attributes;
        /**
         * 请求方法缓存。
         *
         * <p>{@code req.method()} 返回的已是 Vert.x 枚举，原实现却用
         * {@code .name()} 转成字符串后再 {@code HttpMethod.valueOf(...)} 解析回本栈枚举，
         * 每请求一次字符串生成 + 枚举查找；而 {@code getMethod()} 每请求会被过滤器链、
         * 路由与访问日志多次调用。此处只解析一次并缓存。</p>
         */
        private HttpMethod methodCache;
        /**
         * 查询参数缓存（null 表示未解析）。
         *
         * <p>{@code getParams()} 原实现每次调用都新建 Map 并全量拷贝
         * {@code req.params()}；同一请求内参数不变，与 NIO 侧
         * {@code paramsCache} 同口径缓存。</p>
         */
        private Map<String, String> paramsCache;
        /**
         * 表单字段缓存（null 表示未解析，与 {@link #paramsCache} 同口径：不可变副本）。
         */
        private Map<String, String> formDataCache;
        /**
         * 上传文件缓存（null 表示未读取；首次读取后不再重复读盘）。
         */
        private List<FormFile> filesCache;
        /**
         * 流式请求体通道（非流式时为 null）。
         *
         * <p>非 null 表示本请求的体已由 {@code startStreamRequest} 接管：不再经 BodyHandler
         * 聚合，{@link #getBody()} 必须拒绝物化，调用方改用 {@link #getBodyStream()}。</p>
         */
        private com.chua.common.support.network.server.nio.BodyChannel bodyChannel;
        /**
         * 流式时从 {@code Content-Length} 头解析的声明长度（{@link Long#MIN_VALUE} 表示未解析）。
         */
        private long streamContentLength = Long.MIN_VALUE;

        /**
         * Vertx Server Request
         * @param ctx 参数
         * @return 返回值
        */
        VertxServerRequest(RoutingContext ctx) {
            this(ctx, ctx.request(), ctx.body() == null ? null : ctx.body().buffer());
        }

        /**
         * fast-path 构造：没有 RoutingContext（跳过 Router/BodyHandler），请求体由调用方聚合。
         *
         * @param req  底层请求，不允许为 null
         * @param body 已聚合请求体（null 表示无体）
         */
        VertxServerRequest(io.vertx.core.http.HttpServerRequest req, io.vertx.core.buffer.Buffer body) {
            this(null, req, body);
        }

        private VertxServerRequest(RoutingContext ctx, io.vertx.core.http.HttpServerRequest req,
                                   io.vertx.core.buffer.Buffer body) {
            this.ctx = ctx;
            this.req = req;
            // GET/HEAD 无体，跳过拷贝
            String method = req.method().name();
            if ("GET".equals(method) || "HEAD".equals(method)) {
                this.bodyBytes = EMPTY_BYTES;
            } else if (body != null) {
                // 延迟到真正读取时再拷贝:只读头的处理链不再为 body 付一次内存拷贝
                this.bodyBuffer = body;
            } else {
                this.bodyBytes = EMPTY_BYTES;
            }
        }

        /**
         * 请求体视图（零拷贝）：直接暴露 Netty 底层 NIO 缓冲，不物化 byte[]。
         *
         * <p>契约要求视图在响应写出前保持有效；Vert.x 的请求体缓冲在该请求的
         * Context 结束前不会被回收，适配层在 {@code endVertx()} 中消费完视图，
         * 因此生命周期满足契约。缓冲不支持 NIO 视图（如复合缓冲）时返回 null，
         * 调用方回退 {@code getBody()}。</p>
         *
         * @return 只读视图；不可用时 null
         */
        @Override
        public java.nio.ByteBuffer getBodyView() {
            io.vertx.core.buffer.Buffer buf = bodyBuffer;
            if (buf instanceof io.vertx.core.internal.buffer.BufferInternal internal) {
                try {
                    return internal.getByteBuf().nioBuffer().asReadOnlyBuffer();
                } catch (RuntimeException e) {
                    return null;
                }
            }
            return null;
        }

        /**
         * 物化请求体字节（幂等）。
         *
         * @return 请求体字节
         */
        private byte[] bodyBytes() {
            if (bodyChannel != null) {
                throw new IllegalStateException("请求体已流式，请使用 getBodyStream()");
            }
            byte[] bytes = bodyBytes;
            if (bytes != null) {
                return bytes;
            }
            io.vertx.core.buffer.Buffer buf = bodyBuffer;
            bytes = buf == null ? EMPTY_BYTES : buf.getBytes();
            bodyBytes = bytes;
            bodyBuffer = null;
            return bytes;
        }

        /**
         * 进入流式模式：请求体不再物化为 {@code byte[]}，由 {@link com.chua.common.support.network.server.nio.BodyChannel} 承载。
         *
         * @param segmentCount 通道段数（段数与分片大小共同决定常驻上限）
         */
        void enableBodyStream(int segmentCount) {
            this.bodyChannel = new com.chua.common.support.network.server.nio.BodyChannel(segmentCount);
        }

        /**
         * 请求体通道（流式时非 null，供服务器挂钩「消费方腾空」回调）。
         *
         * @return 通道；非流式返回 null
         */
        com.chua.common.support.network.server.nio.BodyChannel bodyChannel() {
            return bodyChannel;
        }

        /**
         * 当前请求是否按流式处理。
         *
         * @return true 表示流式
         */
        boolean streamsBody() {
            return bodyChannel != null;
        }

        /**
         * 投递一段请求体字节（事件循环线程）。
         *
         * @param segment 字节段
         * @return true 表示已入队；false 表示队列已满（调用方应暂停读）
         */
        boolean offerBytes(byte[] segment) {
            com.chua.common.support.network.server.nio.BodyChannel channel = bodyChannel;
            if (channel == null) {
                return true;
            }
            return channel.offer(segment);
        }

        /**
         * 标记请求体已投递完毕。
         */
        void finishBodyStream() {
            com.chua.common.support.network.server.nio.BodyChannel channel = bodyChannel;
            if (channel != null) {
                channel.finish();
            }
        }

        /**
         * 让流式体以异常结束（断链 / 停机 / 读失败），唤醒阻塞中的消费者。
         *
         * @param cause 原因
         */
        void failBodyStream(java.io.IOException cause) {
            com.chua.common.support.network.server.nio.BodyChannel channel = bodyChannel;
            if (channel != null) {
                channel.fail(cause);
            }
        }

        /**
         * 流式体是否已被消费方读完并全部取走（用于 keep-alive 判定）。
         *
         * @return true 表示已读完
         */
        boolean isBodyConsumed() {
            com.chua.common.support.network.server.nio.BodyChannel channel = bodyChannel;
            return channel != null && channel.isFinished() && channel.pendingSegments() == 0;
        }

        /**
         * 获取Uri
        */
        @Override
        public String getUri() {
            return req.uri();
        }

        /**
         * 获取路径
        */
        @Override
        public String getPath() {
            return req.path();
        }

        /**
         * 获取方法
        */
        @Override
        public HttpMethod getMethod() {
            HttpMethod cached = methodCache;
            if (cached == null) {
                cached = HttpMethod.valueOf(req.method().name());
                methodCache = cached;
            }
            return cached;
        }

        /**
         * 获取头部
        */
        @Override
        public String getHeader(String name) {
            return req.getHeader(name);
        }

        /**
         * 获取头部
        */
        @Override
        public HttpHeader getHeaders() {
            // 与 NIO 侧同口径：每次返回新对象。调用方可能 add/remove（HttpHeader 可变），
            // 缓存会让一处修改泄漏到其它调用方，语义不同，故不缓存。
            HttpHeader h = HttpHeader.create();
            req.headers().forEach(e -> h.add(e.getKey(), e.getValue()));
            return h;
        }

        /**
         * 获取参数
        */
        @Override
        public Map<String, String> getParams() {
            // 与 NIO 侧（NioServerRequest#getParams）同口径：缓存不可变副本。
            // 原实现每次新建可变 Map 并全量拷贝，调用方若 add/put 会污染后续调用；
            // 这里用 Map.copyOf 固化后再缓存，既省重复拷贝也不改变"不可修改"的语义。
            Map<String, String> cached = paramsCache;
            if (cached != null) {
                return cached;
            }
            Map<String, String> params = Wraps.map();
            req.params().forEach(e -> params.put(e.getKey(), e.getValue()));
            Map<String, String> resolved = Map.copyOf(params);
            paramsCache = resolved;
            return resolved;
        }

        /**
         * 获取参数
        */
        @Override
        public String getParam(String name) {
            return req.getParam(name);
        }

        /**
         * 获取内容类型
        */
        @Override
        public String getContentType() {
            return req.getHeader("Content-Type");
        }

        /**
         * 获取内容获取长度
        */
        @Override
        public long getContentLength() {
            com.chua.common.support.network.server.nio.BodyChannel channel = bodyChannel;
            if (channel != null) {
                // 流式：体不物化，长度只来自 Content-Length 声明
                long declared = streamContentLength;
                if (declared == Long.MIN_VALUE) {
                    declared = parseContentLength(req.getHeader("Content-Length"));
                    streamContentLength = declared;
                }
                return declared;
            }
            // 未物化时直接取缓冲长度，避免仅查长度就触发整份 body 拷贝
            byte[] bytes = bodyBytes;
            if (bytes != null) {
                return bytes.length;
            }
            io.vertx.core.buffer.Buffer buf = bodyBuffer;
            return buf != null ? buf.length() : 0;
        }

        /**
         * 获取主体
        */
        @Override
        public byte[] getBody() {
            return bodyBytes();
        }

        /**
         * 请求体流（流式时直接从通道读，不再整块在内存）。
         *
         * @return 请求体流
         */
        @Override
        public java.io.InputStream getBodyStream() {
            com.chua.common.support.network.server.nio.BodyChannel channel = bodyChannel;
            return channel != null ? channel.newStream() : ServerRequest.super.getBodyStream();
        }

        /**
         * 当前请求体是否走了流式通道。
         *
         * @return true 表示流式（此时 {@link #getBody()} 不可用）
         */
        @Override
        public boolean isBodyStreamed() {
            return bodyChannel != null;
        }

        /**
         * 获取主体字符串
        */
        @Override
        public String getBodyString() {
            byte[] bytes = bodyBytes();
            return bytes.length == 0 ? "" : new String(bytes, StandardCharsets.UTF_8);
        }

        /**
         * 获取输入流
        */
        @Override
        public InputStream getInputStream() {
            return new java.io.ByteArrayInputStream(getBody());
        }

        /**
         * 获取远程地址
        */
        @Override
        public String getRemoteAddress() {
            return req.remoteAddress().host();
        }

        /**
         * 获取远程端口
        */
        @Override
        public int getRemotePort() {
            return req.remoteAddress().port();
        }

        /**
         * 获取Attributes
        */
        @Override
        public Map<String, Object> getAttributes() {
            java.util.concurrent.ConcurrentHashMap<String, Object> attrs = attributes;
            if (attrs == null) {
                attrs = new java.util.concurrent.ConcurrentHashMap<>(4);
                attributes = attrs;
            }
            return attrs;
        }

        /**
         * 获取Attribute
        */
        @Override
        public Object getAttribute(String name) {
            java.util.concurrent.ConcurrentHashMap<String, Object> attrs = attributes;
            return attrs == null ? null : attrs.get(name);
        }

        /**
         * 设置Attribute
        */
        @Override
        public void setAttribute(String name, Object value) {
            java.util.concurrent.ConcurrentHashMap<String, Object> attrs = attributes;
            if (attrs == null) {
                attrs = new java.util.concurrent.ConcurrentHashMap<>(4);
                attributes = attrs;
            }
            attrs.put(name, value);
        }

        /**
         * 获取form数据
        */
        @Override
        public Map<String, String> getFormData() {
            // 与 getParams() 同口径：缓存不可变副本；原实现每次新建 LinkedHashMap 并全量拷贝。
            Map<String, String> cached = formDataCache;
            if (cached != null) {
                return cached;
            }
            Map<String, String> form = Wraps.linkedMap();
            if (req.formAttributes() != null) {
                req.formAttributes().forEach(e -> form.put(e.getKey(), e.getValue()));
            }
            Map<String, String> resolved = Map.copyOf(form);
            formDataCache = resolved;
            return resolved;
        }

        /**
         * 获取文件
        */
        @Override
        public List<FormFile> getFiles() {
            List<FormFile> cached = filesCache;
            if (cached != null) {
                return cached;
            }
            List<io.vertx.ext.web.FileUpload> uploads = ctx.fileUploads();
            List<FormFile> resolved;
            if (CollectionUtils.isEmpty(uploads)) {
                // debug 关闭时原先也会求值参数（含 ctx.body().length()），无上传场景白付开销
                if (log.isDebugEnabled()) {
                    log.debug("[VF] ct={} uploads=0", req.getHeader("Content-Type"));
                }
                resolved = java.util.Collections.emptyList();
            } else {
                log.debug("[VF] ct={} uploads={} bodyLen={}",
                        req.getHeader("Content-Type"),
                        uploads.size(),
                        ctx.body() == null ? -1 : ctx.body().length());
                List<FormFile> files = Wraps.list();
                for (io.vertx.ext.web.FileUpload fu : uploads) {
                    String filePath = fu.uploadedFileName();
                    byte[] data;
                    try {
                        data = filePath != null
                                ? java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(filePath))
                                : new byte[0];
                    } catch (java.io.IOException e) {
                        data = new byte[0];
                    }
                    files.add(new FormFile(fu.name(), fu.fileName(), fu.contentType(), data));
                }
                resolved = java.util.List.copyOf(files);
            }
            filesCache = resolved;
            return resolved;
        }
    }
}
