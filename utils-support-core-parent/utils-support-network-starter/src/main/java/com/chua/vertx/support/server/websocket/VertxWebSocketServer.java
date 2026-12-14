package com.chua.vertx.support.server.websocket;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.server.handler.ServerHandler;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.request.ServerRequest;
import com.chua.common.support.network.server.response.ServerResponse;
import com.chua.common.support.objects.annotation.OnClose;
import com.chua.common.support.objects.annotation.OnMessage;
import com.chua.common.support.objects.annotation.OnOpen;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.reflection.ReflectUtils;
import io.vertx.core.Vertx;
import io.vertx.core.VertxOptions;
import io.vertx.core.http.ServerWebSocket;
import lombok.extern.slf4j.Slf4j;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import com.chua.common.support.utils.StringUtils;

/**
 * 基于 Vert.x 的 WebSocket 服务端。
 *
 * @author CH
 * @since 4.0.0
 */
@Slf4j
@Spi("vertx-websocket")
public class VertxWebSocketServer extends AbstractServer {

    /**
     * Vertx
    */
    private Vertx vertx;
    /**
     * 服务器
    */
    /**
     * 共享同一端口的多个 HttpServer 实例（Vert.x 5 单实例只用一个 event loop）。
     */
    private final List<io.vertx.core.http.HttpServer> servers = new CopyOnWriteArrayList<>();

    /**
     * 共享监听的最大实例数。
     */
    private static final int MAX_SERVER_INSTANCES = 8;
    /**
     * topic处理器
    */
    private final Map<String, List<ServerHandler>> topicHandlers = new ConcurrentHashMap<>();
    /**
     * Connections
    */
    private final List<ServerWebSocket> connections = new CopyOnWriteArrayList<>();

    /**
     * 创建 vertxwebSocket服务端 实例
     * @param setting setting
     */
    public VertxWebSocketServer(ServerSetting setting) {
        super(setting);
    }

