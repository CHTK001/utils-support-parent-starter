package com.chua.quarkus.support.server;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.http.HttpHeader;
import com.chua.common.support.network.http.HttpMethod;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.request.FormFile;
import com.chua.common.support.network.server.request.ServerRequest;
import com.chua.common.support.network.server.response.ServerResponse;
import com.chua.common.support.spi.annotations.Spi;
import io.vertx.core.Vertx;
import io.vertx.core.VertxOptions;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpServerOptions;
import io.vertx.core.net.PemKeyCertOptions;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;
import lombok.extern.slf4j.Slf4j;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.CollectionUtils;

/**
 * 基于 Vert.x 的 Quarkus 风格 HTTP 服务器实现，支持同步阻塞和响应式两种模式。
 *
 * <p>Quarkus 框架底层使用 Vert.x 作为 HTTP 引擎，本实现提供与 Quarkus 兼容的
 * HTTP 服务器功能。通过 SPI 键 {@code quarkus} 或 {@code quarkus-http} 选取。</p>
 *
 * <p>同步模式（默认）：过滤器链在 Vert.x Worker 线程池中执行。</p>
 * <p>响应式模式（{@link ServerSetting#isReactor()} = true）：过滤器链在 Vert.x EventLoop 线程上执行。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi({"quarkus-http", "quarkus"})
public class QuarkusHttpServer extends AbstractServer {

    /**
     * Vert.x 实例
     */
    private Vertx vertx;

    /**
     * Vert.x HTTP 服务器
     */
    /**
     * 共享监听的 server 实例列表。
     *
     * <p>Vert.x 的 HTTP server 单实例只用一个 event loop；多核吞吐必须在同一端口
     * 创建多个共享监听实例，由 Vert.x 轮询分发连接。</p>
     */
    private final java.util.List<io.vertx.core.http.HttpServer> servers =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    /**
     * 单机最多创建的 server 实例数
     */
    private static final int MAX_SERVER_INSTANCES = 8;

    /**
     * 是否使用 事件循环 线程（响应式模式）。
     */
    private boolean reactive;

    /**
     * 非响应式模式的虚拟线程执行器（`plugin.quarkus.http.vthreads=true` 时启用）。
     */
    private java.util.concurrent.ExecutorService virtualThreadExecutor;

    /**
     * 创建 quarkushttp服务端 实例
     * @param setting setting
     */
    public QuarkusHttpServer(ServerSetting setting) {
        super(setting);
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
     * 执行开始
    */
    @Override
    protected void doStart() {
        rejectStreamEncryption("HTTP 实现请使用 ServerSetting#ssl（certPath/keyPath 已接入 PemKeyCertOptions）启用 TLS");
        this.reactive = setting.isReactor();
        int eventLoopPoolSize = Math.max(setting.getBossThreads(), 2);
        int workerPoolSize = Math.max(setting.getWorkerThreads(), Runtime.getRuntime().availableProcessors() * 4);

        VertxOptions opts = new VertxOptions()
                .setEventLoopPoolSize(eventLoopPoolSize)
                .setWorkerPoolSize(workerPoolSize)
                .setPreferNativeTransport(true);
        vertx = Vertx.vertx(opts);
        if (Boolean.getBoolean("plugin.quarkus.http.vthreads")) {
            virtualThreadExecutor = com.chua.common.support.utils.ThreadUtils.newVirtualThreadPerTaskExecutor();
        }

        HttpServerOptions httpOpts = new HttpServerOptions()
                .setHost(setting.getHost())
                .setPort(setting.getPort())
                .setMaxHeaderSize((int) setting.getMaxRequestSize())
                .setAcceptBacklog(Math.max(setting.getBacklog(), 2048))
                .setTcpFastOpen(true)
                .setTcpNoDelay(setting.isTcpNoDelay())
                .setReusePort(setting.isSoReuseAddr())
                .setLogActivity(false);

        if (setting.getSsl() != null && setting.getSsl().isEnabled()) {
            httpOpts.setSsl(true);
            ServerSetting.SslConfig ssl = setting.getSsl();
            if (ssl.getCertPath() != null && ssl.getKeyPath() != null) {
                httpOpts.setKeyCertOptions(new PemKeyCertOptions()
                        .setKeyPath(ssl.getKeyPath())
                        .setCertPath(ssl.getCertPath()));
            }
        }

        // Vert.x HTTP server 单实例只用一个 event loop；多核要同端口多实例共享监听。
        // 每个实例在独立线程中进入 runOnContext，避免 sticky 绑定把实例压回同一 loop。
        startSharedServers(httpOpts);
        log.info("Quarkus HttpServer started on {}:{} (instances={})",
                setting.getHost(), setting.getPort(), servers.size());
    }

    /**
     * 启动多个共享监听的 server 实例（Vert.x 官方多核用法）。
     *
     * @param httpOpts 监听参数
     */
    private void startSharedServers(HttpServerOptions httpOpts) {
        int defaultInstances = Math.max(1, Math.min(Runtime.getRuntime().availableProcessors(), MAX_SERVER_INSTANCES));
        int configuredInstances = Integer.getInteger("plugin.quarkus.http.instances", 0);
        int instances = configuredInstances > 0 ? configuredInstances : defaultInstances;
        if (setting.getPort() == 0) {
            instances = 1;
        }
        final int listenPort = setting.getPort();
        final int serverInstances = instances;
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(serverInstances);
        java.util.concurrent.atomic.AtomicReference<Throwable> startFailure =
                new java.util.concurrent.atomic.AtomicReference<>();
        for (int i = 0; i < serverInstances; i++) {
            Thread starter = new Thread(() -> vertx.runOnContext(ignored -> {
                try {
                    Router router = createRouter();
                    io.vertx.core.http.HttpServer httpServer = vertx.createHttpServer(httpOpts);
                    httpServer.requestHandler(router).listen(listenPort, setting.getHost()).onComplete(ar -> {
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
            }), "quarkus-http-starter-" + i);
            starter.setDaemon(true);
            starter.start();
        }
        try {
            if (!latch.await(30, java.util.concurrent.TimeUnit.SECONDS)) {
                startFailure.compareAndSet(null, new IllegalStateException("Quarkus 共享 server 启动超时"));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            startFailure.compareAndSet(null, e);
        }
        if (startFailure.get() != null) {
            closeServers();
            throw new IllegalStateException("Quarkus HTTP Server 启动失败", startFailure.get());
        }
        if (servers.isEmpty()) {
            throw new IllegalStateException("Quarkus HTTP Server 没有成功监听");
        }
        if (setting.getPort() == 0) {
            setting.setPort(servers.get(0).actualPort());
        }
    }

    /**
     * 创建一份路由表（每个 server 实例在自己的 event loop 上调用一次）。
     *
     * @return 路由表
     */
    private Router createRouter() {
        Router router = Router.router(vertx);
        router.route().handler(BodyHandler.create()
                .setBodyLimit(setting.getMaxRequestSize())
                .setHandleFileUploads(true));

        router.route().handler(ctx -> {
            QuarkusServerRequest request = new QuarkusServerRequest(ctx);
            QuarkusServerResponse response = new QuarkusServerResponse(ctx);
            if (reactive) {
                doHandle(request, response);
                if (!response.isCommitted()) {
                    response.endVertx();
                }
            } else if (virtualThreadExecutor != null) {
                io.vertx.core.Context loopContext = io.vertx.core.Vertx.currentContext();
                virtualThreadExecutor.execute(() -> {
                    try {
                        doHandle(request, response);
                    } catch (Throwable t) {
                        log.warn("[quarkus-http] handler execution failed: {}", t.getMessage(), t);
                    } finally {
                        endOnLoop(loopContext, ctx.vertx(), response);
                    }
                });
            } else {
                ctx.vertx().executeBlocking(() -> {
                    doHandle(request, response);
                    return null;
                }, false).onComplete(ar -> {
                    if (!response.isCommitted()) {
                        response.endVertx();
                    }
                });
            }
        });
        return router;
    }

    /**
     * 在请求所属的 event-loop 上完成响应写回。
     *
     * @param loopContext 请求进入时的 Context，可为 null
     * @param vertx       Vert.x 实例
     * @param response    响应
     */
    private static void endOnLoop(io.vertx.core.Context loopContext, io.vertx.core.Vertx vertx,
                                  QuarkusServerResponse response) {
        Runnable task = () -> {
            if (!response.isCommitted()) {
                response.endVertx();
            }
        };
        if (loopContext != null) {
            loopContext.runOnContext(ignored -> task.run());
        } else {
            vertx.runOnContext(ignored -> task.run());
        }
    }

    /**
     * 关闭全部共享 server 实例。
     */
    private void closeServers() {
        for (io.vertx.core.http.HttpServer httpServer : servers) {
            try {
                httpServer.close().toCompletionStage().toCompletableFuture().join();
            } catch (Exception e) {
                log.debug("[quarkus] 关闭 server 失败，已忽略: {}", e.getMessage());
            }
        }
        servers.clear();
    }

    /**
     * 执行处理
     *
     * @param request 请求
     * @param response 响应
     */
    private void doHandle(QuarkusServerRequest request, QuarkusServerResponse response) {
        try {
            handleRequest(request, response);
        } catch (Exception e) {
            log.warn("过滤器链执行异常: {}", e.getMessage(), e);
            if (!response.isEnded()) {
                response.sendError(500, "Internal Server Error");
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
                log.debug("[quarkus] 关闭 vertx 实例失败，已忽略: {}", e.getMessage());
            }
        }
        log.info("Quarkus HttpServer stopped");
    }

    // ======================== Response ========================
    /**
     * quarkus服务端响应类。
     *
     * @author CH
     * @since 4.0.0
     */

    static class QuarkusServerResponse implements ServerResponse {

        /**
         * ctx
         */
        private final RoutingContext ctx;
        /**
         * 状态
         */
        private int status = 200;
        /**
         * 数据内容
         */
        private byte[] body;
        /**
         * 头部
         */
        private final Map<String, String> headers = new ConcurrentHashMap<>();
        /**
         * 内容 类型
         */
        private String contentType;
        /**
         * committed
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
         * sse Mode
         */
        private boolean sseMode;

        /**
         * Quarkus Server Response
         * @param ctx 参数
         * @return 返回值
        */
        QuarkusServerResponse(RoutingContext ctx) {
            this.ctx = ctx;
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
                headers.put(name, value);
            }
            return this;
        }

        /**
         * 获取头部
        */
        @Override
        public String getHeader(String name) {
            return headers.get(name);
        }

        /**
         * 获取头部
        */
        @Override
        public HttpHeader getHeaders() {
            HttpHeader h = HttpHeader.create();
            headers.forEach(h::add);
            return h;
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
            return new java.io.ByteArrayOutputStream();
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
            headers.put("Location", location);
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
                headers.clear();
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
            ctx.response().write(Buffer.buffer(bytes));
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
                io.vertx.core.http.HttpServerResponse resp = ctx.response()
                        .setStatusCode(200)
                        .putHeader("Content-Type", "text/event-stream; charset=utf-8")
                        .putHeader("Cache-Control", "no-cache")
                        .putHeader("Connection", "keep-alive")
                        .setChunked(true);
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    resp.putHeader(e.getKey(), e.getValue());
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
            StringBuilder sb = new StringBuilder();
            if (StringUtils.isNotEmpty(event)) {
                sb.append("event: ").append(event).append("\n");
            }
            if (data != null) {
                for (String line : data.split("\n")) {
                    sb.append("data: ").append(line).append("\n");
                }
            }
            sb.append("\n");
            ctx.response().write(Buffer.buffer(sb.toString(), StandardCharsets.UTF_8.name()));
        }

        /**
         * Sse关闭
        */
        @Override
        public void sseClose() {
            sseEvent(null, "[DONE]");
            this.ended = true;
            this.committed = true;
            ctx.response().end();
        }

        void endVertx() {
            if (committed) {
                return;
            }
            committed = true;
            ended = true;
            io.vertx.core.http.HttpServerResponse resp = ctx.response().setStatusCode(status);
            for (Map.Entry<String, String> e : headers.entrySet()) {
                resp.putHeader(e.getKey(), e.getValue());
            }
            if (contentType != null) {
                resp.putHeader("Content-Type", contentType);
            }
            byte[] resolvedBody = body != null ? body : resolveResult(result);
            if (resolvedBody != null) {
                resp.end(Buffer.buffer(resolvedBody));
            } else {
                resp.end();
            }
        }
    }

        /**
         * 由 设置结果 设置的结果对象派生出响应体字节（对齐 抽象服务端#转换结果 语义）：
         * 字符串 → UTF-8、byte[] → 原样、路径 → 文件字节、其他 → 转为字符串() 字节。
         * 仅在 主体 未显式设置时生效，避免覆盖 设置主体。
         *
         * @param r 处理器 通过 设置结果 设置的结果对象
         * @return 派生的响应体字节；r 为 空 返回 空
         */
        private static byte[] resolveResult(Object r) {
            if (r == null) {
                return null;
            }
            if (r instanceof String s) {
                return s.getBytes(StandardCharsets.UTF_8);
            }
            if (r instanceof byte[] b) {
                return b;
            }
            if (r instanceof java.nio.file.Path p) {
                try {
                    return java.nio.file.Files.readAllBytes(p);
                } catch (Exception e) {
                    return null;
                }
            }
            return r.toString().getBytes(StandardCharsets.UTF_8);
        }

    // ======================== Request ========================
    /**
     * quarkus服务端请求类。
     *
     * @author CH
     * @since 4.0.0
     */

    static class QuarkusServerRequest implements ServerRequest {

        /**
         * ctx
         */
        private final RoutingContext ctx;
        /**
         * 内容 Bytes（惰性物化：只有调用 getBody 等读取方法才拷贝；null 表示尚未物化）
         */
        private byte[] bodyBytes;
        /**
         * Vert.x 内部缓冲（惰性物化的来源；GET/HEAD 为 null）
         */
        private io.vertx.core.buffer.Buffer bodyBuffer;
        /**
         * 表单字段缓存（null 表示未解析；与 request 同生命周期，不可变副本）
         */
        private Map<String, String> formDataCache;
        /**
         * 上传文件缓存（null 表示未读取；首次读取后不再重复读盘）
         */
        private List<FormFile> filesCache;
        /**
         * attributes（惰性创建：首次写入才分配，与 NIO/JDK 同口径）
         */
        private Map<String, Object> attributes;

        /**
         * Quarkus Server Request
         * @param ctx 参数
         * @return 返回值
        */
        QuarkusServerRequest(RoutingContext ctx) {
            this.ctx = ctx;
            // 不在构造期拷贝 body：只读头的处理链不再为 body 付一次内存拷贝；
            // GET/HEAD 无主体直接给空数组，其余首次读取时才物化（与 Vert.x 侧同口径）
            String method = ctx.request().method().name();
            if ("GET".equals(method) || "HEAD".equals(method)) {
                this.bodyBytes = new byte[0];
            } else if (ctx.body() != null && ctx.body().buffer() != null) {
                this.bodyBuffer = ctx.body().buffer();
            } else {
                this.bodyBytes = new byte[0];
            }
        }

        /**
         * 物化请求体字节（幂等）。
         */
        private byte[] bodyBytes() {
            byte[] bytes = bodyBytes;
            if (bytes != null) {
                return bytes;
            }
            io.vertx.core.buffer.Buffer buf = bodyBuffer;
            bytes = buf == null ? new byte[0] : buf.getBytes();
            bodyBytes = bytes;
            bodyBuffer = null;
            return bytes;
        }

        /**
         * 获取Uri
        */
        @Override
        public String getUri() {
            return ctx.request().uri();
        }

        /**
         * 获取路径
        */
        @Override
        public String getPath() {
            return ctx.request().path();
        }

        /**
         * 获取方法
        */
        @Override
        public HttpMethod getMethod() {
            return HttpMethod.valueOf(ctx.request().method().name());
        }

        /**
         * 获取头部
        */
        @Override
        public String getHeader(String name) {
            return ctx.request().getHeader(name);
        }

        /**
         * 获取头部
        */
        @Override
        public HttpHeader getHeaders() {
            HttpHeader h = HttpHeader.create();
            ctx.request().headers().forEach(e -> h.add(e.getKey(), e.getValue()));
            return h;
        }

        /**
         * 获取参数
        */
        @Override
        public Map<String, String> getParams() {
            Map<String, String> params = Wraps.map();
            ctx.request().params().forEach(e -> params.put(e.getKey(), e.getValue()));
            return params;
        }

        /**
         * 获取参数
        */
        @Override
        public String getParam(String name) {
            return ctx.request().getParam(name);
        }

        /**
         * 获取内容类型
        */
        @Override
        public String getContentType() {
            return ctx.request().getHeader("Content-Type");
        }

        /**
         * 获取内容获取长度
        */
        @Override
        public long getContentLength() {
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
            return ctx.request().remoteAddress().host();
        }

        /**
         * 获取远程端口
        */
        @Override
        public int getRemotePort() {
            return ctx.request().remoteAddress().port();
        }

        /**
         * 获取Attributes
        */
        @Override
        public Map<String, Object> getAttributes() {
            Map<String, Object> attrs = attributes;
            if (attrs == null) {
                attrs = new ConcurrentHashMap<>();
                attributes = attrs;
            }
            return attrs;
        }

        /**
         * 获取Attribute
        */
        @Override
        public Object getAttribute(String name) {
            Map<String, Object> attrs = attributes;
            return attrs == null ? null : attrs.get(name);
        }

        /**
         * 设置Attribute
        */
        @Override
        public void setAttribute(String name, Object value) {
            getAttributes().put(name, value);
        }

        /**
         * 获取form数据
        */
        @Override
        public Map<String, String> getFormData() {
            Map<String, String> cached = formDataCache;
            if (cached != null) {
                return cached;
            }
            Map<String, String> form = Wraps.linkedMap();
            var req = ctx.request();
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
            List<FormFile> resolved = resolveFiles();
            filesCache = resolved;
            return resolved;
        }

        private List<FormFile> resolveFiles() {
            List<io.vertx.ext.web.FileUpload> uploads = ctx.fileUploads();
            if (CollectionUtils.isEmpty(uploads)) {
                return java.util.Collections.emptyList();
            }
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
            return java.util.List.copyOf(files);
        }
    }
}