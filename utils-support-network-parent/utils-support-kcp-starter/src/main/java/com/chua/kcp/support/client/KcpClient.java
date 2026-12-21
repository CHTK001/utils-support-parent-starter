package com.chua.kcp.support.client;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.client.Client;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.objects.annotation.OnClose;
import com.chua.common.support.objects.annotation.OnError;
import com.chua.common.support.objects.annotation.OnMessage;
import com.chua.common.support.objects.annotation.OnOpen;
import com.chua.kcp.support.server.KcpServer;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioDatagramChannel;
import kcp.ChannelConfig;
import kcp.KcpListener;
import kcp.Ukcp;
import lombok.extern.slf4j.Slf4j;

import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import com.chua.common.support.utils.StringUtils;

/**
 * 基于 kcp-基础 的 KCP 消息客户端实现，与 {@link KcpServer} 配对使用。
 *
 * <p>通过 KCP 可靠 UDP 长连接与服务端双向同步，支持注册、主题订阅、
 * 消息收发以及 {@code OnOpen}/{@code OnMessage}/{@code OnClose}/{@code OnError} 注解分发。
 * 消息协议采用 {@code topic:payload} 文本格式，客户端以 {@code register:clientId} 完成注册。</p>
 *
 * <h2>使用方式</h2>
 * <pre>{@code
 * KcpClient client = new KcpClient("kcp://127.0.0.1:19380");
 * client.subscribe("order/#", (topic, payload) -> log.info("收到: {}", payload));
 * client.connect();
 * client.send("greet", "hello");
 * client.close();
 * }</pre> * 客户端.关闭();
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
public class KcpClient implements Client {

    /**
     * 注册指令前缀
     */
    private static final String CMD_REGISTER = "register:";

    /**
     * 注册确认主题
     */
    private static final String CMD_REGISTERED = "registered";

    /**
     * 等待注册确认的超时时间（毫秒）
     */
    private static final long REGISTER_TIMEOUT_MS = 3000L;

    /**
     * 默认服务端端口
     */
    private static final int DEFAULT_PORT = 19380;

    /**
     * 请求主题前缀
     */
    private static final String REQ_PREFIX = "req/";

    /**
     * 响应主题前缀
     */
    private static final String RESP_PREFIX = "resp/";

    /**
     * 请求与响应分隔符
     */
    private static final String SEPARATOR = "|";

    /**
     * 等待响应超时（毫秒）
     */
    private static final long DEFAULT_TIMEOUT_MS = 5000L;

    /**
     * 客户端标识
     */
    private final String clientId;

    /**
     * 服务端 URL（kcp://主机:端口）
     */
    private final String serverUrl;

    /**
     * Netty 事件循环组（kcp-基础 复用）
     */
    private EventLoopGroup eventLoopGroup;

    /**
     * kcp-基础 客户端实例
     */
    private kcp.KcpClient kcpBaseClient;

    /**
     * 当前 Ukcp 会话
     */
    private volatile Ukcp session;

    /**
     * 待响应 期货 表（请求id -> 期货）
     */
    private final Map<String, CompletableFuture<String>> pendingRequests = new ConcurrentHashMap<>();

    /**
     * 跨包接收缓冲：服务端批量聚合后一条 KCP 消息可能含多条 \n 分隔的消息，
     * 且大消息会被分包到达（每次 处理接收 只是碎片），未完成行保留到下一包。
     */
    private final StringBuilder receiveBuffer = new StringBuilder(256);

    /**
     * 主题订阅处理器表（topic -> 处理器 列表）
     */
    private final Map<String, List<BiConsumer<String, String>>> topicSubscribers = new ConcurrentHashMap<>();

    /**
     * 客户端元数据
     */
    private final Map<String, Object> metadata = Wraps.map();

    /**
     * 已注册的注解 Bean（Bean类 -> 实例）
     */
    private final Map<Class<?>, Object> annotatedBeans = new ConcurrentHashMap<>();

    /**
     * on打开 注解方法列表
     */
    private final List<AnnotatedMethod> onOpenMethods = new CopyOnWriteArrayList<>();

    /**
     * on关闭 注解方法列表
     */
    private final List<AnnotatedMethod> onCloseMethods = new CopyOnWriteArrayList<>();

    /**
     * on消息 注解方法列表
     */
    private final List<AnnotatedMessage> onMessageMethods = new CopyOnWriteArrayList<>();

    /**
     * on错误 注解方法列表
     */
    private final List<AnnotatedMethod> onErrorMethods = new CopyOnWriteArrayList<>();

    /**
     * 消息监听器列表
     */
    private final List<BiConsumer<String, String>> messageListeners = new CopyOnWriteArrayList<>();

    /**
     * 连接监听器列表
     */
    private final List<Consumer<String>> connectListeners = new CopyOnWriteArrayList<>();

    /**
     * 断开监听器列表
     */
    private final List<Consumer<String>> disconnectListeners = new CopyOnWriteArrayList<>();

    /**
     * 错误监听器列表
     */
    private final List<Consumer<Throwable>> errorListeners = new CopyOnWriteArrayList<>();

    /**
     * 注册确认 期货
     */
    private volatile CompletableFuture<Void> registerFuture;

    /**
     * 客户端 标识 计数器
     */
    private static final AtomicLong CLIENT_COUNTER = new AtomicLong();

    /**
     * 创建 kcp客户端 实例
     * @param serverUrl 服务端url
     */
    public KcpClient(String serverUrl) {
        this("kcp-client-" + CLIENT_COUNTER.incrementAndGet(), serverUrl);
    }

    /**
     * 创建 kcp客户端 实例
     * @param clientId 客户端标识
     * @param serverUrl 服务端url
     */
    public KcpClient(String clientId, String serverUrl) {
        this.clientId = clientId;
        this.serverUrl = serverUrl;
    }

    /**
     * 连接
    */
    public synchronized KcpClient connect() {
        if (session != null) {
            return this;
        }
        try {
            InetSocketAddress remote = parseRemote(serverUrl);
            ChannelConfig config = new ChannelConfig();
            config.setMtu(1400);
            config.setTimeoutMillis(60_000L);
            config.nodelay(true, 1, 2, true);
            eventLoopGroup = new NioEventLoopGroup(1);
            config.setNettyBootstrapGroup(eventLoopGroup, NioDatagramChannel.class);

            kcpBaseClient = new kcp.KcpClient(config);
            registerFuture = new CompletableFuture<>();
            session = kcpBaseClient.connect(new InetSocketAddress("0.0.0.0", 0), remote, config,
                    new OAuthKcpListener());

            // 等待服务端确认（服务端会回 "registered:clientId"）
            registerFuture.get(REGISTER_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            log.error("KCP 连接失败: {}", e.getMessage(), e);
            throw new RuntimeException("KCP 连接失败", e);
        }
        return this;
    }

    /**
     * 断开
    */
    public synchronized KcpClient disconnect() {
        if (session != null) {
            try {
                session.close();
            } catch (Exception e) {
                log.debug("[kcp] 操作失败，已忽略: {}", e.getMessage());
            }
            session = null;
        }
        if (eventLoopGroup != null) {
            eventLoopGroup.shutdownGracefully().syncUninterruptibly();
            eventLoopGroup = null;
        }
        return this;
    }

    /**
     * 是否连接
     *
     * @return 是否连接的结果
     */
    public boolean isConnected() {
        return session != null && session.isActive();
    }

    /**
     * 获取客户端id
     *
     * @return 获取客户端id的结果
     */
    public String getClientId() {
        return clientId;
    }

    /**
     * 发送
     *
     * @param topic topic
     * @param message 消息
     */
    public void send(String topic, Object message) {
        publish(topic, message);
    }

    /**
     * 发布
     *
     * @param topic topic
     * @param message 消息
     */
    public void publish(String topic, Object message) {
        checkConnected();
        writeRaw(topic + ":" + message);
    }

    /**
     * 同步请求-响应。
     * @param topic topic
     * @param message 消息
     * @return 执行的结果
     */
    public String execute(String topic, Object message) {
        return execute(topic, message, DEFAULT_TIMEOUT_MS);
    }

    /**
     * 执行
     *
     * @param topic topic
     * @param message 消息
     * @param timeoutMs 超时ms
     * @return 执行的结果
     */
    public String execute(String topic, Object message, long timeoutMs) {
        try {
            return executeAsync(topic, message, timeoutMs).get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            throw new RuntimeException("KCP 请求执行失败: " + topic, e);
        }
    }

    /**
     * 执行异步
     *
     * @param topic topic
     * @param message 消息
     * @return 执行异步的结果
     */
    public CompletableFuture<String> executeAsync(String topic, Object message) {
        return executeAsync(topic, message, DEFAULT_TIMEOUT_MS);
    }

    /**
     * 执行异步
     *
     * @param topic topic
     * @param message 消息
     * @param timeoutMs 超时ms
     * @return 执行异步的结果
     */
    public CompletableFuture<String> executeAsync(String topic, Object message, long timeoutMs) {
        checkConnected();
        String requestId = java.util.UUID.randomUUID().toString();
        CompletableFuture<String> future = new CompletableFuture<>();
        pendingRequests.put(requestId, future);
        if (timeoutMs > 0) {
            future.orTimeout(timeoutMs, TimeUnit.MILLISECONDS);
        }
        future.whenComplete((result, error) -> pendingRequests.remove(requestId));
        writeRaw(REQ_PREFIX + topic + ":" + requestId + SEPARATOR + message);
        return future;
    }

    /**
     * 订阅
     *
     * @param topic topic
     * @param handler 处理器
     * @return 订阅的结果
     */
    public KcpClient subscribe(String topic, BiConsumer<String, String> handler) {
        topicSubscribers.computeIfAbsent(topic, key -> new CopyOnWriteArrayList<>()).add(handler);
        return this;
    }

    /**
     * 取消订阅
     *
     * @param topic topic
     */
    public void unsubscribe(String topic) {
        topicSubscribers.remove(topic);
    }

    /**
     * on消息
     *
     * @param listener 监听器
     * @return on消息的结果
     */
    public KcpClient onMessage(BiConsumer<String, String> listener) {
        messageListeners.add(listener);
        return this;
    }

    /**
     * On连接
     *
     * @param listener 监听器
     * @return on连接的结果
     */
    public KcpClient onConnect(Consumer<String> listener) {
        connectListeners.add(listener);
        return this;
    }

    /**
     * On断开
     *
     * @param listener 监听器
     * @return on断开连接的结果
     */
    public KcpClient onDisconnect(Consumer<String> listener) {
        disconnectListeners.add(listener);
        return this;
    }

    /**
     * On记录错误
     *
     * @param listener 监听器
     * @return on错误的结果
     */
    public KcpClient onError(Consumer<Throwable> listener) {
        errorListeners.add(listener);
        return this;
    }

    /**
     * 注册Bean
     *
     * @param bean Bean
     * @return 注册Bean的结果
     */
    public KcpClient registerBean(Object bean) {
        if (bean == null) {
            return this;
        }
        Class<?> clazz = bean.getClass();
        annotatedBeans.put(clazz, bean);
        for (Method method : clazz.getDeclaredMethods()) {
            ReflectUtils.setAccessibleAccessible(method);
            if (method.isAnnotationPresent(OnOpen.class)) {
                onOpenMethods.add(new AnnotatedMethod(clazz, method));
            }
            if (method.isAnnotationPresent(OnClose.class)) {
                onCloseMethods.add(new AnnotatedMethod(clazz, method));
            }
            if (method.isAnnotationPresent(OnMessage.class)) {
                OnMessage annotation = method.getAnnotation(OnMessage.class);
                String topic = annotation.value();
                if (StringUtils.isEmpty(topic)) {
                    topic = "#";
                }
                onMessageMethods.add(new AnnotatedMessage(clazz, method, topic));
            }
            if (method.isAnnotationPresent(OnError.class)) {
                onErrorMethods.add(new AnnotatedMethod(clazz, method));
            }
        }
        return this;
    }

    /**
     * 获取Metadata
     *
     * @return 获取metadata的结果
     */
    public Map<String, Object> getMetadata() {
        return Collections.unmodifiableMap(metadata);
    }

    /**
     * 关闭
    */
    public void close() {
        disconnect();
    }

    /**
     * 写入Raw
     *
     * @param text 文本
     */
    private void writeRaw(String text) {
        ByteBuf buf = Unpooled.copiedBuffer(text, StandardCharsets.UTF_8);
        try {
            session.write(buf);
        } finally {
 // kcp-基础 内部 retain/release
        }
    }

    /**
     * 校验连接
    */
    private void checkConnected() {
        if (session == null || !session.isActive()) {
            throw new IllegalStateException("KCP 未连接");
        }
    }

    /**
     * 解析远程
     *
     * @param url url
     * @return 解析远程的结果
     */
    private InetSocketAddress parseRemote(String url) {
 // 解析 kcp://主机:端口
        String s = url;
        if (s.startsWith("kcp://")) {
            s = s.substring(6);
        }
        int idx = s.lastIndexOf(':');
        String host = idx >= 0 ? s.substring(0, idx) : s;
        int port = idx >= 0 ? Integer.parseInt(s.substring(idx + 1)) : DEFAULT_PORT;
        return new InetSocketAddress(host, port);
    }

    /**
     * 分发无参/带参注解方法（on打开/on关闭/on错误）。
     *
     * @param methods 注解方法列表
     * @param args    方法参数（可为空）
     */
    private void dispatchAnnotatedMethods(List<AnnotatedMethod> methods, Object... args) {
        for (AnnotatedMethod entry : methods) {
            Object bean = annotatedBeans.get(entry.beanClass());
            if (bean != null) {
                safeInvoke(bean, entry.method(), args);
            }
        }
    }

    /**
     * 按主题分发 on消息 注解方法。
     *
     * @param topic   主题
     * @param payload 消息内容
     */
    private void dispatchAnnotatedPublish(String topic, String payload) {
        for (AnnotatedMessage entry : onMessageMethods) {
            if (matchTopic(entry.topic(), topic)) {
                Object bean = annotatedBeans.get(entry.beanClass());
                if (bean != null) {
                    safeInvoke(bean, entry.method(), payload);
                }
            }
        }
    }

    /**
     * 主题匹配：支持 # 多级通配、+ / * 单级通配。
     *
     * @param pattern 订阅模式
     * @param topic   实际主题
     * @return true 表示匹配
     */
    private boolean matchTopic(String pattern, String topic) {
        if ("#".equals(pattern)) {
            return true;
        }
        String[] pp = pattern.split("/");
        String[] tp = topic.split("/");
        int p = 0;
        int t = 0;
        while (p < pp.length && t < tp.length) {
            if ("#".equals(pp[p])) {
                return true;
            }
            if ("+".equals(pp[p]) || "*".equals(pp[p])) {
                p++;
                t++;
            } else if (pp[p].equals(tp[t])) {
                p++;
                t++;
            } else {
                return false;
            }
        }
        return p == pp.length && t == tp.length;
    }

    /**
     * 通知错误监听器。
     *
     * @param ex 异常
     */
    private void notifyError(Throwable ex) {
        for (Consumer<Throwable> l : errorListeners) {
            try {
                l.accept(ex);
            } catch (Exception e) {
                log.debug("[kcp] 操作失败，已忽略: {}", e.getMessage());
            }
        }
    }

    /**
     * 安全调用注解方法，异常统一走错误监听器。
     *
     * @param bean   目标实例
     * @param method 方法
     * @param args   参数
     */
    private void safeInvoke(Object bean, Method method, Object... args) {
        try {
            if (args == null || args.length == 0) {
                ReflectUtils.invoke(bean, method.getName(), method.getReturnType());
            } else {
                ReflectUtils.invoke(bean, method.getName(), method.getReturnType(), method.getParameterTypes(), args);
            }
        } catch (Exception e) {
            log.error("KCP 客户端注解方法调用异常: {}.{}", bean.getClass().getSimpleName(), method.getName(), e);
            notifyError(e);
            dispatchAnnotatedMethods(onErrorMethods, e);
        }
    }

    /**
     * 注解方法元信息。
     *
     * @param beanClass Bean 类型
     * @param method    注解方法
     * @return annotated方法的结果
     */
    private record AnnotatedMethod(Class<?> beanClass, Method method) {
    }

    /**
     * on消息 注解方法元信息。
     *
     * @param beanClass Bean 类型
     * @param method    注解方法
     * @param topic     订阅主题
     * @return annotated消息的结果
     */
    private record AnnotatedMessage(Class<?> beanClass, Method method, String topic) {
    }

    /**
     * kcp-基础 客户端 kcp监听器，把服务端消息分发到订阅者/监听器。
     * @author CH
     * @since 4.0.0
     */
    private final class OAuthKcpListener implements KcpListener {

        /**
         * on连接
        */
        @Override
        public void onConnected(Ukcp ukcp) {
 // 服务端会收到 注册:客户端标识 的第一帧作为注册请求
 // 这里仅触发连接事件，回写 注册: 让服务端把 客户端标识 绑定
            sendRegister();
            notifyConnect(clientId);
            dispatchAnnotatedMethods(onOpenMethods);
        }

        /**
         * 处理接收
        */
        @Override
        public void handleReceive(ByteBuf byteBuf, Ukcp ukcp) {
 // kcp-基础 1.6.2 读取任务 自行管理 bytebuf 引用计数，此处不可 release（双重释放会 illegal引用数量异常）
            // 服务端批量聚合 + KCP 分包：追加到跨包缓冲，按 \n 切出完整行分发，未完成行保留
            synchronized (receiveBuffer) {
                receiveBuffer.append(byteBuf.toString(StandardCharsets.UTF_8));
                String buffered = receiveBuffer.toString();
                int newline = buffered.lastIndexOf('\n');
                // 无完整行，全部保留
                if (newline < 0) {
                    return;
                }
                String complete = buffered.substring(0, newline);
                receiveBuffer.setLength(0);
                receiveBuffer.append(buffered.substring(newline + 1));
                String[] lines = complete.split("\\n");
                for (String line : lines) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty()) {
                        continue;
                    }
                    handleLine(trimmed);
                }
            }
        }

        /**
         * 处理异常
        */
        @Override
        public void handleException(Throwable ex, Ukcp ukcp) {
            log.error("KCP 客户端异常: {}", ex.getMessage(), ex);
            notifyError(ex);
            dispatchAnnotatedMethods(onErrorMethods, ex);
        }

        /**
         * 处理关闭
        */
        @Override
        public void handleClose(Ukcp ukcp) {
            notifyDisconnect(clientId);
            dispatchAnnotatedMethods(onCloseMethods);
        }

        /**
         * 发送注册
        */
        private void sendRegister() {
            try {
                Thread.sleep(50);
                writeRaw(CMD_REGISTER + clientId);
            } catch (Exception e) {
                log.warn("注册消息发送失败: {}", e.getMessage(), e);
            }
        }

        /**
         * 处理线
         *
         * @param line 线
         */
        private void handleLine(String line) {
            int colon = line.indexOf(':');
            String topic = colon > 0 ? line.substring(0, colon) : line;
            String payload = colon > 0 ? line.substring(colon + 1) : "";

 // 注册确认：注册:客户端标识
            if (topic.equals(CMD_REGISTERED) || line.startsWith(CMD_REGISTERED + ":")) {
                if (registerFuture != null) {
                    registerFuture.complete(null);
                }
                return;
            }

            // 同步请求-响应：resp/<topic>:<requestId>|<body>
            if (topic.startsWith(RESP_PREFIX)) {
                String innerTopic = topic.substring(RESP_PREFIX.length());
                int sepIdx = payload.indexOf(SEPARATOR);
                String requestId = sepIdx >= 0 ? payload.substring(0, sepIdx) : null;
                String body = sepIdx >= 0 ? payload.substring(sepIdx + 1) : payload;
                if (requestId != null) {
                    CompletableFuture<String> future = pendingRequests.remove(requestId);
                    if (future != null) {
                        future.complete(body);
                        return;
                    }
                }
 // 没有匹配的 请求标识，仍按普通消息分发
                dispatchMessage(innerTopic, body);
                return;
            }

            dispatchMessage(topic, payload);
        }

        /**
         * 分发消息
         *
         * @param topic topic
         * @param payload payload
         */
        private void dispatchMessage(String topic, String payload) {
            for (Map.Entry<String, List<BiConsumer<String, String>>> entry : topicSubscribers.entrySet()) {
                if (matchTopic(entry.getKey(), topic)) {
                    for (BiConsumer<String, String> handler : entry.getValue()) {
                        try {
                            handler.accept(topic, payload);
                        } catch (Exception e) {
                            log.error("KCP 订阅处理异常", e);
                            notifyError(e);
                        }
                    }
                }
            }
            for (BiConsumer<String, String> listener : messageListeners) {
                try {
                    listener.accept(topic, payload);
                } catch (Exception e) {
                    log.error("KCP 消息监听异常", e);
                }
            }
 // @on消息 注解分发
            dispatchAnnotatedPublish(topic, payload);
        }

        /**
         * 匹配topic
         *
         * @param pattern 模式
         * @param topic topic
         * @return 匹配topic的结果
         */
        private boolean matchTopic(String pattern, String topic) {
            if ("#".equals(pattern)) {
                return true;
            }
            String[] pp = pattern.split("/");
            String[] tp = topic.split("/");
            int p = 0;
            int t = 0;
            while (p < pp.length && t < tp.length) {
                if ("#".equals(pp[p])) {
                    return true;
                }
                if ("+".equals(pp[p]) || "*".equals(pp[p])) {
                    p++;
                    t++;
                } else if (pp[p].equals(tp[t])) {
                    p++;
                    t++;
                } else {
                    return false;
                }
            }
            return p == pp.length && t == tp.length;
        }

        /**
         * 通知连接
         *
         * @param clientId 客户端标识
         */
        private void notifyConnect(String clientId) {
            for (Consumer<String> l : connectListeners) {
                try {
                    l.accept(clientId);
                } catch (Exception e) {
                    log.debug("[kcp] 回调执行失败，已忽略: {}", e.getMessage());
                }
            }
        }

        /**
         * 通知断开
         *
         * @param clientId 客户端标识
         */
        private void notifyDisconnect(String clientId) {
            for (Consumer<String> l : disconnectListeners) {
                try {
                    l.accept(clientId);
                } catch (Exception e) {
                    log.debug("[kcp] 回调执行失败，已忽略: {}", e.getMessage());
                }
            }
        }

        /**
         * 通知记录错误
         *
         * @param ex ex
         */
        private void notifyError(Throwable ex) {
            for (Consumer<Throwable> l : errorListeners) {
                try {
                    l.accept(ex);
                } catch (Exception e) {
                    log.debug("[kcp] 回调执行失败，已忽略: {}", e.getMessage());
                }
            }
        }
    }
}