    /**
     * 执行开始
    */
    @Override
    protected void doStart() {
        rejectStreamEncryption("WebSocket 实现未接 TLS，需要加密请用反向代理终结 TLS 或改用支持 wss 的实现");
        // 事件循环数提到 CPU 核数:WebSocket 帧解析/回显都在事件循环执行,
 // bossthreads 默认 1 会让单事件循环成为高并发吞吐瓶颈
        int eventLoopPoolSize = setting.resolveEventLoops();
        int workerPoolSize = setting.resolveWorkerThreads();

        var opts = new VertxOptions()
                .setEventLoopPoolSize(eventLoopPoolSize)
                .setWorkerPoolSize(workerPoolSize)
                .setPreferNativeTransport(true);
        vertx = Vertx.vertx(opts);

        io.vertx.core.http.HttpServerOptions httpOpts = new io.vertx.core.http.HttpServerOptions()
                .setHost(setting.getHost())
                .setPort(setting.getPort())
                .setAcceptBacklog(Math.max(setting.getBacklog(), 2048))
                .setTcpFastOpen(true)
                .setTcpNoDelay(setting.isTcpNoDelay())
                .setReusePort(setting.isSoReuseAddr())
                .setMaxWebSocketFrameSize(setting.getMaxFrameSize())
                .setMaxWebSocketMessageSize(setting.getMaxFrameSize() * 4);
        io.vertx.core.Handler<ServerWebSocket> wsHandler = ws -> {
            connections.add(ws);
            invokeAnnotatedMethods(OnOpen.class);

            ws.textMessageHandler(text -> {
                String topic = "default";
                String body = text;
                int idx = text.indexOf('\n');
                if (idx > 0) {
                    topic = text.substring(0, idx).trim();
                    body = text.substring(idx + 1);
                } else if (idx == 0) {
                    body = text.substring(1);
                }
                String finalTopic = topic;
                String finalBody = body;
                List<ServerHandler> handlers = topicHandlers.get(finalTopic);
                if (handlers == null) {
                    return;
                }
 // 事件循环直跑:WebSocket 回声 处理器 为非阻塞回调,无需 执行阻塞 切 工人 线程,
                // 高并发下省去每消息线程切换 + 队列调度开销,吞吐显著提升
                // 直接调用订阅处理器：原实现走 handleRequest（路由/过滤器链），
                // 那条路径不查 topicHandlers，导致 onSubscribe 注册的处理器永远不会被调用。
                for (ServerHandler handler : handlers) {
                    var request = new VertxServerRequest(finalTopic, finalBody);
                    var response = new VertxServerResponse(ws);
                    try {
                        handler.handle(request, response);
                    } catch (Exception e) {
                        log.warn("Vert.x WebSocket handler error: {}", e.getMessage(), e);
                    }
                    // 回写统一出口：`end(...)` 走 setBody、`setResult(...)` 走 result，
                    // 两条路径都必须在这里写出——此前只有 setResult 自写，`resp.end(body)`
                    // 永远不回帧（JDK 版是在 handler 后统一检查 getResult，两版口径不一致）
                    writeResult(ws, response);
                }
            });

            ws.binaryMessageHandler(data -> {
                // 按字节找首个 '\n' 分主题，避免整帧 toString() 再编码回 byte[] 的往返。
                int nl = -1;
                for (int i = 0; i < data.length(); i++) {
                    if (data.getByte(i) == '\n') { nl = i; break; }
                }
                String topic = "default";
                int bodyOffset = 0;
                if (nl > 0) {
                    topic = data.getString(0, nl, "UTF-8").trim();
                    bodyOffset = nl + 1;
                } else if (nl == 0) {
                    bodyOffset = 1;
                }
                String finalTopic = topic;
                int finalOffset = bodyOffset;
                int finalLength = data.length() - bodyOffset;
                List<ServerHandler> handlers = topicHandlers.get(finalTopic);
                if (handlers == null) {
                    return;
                }
 // 事件循环直跑:WebSocket 回声 处理器 为非阻塞回调,无需 执行阻塞 切 工人 线程,
                // 高并发下省去每消息线程切换 + 队列调度开销,吞吐显著提升
                // 直接调用订阅处理器：原实现走 handleRequest（路由/过滤器链），
                // 那条路径不查 topicHandlers，导致 onSubscribe 注册的处理器永远不会被调用。
                for (ServerHandler handler : handlers) {
                    var request = new VertxServerRequest(finalTopic, data, finalOffset, finalLength);
                    var response = new VertxServerResponse(ws);
                    try {
                        handler.handle(request, response);
                    } catch (Exception e) {
                        log.warn("Vert.x WebSocket handler error: {}", e.getMessage(), e);
                    }
                    // 回写统一出口：`end(...)` 走 setBody、`setResult(...)` 走 result，
                    // 两条路径都必须在这里写出——此前只有 setResult 自写，`resp.end(body)`
                    // 永远不回帧（JDK 版是在 handler 后统一检查 getResult，两版口径不一致）
                    writeResult(ws, response);
                }
            });

            ws.closeHandler(v -> {
                connections.remove(ws);
                invokeAnnotatedMethods(OnClose.class);
            });
            ws.exceptionHandler(err -> {
                log.warn("Vert.x WebSocket error: {}", err.getMessage(), err);
                connections.remove(ws);
            });
        };
        startSharedServers(httpOpts, wsHandler);
    }

    /**
     * 启动共享端口的多个 HttpServer 实例。
     *
     * <p>Vert.x 5 的单个 HttpServer 只用一个 event loop 承接 accept 与连接：8000 连接风暴下
     * 握手全排在一个 loop 上，实测有一次 3314 个连接建连超时（同口径 JDK 版 0 失败）。
     * 多实例把 accept 分摊到多个 event loop，与 {@code VertxHttpServer} / {@code VertxHttpProxyServer}
     * 相同口径。每个实例必须在独立线程里 {@code runOnContext}——Vert.x 对非 Vert.x 线程按
     * threadId 做 sticky event-loop 绑定，同一线程多次调用仍落同一个 loop。</p>
     *
     * @param httpOpts  监听参数
     * @param wsHandler WebSocket 处理器
     */
    private void startSharedServers(io.vertx.core.http.HttpServerOptions httpOpts,
                                    io.vertx.core.Handler<ServerWebSocket> wsHandler) {
        int instances = 1;
        if (setting.getPort() != 0 && !isWindows()) {
            int defaultInstances = Math.max(1, Math.min(Runtime.getRuntime().availableProcessors(), MAX_SERVER_INSTANCES));
            int configured = Integer.getInteger("plugin.vertx.ws.instances", 0);
            instances = configured > 0 ? configured : defaultInstances;
        }
        final int count = instances;
        final int listenPort = setting.getPort();
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(count);
        java.util.concurrent.atomic.AtomicReference<Throwable> failure =
                new java.util.concurrent.atomic.AtomicReference<>();
        for (int i = 0; i < count; i++) {
            Thread starter = new Thread(() -> vertx.runOnContext(ignored -> {
                try {
                    io.vertx.core.http.HttpServer httpServer = vertx.createHttpServer(httpOpts);
                    httpServer.webSocketHandler(wsHandler);
                    httpServer.listen(listenPort, setting.getHost()).onComplete(ar -> {
                        if (ar.succeeded()) {
                            servers.add(httpServer);
                        } else {
                            failure.compareAndSet(null, ar.cause());
                        }
                        latch.countDown();
                    });
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                    latch.countDown();
                }
            }), "vertx-ws-starter-" + i);
            starter.setDaemon(true);
            starter.start();
        }
        try {
            if (!latch.await(30, java.util.concurrent.TimeUnit.SECONDS)) {
                failure.compareAndSet(null, new IllegalStateException("Vert.x WebSocket 共享 server 启动超时"));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failure.compareAndSet(null, e);
        }
        if (failure.get() != null) {
            closeServers();
            throw new IllegalStateException("Vert.x WebSocket 服务端启动失败", failure.get());
        }
        if (servers.isEmpty()) {
            throw new IllegalStateException("Vert.x WebSocket 服务端没有成功监听");
        }
        // port=0 时回写系统分配的实际端口（与 HTTP Sync 家族同口径），否则 getPort() 恒 0 连不上
        if (listenPort == 0) {
            int actualPort = servers.get(0).actualPort();
            if (actualPort > 0) {
                setting.setPort(actualPort);
            }
        }
        log.info("Vert.x WebSocketServer 已启动: {}:{} (instances={})", setting.getHost(), setting.getPort(), servers.size());
    }

    /**
     * 是否 Windows（Windows 上不做共享端口多实例，保持单实例行为）。
     *
     * @return true 表示 Windows
     */
    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /**
     * 关闭全部共享监听实例。
     */
    private void closeServers() {
        for (io.vertx.core.http.HttpServer httpServer : servers) {
            try {
                httpServer.close().toCompletionStage().toCompletableFuture().join();
            } catch (Exception e) {
                log.debug("[network] 关闭 websocket 监听实例失败，已忽略: {}", e.getMessage());
            }
        }
        servers.clear();
    }

    /**
     * 执行停止
    */
    @Override
    protected void doStop() {
        closeServers();
        if (vertx != null) {
            try {
                vertx.close().toCompletionStage().toCompletableFuture().join();
            } catch (Exception e) {
                log.debug("[network] 关闭 vertx 实例失败，已忽略: {}", e.getMessage());
            }
        }
        connections.clear();
        invokeAnnotatedMethods(OnClose.class);
        log.info("Vert.x WebSocketServer stopped");
    }

    /**
     * 获取协议类型
    */
    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.WS;
    }

    /**
     * 注册Bean
    */
    @Override
    public VertxWebSocketServer registerBean(Object handler) {
        super.registerBean(handler);
        openCallbacks = null;
        closeCallbacks = null;
        if (handler == null) {
            return this;
        }
        Class<?> clazz = handler.getClass();
        for (Method method : clazz.getDeclaredMethods()) {
            // 可访问性由下方 ReflectUtils.invoke（MethodHandle 私有查找）统一处理，不再原生 setAccessible
            if (method.isAnnotationPresent(OnMessage.class)) {
                OnMessage ann = method.getAnnotation(OnMessage.class);
                String topic = ann.value();
                if (StringUtils.isEmpty(topic)) {
                    topic = "default";
                }
                ServerHandler serverHandler = createMessageHandler(handler, method);
                topicHandlers.computeIfAbsent(topic, k -> new CopyOnWriteArrayList<>()).add(serverHandler);
            }
        }
        return this;
    }

    /**
     * On订阅
     *
     * @param topic topic
     * @param handler 处理器
     * @return on订阅的结果
     */
    public VertxWebSocketServer onSubscribe(String topic, ServerHandler handler) {
        topicHandlers.computeIfAbsent(topic, k -> new CopyOnWriteArrayList<>()).add(handler);
        return this;
    }

    /**
     * 发布
     *
     * @param topic topic
     * @param payload payload
     */
    public void publish(String topic, String payload) {
        // 预编码一次并以二进制帧扇出：避免逐连接把同一文本转码一遍，且不再拼中间字符串。
        // Buffer 只读共享是安全的（Vert.x 写出后不回写该 Buffer）；帧载荷仍为 "topic\npayload"。
        io.vertx.core.buffer.Buffer frame = io.vertx.core.buffer.Buffer.buffer()
                .appendString(topic)
                .appendString("\n")
                .appendString(payload);
        for (ServerWebSocket ws : connections) {
            if (!ws.isClosed()) {
                ws.writeBinaryMessage(frame);
            }
        }
    }

    /**
     * 创建消息处理器
     *
     * @param bean Bean
     * @param method 方法
     * @return 创建消息处理器的结果
     */
    private ServerHandler createMessageHandler(Object bean, Method method) {
        // 参数种类与调用签名在注册期预解析：热路径不再每消息 getParameterTypes()（克隆数组）+ 逐参类型比较。
        Class<?>[] paramTypes = method.getParameterTypes();
        String methodName = method.getName();
        Class<?> returnType = method.getReturnType();
        int[] kinds = new int[paramTypes.length];
        for (int i = 0; i < paramTypes.length; i++) {
            Class<?> type = paramTypes[i];
            if (type == com.chua.common.support.network.server.request.ServerRequest.class) {
                kinds[i] = 0;
            } else if (type == com.chua.common.support.network.server.response.ServerResponse.class) {
                kinds[i] = 1;
            } else if (type == String.class) {
                kinds[i] = 2;
            } else if (type == byte[].class) {
                kinds[i] = 3;
            } else {
                throw new IllegalArgumentException("Unsupported param: " + type.getName());
            }
        }
        // 可访问性由下方 ReflectUtils.invoke（MethodHandle 私有查找）统一处理，不再原生 setAccessible
        return (request, response) -> {
            try {
                Object[] args = new Object[paramTypes.length];
                String body = request.getBodyString();
                for (int i = 0; i < kinds.length; i++) {
                    args[i] = switch (kinds[i]) {
                        case 0 -> request;
                        case 1 -> response;
                        case 2 -> body;
                        default -> body != null ? body.getBytes(setting.getCharset()) : null;
                    };
                }
                Object result = ReflectUtils.invoke(bean, methodName, returnType, paramTypes, args);
                if (result != null) {
                    response.setResult(result);
                }
            } catch (Exception e) {
                if (!response.isEnded()) {
                    response.sendError(500, "Internal Server Error");
                }
            }
        };
    }

    /**
     * 调用annotated方法
     *
     * @param annotationType 注解类型
     * @author CH
     * @since 4.0.0
     */
    /**
     * @OnOpen/@OnClose 回调快照：首次连接或注册后失效后重建；
     * 避免每连接都遍历全部 Bean 定义 + 类的方法。
     */
    private record LifecycleCallback(Object bean, String methodName, Class<?> returnType) {
    }

    private volatile List<LifecycleCallback> openCallbacks;
    private volatile List<LifecycleCallback> closeCallbacks;

    private void rebuildLifecycleCallbacks(Class<? extends Annotation> annotationType,
                                           java.util.function.Consumer<List<LifecycleCallback>> sink) {
        java.util.List<LifecycleCallback> found = new java.util.ArrayList<>();
        if (getObjectContext() != null) {
            for (String beanName : getObjectContext().getBeanDefinitionNames()) {
                Object bean = getObjectContext().getBean(beanName, Object.class);
                if (bean == null) {
                    continue;
                }
                for (Method method : bean.getClass().getDeclaredMethods()) {
                    if (method.isAnnotationPresent(annotationType)) {
                        found.add(new LifecycleCallback(bean, method.getName(), method.getReturnType()));
                    }
                }
            }
        }
        sink.accept(java.util.List.copyOf(found));
    }

    private void invokeAnnotatedMethods(Class<? extends Annotation> annotationType) {
        List<LifecycleCallback> callbacks;
        if (annotationType == OnOpen.class) {
            callbacks = openCallbacks;
            if (callbacks == null) {
                rebuildLifecycleCallbacks(annotationType, list -> openCallbacks = list);
                callbacks = openCallbacks;
            }
        } else if (annotationType == OnClose.class) {
            callbacks = closeCallbacks;
            if (callbacks == null) {
                rebuildLifecycleCallbacks(annotationType, list -> closeCallbacks = list);
                callbacks = closeCallbacks;
            }
        } else {
            // 其它注解类型保持原全量扫描语义
            rebuildLifecycleCallbacks(annotationType, list -> { });
            callbacks = java.util.List.of();
            if (getObjectContext() == null) {
                return;
            }
            for (String beanName : getObjectContext().getBeanDefinitionNames()) {
                Object bean = getObjectContext().getBean(beanName, Object.class);
                if (bean == null) {
                    continue;
                }
                for (Method method : bean.getClass().getDeclaredMethods()) {
                    if (method.isAnnotationPresent(annotationType)) {
                        try {
                            ReflectUtils.invoke(bean, method.getName(), method.getReturnType());
                        } catch (Exception e) {
                            log.error("Invoke {} error: {}.{}", annotationType.getSimpleName(),
                                    bean.getClass().getSimpleName(), method.getName(), e);
                        }
                    }
                }
            }
            return;
        }
        for (LifecycleCallback callback : callbacks) {
            try {
                ReflectUtils.invoke(callback.bean(), callback.methodName(), callback.returnType());
            } catch (Exception e) {
                log.error("Invoke {} error: {}.{}", annotationType.getSimpleName(),
                        callback.bean().getClass().getSimpleName(), callback.methodName(), e);
            }
        }
    }

    private static class VertxServerRequest implements ServerRequest {

        /**
         * Topic
        */
        private final String topic;
        /**
         * 请求体
        */
        private final String body;
        private final io.vertx.core.buffer.Buffer bodyBuffer;
        private final int bodyOffset;
        private final int bodyLength;
        /**
         * attributes
        */
        private byte[] bodyBytes;

        private byte[] bodyBytes() {
            byte[] cached = bodyBytes;
            if (cached == null) {
                if (bodyBuffer != null) {
                    cached = new byte[bodyLength];
                    for (int i = 0; i < bodyLength; i++) {
                        cached[i] = bodyBuffer.getByte(bodyOffset + i);
                    }
                } else {
                    cached = body != null ? body.getBytes(java.nio.charset.StandardCharsets.UTF_8) : new byte[0];
                }
                bodyBytes = cached;
            }
            return cached;
        }

        private String bodyText() {
            if (body != null) {
                return body;
            }
            if (bodyBuffer != null) {
                return bodyBuffer.getString(bodyOffset, bodyOffset + bodyLength, "UTF-8");
            }
            byte[] bytes = bodyBytes;
            return bytes == null ? null : new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        }
        /**
         * attributes（惰性创建：绝大多数请求不设属性，避免每消息新建 ConcurrentHashMap）
         */
        private Map<String, Object> attributes;

        /**
         * Vertx Server Request
         * @param body 字符串
         * @param topic 字符串
         * @return 返回值
        */
        VertxServerRequest(String topic, String body) {
            this.topic = topic;
            this.body = body;
            this.bodyBuffer = null;
            this.bodyOffset = 0;
            this.bodyLength = 0;
        }

        /**
         * 二进制帧构造：字节体直接缓存，文本体首次读取才解码（省整帧转字符串再编码往返）。
         *
         * @param topic      主题
         * @param bodyBytes 已切掉主题前缀的字节体
         */
        VertxServerRequest(String topic, byte[] bodyBytes) {
            this.topic = topic;
            this.body = null;
            this.bodyBuffer = null;
            this.bodyOffset = 0;
            this.bodyLength = 0;
            this.bodyBytes = bodyBytes;
        }

        /**
         * 二进制帧 Buffer 切片构造：只记偏移/长度，handler 首次读取体时才物化。
         *
         * @param topic      主题
         * @param bodyBuffer 整帧 Buffer
         * @param offset     体在整帧中的起始偏移（已切掉主题与换行）
         * @param length     体字节数
         */
        VertxServerRequest(String topic, io.vertx.core.buffer.Buffer bodyBuffer, int offset, int length) {
            this.topic = topic;
            this.body = null;
            this.bodyBuffer = bodyBuffer;
            this.bodyOffset = offset;
            this.bodyLength = length;
        }

        /**
         * 获取Uri
        */
        @Override
        public String getUri() {
            return "/ws/" + topic;
        }

        /**
         * 获取路径
        */
        @Override
        public String getPath() {
            return "/ws/" + topic;
        }

        /**
         * 获取方法
        */
        @Override
        public com.chua.common.support.network.http.HttpMethod getMethod() {
            return com.chua.common.support.network.http.HttpMethod.POST;
        }

        /**
         * 获取头部
        */
        @Override
        public String getHeader(String name) {
            return null;
        }

        /**
         * 获取头部
        */
        @Override
        public com.chua.common.support.network.http.HttpHeader getHeaders() {
            return com.chua.common.support.network.http.HttpHeader.create();
        }

        /**
         * 获取参数
        */
        @Override
        public Map<String, String> getParams() {
            return Collections.emptyMap();
        }

        /**
         * 获取参数
        */
        @Override
        public String getParam(String name) {
            return null;
        }

        /**
         * 获取内容类型
        */
        @Override
        public String getContentType() {
            return "text/plain";
        }

        /**
         * 获取内容获取长度
        */
        @Override
        public long getContentLength() {
            if (bodyBuffer != null) {
                return bodyLength;
            }
            return body != null || bodyBytes != null ? bodyBytes().length : -1;
        }

        /**
         * 获取主体
        */
        @Override
        public byte[] getBody() {
            return body != null || bodyBytes != null || bodyBuffer != null ? bodyBytes() : new byte[0];
        }

        /**
         * 获取主体字符串
        */
        @Override
        public String getBodyString() {
            return bodyText();
        }

        /**
         * 获取输入流
        */
        @Override
        public java.io.InputStream getInputStream() {
            return new java.io.ByteArrayInputStream(body != null || bodyBytes != null || bodyBuffer != null ? bodyBytes() : new byte[0]);
        }

        /**
         * 获取远程地址
        */
        @Override
        public String getRemoteAddress() {
            return "127.0.0.1";
        }

        /**
         * 获取远程端口
        */
        @Override
        public int getRemotePort() {
            return 0;
        }

        /**
         * 获取Attributes
        */
        @Override
        public Map<String, Object> getAttributes() {
            Map<String, Object> map = attributes;
            if (map == null) {
                map = new ConcurrentHashMap<>();
                attributes = map;
            }
            return map;
        }

        /**
         * 获取Attribute
        */
        @Override
        public Object getAttribute(String name) {
            Map<String, Object> map = attributes;
            return map == null ? null : map.get(name);
        }

        /**
         * 设置Attribute
         *
         * @param name 名称
         * @param value 值
         * @author CH
         * @since 4.0.0
         */
        @Override
        public void setAttribute(String name, Object value) {
            Map<String, Object> map = attributes;
            if (map == null) {
                map = new ConcurrentHashMap<>();
                attributes = map;
            }
            map.put(name, value);
        }
    }

    /**
     * 把 handler 的返回值转成文本：{@code end(byte[])} 与 {@code end(String)} 都走这里。
     *
     * @param result handler 结果
     * @return 文本；null 表示无内容可回写
     */
    private static String resultText(Object result) {
        if (result == null) {
            return null;
        }
        if (result instanceof byte[] bytes) {
            return bytes.length == 0 ? null : new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        }
        String s = result.toString();
        return s.isEmpty() ? null : s;
    }

    /**
     * 按结果类型回写：{@code byte[]} 走二进制帧（不再转字符串后发文本帧，文本探针口径不变），
     * 其余结果转文本。
     *
     * @param ws       当前连接
     * @param response 当前响应
     */
    private static void writeResult(ServerWebSocket ws, VertxServerResponse response) {
        Object result = response.getResult();
        if (result == null || ws.isClosed()) {
            return;
        }
        if (result instanceof byte[] bytes) {
            if (bytes.length > 0) {
                ws.writeBinaryMessage(io.vertx.core.buffer.Buffer.buffer(bytes));
                response.reset();
            }
            return;
        }
        String out = resultText(result);
        if (out != null) {
            ws.writeTextMessage(out);
            response.reset();
        }
    }

    private static class VertxServerResponse implements ServerResponse {

        /**
         * WS
        */
        private final ServerWebSocket ws;
        /**
         * 结束
        */
        private volatile boolean ended;
        /**
         * committed
        */
        private volatile boolean committed;
        /**
         * 状态
        */
        private int status = 200;
        /**
         * 结果
        */
        private Object result;

        /**
         * Vertx Server Response
         * @param ws 参数
         * @return 返回值
        */
        VertxServerResponse(ServerWebSocket ws) {
            this.ws = ws;
        }

        /**
         * 获取状态
        */
        @Override
        public int getStatus() {
            return status;
        }

        /**
         * 设置状态
        */
        @Override
        public ServerResponse setStatus(int status) {
            this.status = status;
            return this;
        }

        /**
         * 获取头部
        */
        @Override
        public String getHeader(String name) {
            return null;
        }

        /**
         * 设置头部
        */
        @Override
        public ServerResponse setHeader(String name, String value) {
            return this;
        }

        /**
         * 获取头部
        */
        @Override
        public com.chua.common.support.network.http.HttpHeader getHeaders() {
            return com.chua.common.support.network.http.HttpHeader.create();
        }

        /**
         * 获取内容类型
        */
        @Override
        public String getContentType() {
            return null;
        }

        /**
         * 设置内容类型
        */
        @Override
        public ServerResponse setContentType(String contentType) {
            return this;
        }

        /**
         * 设置主体
        */
        @Override
        public ServerResponse setBody(byte[] body) {
            this.result = body;
            return this;
        }

        /**
         * 设置主体
        */
        @Override
        public ServerResponse setBody(String body) {
            this.result = body;
            return this;
        }

        /**
         * 获取主体
        */
        @Override
        public byte[] getBody() {
            return result instanceof byte[] ? (byte[]) result : null;
        }

        /**
         * 获取输出流
        */
        @Override
        public java.io.OutputStream getOutputStream() {
            return new java.io.ByteArrayOutputStream();
        }

        /**
         * 发送Redirect
        */
        @Override
        public ServerResponse sendRedirect(String location) {
            return this;
        }

        /**
         * 发送记录错误
        */
        @Override
        public ServerResponse sendError(int code, String message) {
            this.status = code;
            this.result = message;
            this.ended = true;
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
            this.ended = true;
        }

        /**
         * 重置
        */
        @Override
        public ServerResponse reset() {
            if (!committed) {
                status = 200;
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
        }

        /**
         * 设置结果
        */
        @Override
        public ServerResponse setResult(Object result) {
            // 只记录，不在这里写：写出统一由 handler 循环后的出口负责（与 JDK 版同口径），
            // 否则 end()/setBody() 与 setResult() 会有两套回写路径、且当场写会与循环重复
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
    }
}
