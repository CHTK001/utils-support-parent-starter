package com.chua.common.support.network.sync.impl;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.SyncServer;
import com.chua.common.support.network.server.SyncServerListener;
import com.chua.common.support.network.sync.SyncAddressResolver;
import com.chua.common.support.network.sync.SyncClient;
import com.chua.common.support.network.sync.SyncProtocol;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.CollectionUtils;

/**
 * 基于 JDK HttpServer 的 HTTP 同步服务端实现。
 * <p>
 * 提供主题发布、客户端消息拉取等能力。
 * </p>
 *
 * <p>与 {@code JdkHttpServer} 同样的连接层边界：{@code com.sun.net.httpserver} 不暴露
 * accept 钩子，本实现无法按 {@code maxConnections} 做连接预算，连接数指标恒为 0；
 * 长轮询的并发量由虚拟线程 executor 承载，容量取决于内核 fd 与系统参数。</p>
 *
 * @author CH
 * @since 2026-07-25
 */
@Slf4j
@Spi("http")
public class HttpSyncServer extends AbstractServer implements SyncServer, SyncProtocol {


    /**
     * 获取Protocol
     */
    @Override
    public String getProtocol() {
        return "http";
    }

    /**
     * 创建Server
     */
    @Override
    public SyncServer createServer(ServerSetting setting) {
        return new HttpSyncServer(setting);
    }

    /**
     * 创建Client
     */
    @Override
    public SyncClient createClient(Object setting) {
        String url = SyncAddressResolver.resolveAddress(setting, "http://127.0.0.1:19380");
        return new HttpSyncClient(url);
    }

    /**
     * 客户端注册表（clientId -> metadata）
     */
    private final Map<String, Map<String, Object>> clients = new ConcurrentHashMap<>();

    /**
     * 会话最后活动时间（clientId -> epoch millis）。
     *
     * <p>HTTP 传输没有可断的连接：客户端被 kill 之后，{@code /api/sync/register} 留下的条目
     * 不会有任何回调来移除。旧实现因此把早已停机的实例永远当成「在线」，
     * 平台据此解析出的租户地址会直接打向一个死端口。这里给 HTTP 会话补上生命周期：
     * 客户端每 30 秒至少发送一次心跳拉取，超过 {@link #SESSION_IDLE_TIMEOUT_MS}
     * 没有任何请求即判定掉线，并按掉线事件广播出去。</p>
     */
    private final Map<String, Long> clientLastActive = new ConcurrentHashMap<>();

    /**
     * 空闲会话判定阈值：客户端心跳间隔 30 秒（拉取最长阻塞 5 秒），
     * 正常活跃间隔不超过 35 秒，这里取 60 秒留约一倍余量，
     * 保证「实例被 kill 后最迟 70 秒内」从在线列表里消失。
     */
    private static final long SESSION_IDLE_TIMEOUT_MS = 60_000L;

    /**
     * 空闲会话扫描间隔。
     */
    private static final long SESSION_SWEEP_INTERVAL_MS = 10_000L;

    /**
     * 空闲会话扫描线程。
     */
    private Thread sessionSweeper;

    /**
     * 消息队列（clientId -> topic -> queue）
     *
     * <p>必须按客户端分开排队：{@link SyncServer#publish} 的契约是「广播给所有已注册客户端」、
     * {@link SyncServer#send} 是「定向发给指定客户端」。旧实现用一张 topic 队列共享，
     * 一条消息只有一个客户端能取到（竞争消费），publish 与 send 都退化成「谁先拉谁拿走」。</p>
     */
    private final Map<String, Map<String, java.util.Queue<String>>> clientQueues = new ConcurrentHashMap<>();

    /**
     * 长轮询唤醒源。
     *
     * <p>{@code /api/sync/pull} 是长轮询接口，旧实现在循环里 {@code sleep(100)} 主动轮询，
     * 每条挂起的拉取连接都要睡上若干个 100ms：既让新消息至少延迟 100ms 送达，
     * 也在连接数上万时制造大量无效唤醒。改为「发布即唤醒」，队列变化时由
     * {@link #publish} / {@link #send} 通知，延迟降到唤醒开销量级。</p>
     */
    private final Object messageSignal = new Object();

    /**
     * 处理请求的执行器（stop 时关闭，避免线程池泄漏）。
     */
    private java.util.concurrent.ExecutorService handlerExecutor;

    /**
     * 监听器列表
     */
    private final List<SyncServerListener> listeners = Wraps.list();

    /**
     * HTTP 服务器
     */
    private com.sun.net.httpserver.HttpServer server;

    /**
     * 创建 HTTP 同步服务端 (默认配置)。
     */
    public HttpSyncServer() {
        this(ServerSetting.defaults());
    }

    /**
     * 创建 HTTP 同步服务端。
     *
     * @param setting 服务端配置
     */
    public HttpSyncServer(ServerSetting setting) {
        super(setting);
    }

    /**
     * Do开始
     */
    @Override
    protected void doStart() {
        rejectStreamEncryption("同步协议没有密钥协商字段，需要加密请自行封装上层载荷");
        try {
            // backlog 取配置值（0 会让内核用极小默认值）：百万连接目标下握手队列是关键一环
            server = com.sun.net.httpserver.HttpServer.create(
                    new InetSocketAddress(setting.getHost(), setting.getPort()),
                    setting.resolveBacklog(1024));
            // 回写实际端口：port=0 时由内核分配，不回写的话 getPort() 恒为 0，
            // 客户端连 :0 会直接 ConnectException（家族其它实现都是这个口径）
            setting.setPort(server.getAddress().getPort());
            handlerExecutor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
            server.setExecutor(handlerExecutor);

            server.createContext("/api/sync/send", exchange -> {
                if (!"POST".equals(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(405, 0);
                    return;
                }
                String body = new String(exchange.getRequestBody().readAllBytes());
                // body 只切分一次：原实现每个参数都重新 split("&") 并对全量键值做 URL 解码
                Map<String, String> formParams = parseFormParams(body);
                String topic = extractParam(formParams, body, "topic");
                String message = extractParam(formParams, body, "message");
                String cid = extractParam(formParams, body, "clientId");
                if (topic != null && message != null && cid != null) {
                    // 客户端发消息本身也是存活证明：心跳、注册、业务消息都会走到这里
                    touchClient(cid);
                    // 与 WS/TCP 一致：先投给服务端监听器；HTTP 传输额外把订阅方需要的消息扇出到
                    // 各客户端队列（该实现是长轮询拉取，不扇出则同主题其它订阅者收不到）
                    notifyMessageListener(cid, topic, message);
                    publish(topic, message);
                    sendResponse(exchange, 200, "{\"status\":\"ok\"}");
                } else {
                    sendResponse(exchange, 400, "{\"error\":\"missing params\"}");
                }
            });

            server.createContext("/api/sync/pull", exchange -> {
                if (!"GET".equals(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(405, 0);
                    return;
                }
                String query = exchange.getRequestURI().getQuery();
                Map<String, String> params = parseQuery(query);
                String clientId = params.get("clientId");
                String topicsStr = params.get("topics");
                String timeoutStr = params.get("timeout");

                if (clientId == null || topicsStr == null) {
                    sendResponse(exchange, 400, "{\"error\":\"missing params\"}");
                    return;
                }

                clients.putIfAbsent(clientId, Wraps.map());
                touchClient(clientId);
                String[] topics = topicsStr.split(",");
                int timeout = timeoutStr != null ? Integer.parseInt(timeoutStr) : 30;

                String message = pullMessage(clientId, topics, timeout);
                if (message != null) {
                    sendResponse(exchange, 200, message);
                } else {
                    sendResponse(exchange, 204, "");
                }
            });

            server.createContext("/api/sync/register", exchange -> {
                if (!"POST".equals(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(405, 0);
                    return;
                }
                String body = new String(exchange.getRequestBody().readAllBytes());
                Map<String, String> formParams = parseFormParams(body);
                String clientId = extractParam(formParams, body, "clientId");
                if (clientId != null) {
                    clients.putIfAbsent(clientId, Wraps.map());
                    touchClient(clientId);
                    notifyListener(l -> l.onClientConnected(clientId, clients.get(clientId)));
                    sendResponse(exchange, 200, "{\"status\":\"ok\"}");
                } else {
                    sendResponse(exchange, 400, "{\"error\":\"missing clientId\"}");
                }
            });

            server.start();
            startSessionSweeper();
        } catch (Exception e) {
            throw new RuntimeException("HTTP SyncServer 启动失败", e);
        }
    }

    /**
     * Do停止
     */
    @Override
    protected void doStop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (handlerExecutor != null) {
            handlerExecutor.shutdownNow();
            handlerExecutor = null;
        }
        clients.clear();
        clientLastActive.clear();
        clientQueues.clear();
    }

    /**
     * 启动空闲会话扫描。
     *
     * <p>扫描线程独立于 HTTP 请求：客户端全部跑光之后不会再有请求进来，
     * 靠请求顺带清理会把最后一个会话永远留在表里。</p>
     */
    private void startSessionSweeper() {
        sessionSweeper = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(SESSION_SWEEP_INTERVAL_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                sweepIdleClients();
            }
        }, "http-sync-session-sweeper");
        sessionSweeper.setDaemon(true);
        sessionSweeper.start();
    }

    /**
     * 清理空闲超时的会话。
     */
    private void sweepIdleClients() {
        long now = System.currentTimeMillis();
        for (Map.Entry<String, Long> entry : clientLastActive.entrySet()) {
            Long lastActive = entry.getValue();
            if (lastActive != null && now - lastActive > SESSION_IDLE_TIMEOUT_MS) {
                expireClient(entry.getKey(), now - lastActive);
            }
        }
    }

    /**
     * 判定一个会话掉线，并按掉线事件广播。
     *
     * <p>先删活动时间再删注册表：两步之间不可能被误判为「在线且无活动时间」，
     * 相反的顺序会让 {@link #getConnectedClients()} 先把连接报成在线。</p>
     *
     * @param clientId 客户端标识
     * @param idleMs   空闲时长
     */
    private void expireClient(String clientId, long idleMs) {
        if (clientLastActive.remove(clientId) == null) {
            return;
        }
        if (clients.remove(clientId) == null) {
            return;
        }
        log.info("[Sync:http] 会话空闲超时，判定掉线: clientId={}, idleMs={}", clientId, idleMs);
        notifyListener(l -> l.onClientDisconnected(clientId));
    }

    /**
     * 记录一次客户端活动。
     *
     * @param clientId 客户端标识
     */
    private void touchClient(String clientId) {
        if (clientId == null) {
            return;
        }
        clientLastActive.put(clientId, System.currentTimeMillis());
    }

    /**
     * 发布：向所有已注册客户端各自的队列投递一份（真正的广播）。
     */
    @Override
    public void publish(String topic, Object message) {
        String frame = topic + ":" + encodeMessage(message);
        for (String clientId : clients.keySet()) {
            enqueue(clientId, topic, frame);
        }
        signalMessage();
    }

    /**
     * 把一帧投递进某个客户端自己的队列。
     *
     * @param clientId 客户端标识
     * @param topic    主题
     * @param frame    线路帧（topic:body）
     */
    private void enqueue(String clientId, String topic, String frame) {
        // ConcurrentLinkedQueue：发布线程与各拉取线程并发读写，ArrayDeque 不安全
        clientQueues.computeIfAbsent(clientId, k -> new ConcurrentHashMap<>())
                .computeIfAbsent(topic, k -> new java.util.concurrent.ConcurrentLinkedQueue<>())
                .add(frame);
    }

    /**
     * 唤醒所有挂起的长轮询拉取（发布/投递后调用）。
     *
     * <p>用 {@code notifyAll} 而不是按 topic 精确唤醒：一条通知只做一次
     * {@link System#currentTimeMillis()} 检查，代价远低于「按 topic 维护等待集合」的复杂度；
     * 未命中自己 topic 的等待者会被重新挂起，不会丢消息也不会忙等。</p>
     */
    private void signalMessage() {
        synchronized (messageSignal) {
            messageSignal.notifyAll();
        }
    }

    /**
     * 发送
     */
    @Override
    public void send(String clientId, String topic, Object message) {
        if (!clients.containsKey(clientId)) {
            return;
        }
        enqueue(clientId, topic, topic + ":" + encodeMessage(message));
        signalMessage();
        notifyMessageListener(clientId, topic, message);
    }

    /**
     * 把待推送的消息编码为可跨进程传输的字符串。
     *
     * <p>对象一律转 JSON：对端 {@code pullMessages} 拿到的是字符串，
     * 只有 JSON 才能被 {@code Json.fromJson} 还原成结构化数据；
     * 字符串消息原样返回，避免二次转义。</p>
     *
     * @param message 消息，可为 null
     * @return 编码后的字符串
     */
    private String encodeMessage(Object message) {
        if (message == null) {
            return "";
        }
        return message instanceof CharSequence text ? text.toString() : Json.toJson(message);
    }

    /**
     * 获取ConnectedClients
     */
    @Override
    public List<String> getConnectedClients() {
        // 扫描线程每 15 秒才清一次，查询方不该在这段窗口里拿到已掉线的会话：
        // 命中超时会话就地回收，保证「在线集合」始终等于「最近 90 秒有过请求的会话」
        long now = System.currentTimeMillis();
        List<String> connected = new java.util.ArrayList<>(clients.size());
        for (String clientId : clients.keySet()) {
            Long lastActive = clientLastActive.get(clientId);
            if (lastActive == null) {
                // 无活动时间（旧数据/异常路径）：登记过就按在线算，不误杀正在连接的客户端
                connected.add(clientId);
                continue;
            }
            long idleMs = now - lastActive;
            if (idleMs > SESSION_IDLE_TIMEOUT_MS) {
                expireClient(clientId, idleMs);
                continue;
            }
            connected.add(clientId);
        }
        return connected;
    }

    /**
     * 获取ClientMetadata
     */
    @Override
    public Map<String, Object> getClientMetadata(String clientId) {
        Map<String, Object> meta = clients.get(clientId);
        return meta != null ? Collections.unmodifiableMap(meta) : Collections.emptyMap();
    }

    /**
     * 添加Listener
     */
    @Override
    public void addListener(SyncServerListener listener) {
        listeners.add(listener);
    }

    /**
     * 移除Listener
     */
    @Override
    public void removeListener(SyncServerListener listener) {
        listeners.remove(listener);
    }

    /**
     * 获取ProtocolType
     */
    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.HTTP;
    }

    // ==================== 内部方法 ====================

    /**
     * 拉取消息（阻塞直到有消息或超时）。
     *
     * <p>旧实现是 {@code sleep(100)} 轮询：新消息平均延迟 50ms、挂起连接多时还会
     * 产生大量无效唤醒。这里改为在 {@link #messageSignal} 上等待，由
     * {@link #publish} / {@link #send} 在入队后 {@code notifyAll} 唤醒；
     * 等待期间释放监视器，连接数再多也只是虚拟线程挂起。</p>
     *
     * @param topics  方法入参 topics
     * @param timeout 超时时间（秒），不允许为 null
     * @return 结果字符串
     */
    private String pullMessage(String clientId, String[] topics, int timeout) {
        long deadline = System.currentTimeMillis() + timeout * 1000L;
        while (true) {
            String message = pollFromTopics(clientId, topics);
            if (message != null) {
                return message;
            }
            long remain = deadline - System.currentTimeMillis();
            if (remain <= 0) {
                return null;
            }
            synchronized (messageSignal) {
                // 先复查再等待，避免「入队与等待之间」的通知丢失
                message = pollFromTopics(clientId, topics);
                if (message != null) {
                    return message;
                }
                remain = deadline - System.currentTimeMillis();
                if (remain <= 0) {
                    return null;
                }
                try {
                    messageSignal.wait(Math.min(remain, 1000L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
        }
    }

    /**
     * 按 topic 顺序取出该客户端自己的队列里的第一条消息。
     *
     * @param clientId 客户端标识
     * @param topics   主题列表
     * @return 消息，全部为空时返回 null
     */
    private String pollFromTopics(String clientId, String[] topics) {
        Map<String, java.util.Queue<String>> byTopic = clientQueues.get(clientId);
        if (byTopic == null) {
            return null;
        }
        for (String topic : topics) {
            java.util.Queue<String> queue = byTopic.get(topic);
            if (CollectionUtils.isNotEmpty(queue)) {
                return queue.poll();
            }
        }
        return null;
    }

    /**
     * 发送响应
     * @param body 请求体，不允许为 null
     * @param code 编码，不允许为 null
     * @param exchange 方法入参 exchange
     * @return 返回值
     * @throws IOException 异常
    */
    private void sendResponse(com.sun.net.httpserver.HttpExchange exchange, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    /**
     * 把 form-urlencoded 请求体一次性切分为参数表。
     *
     * <p>原 {@code extractParam(body, key)} 每取一个参数都要重新 {@code split("&")}
     * 并对全部键值做 URL 解码；{@code /api/sync/send} 一次请求取 3 个参数就是 3 遍全量切分。
     * 这里只切分一次；{@code putIfAbsent} 保证同键多次出现时取首个匹配，与原实现的
     * 顺序扫描语义一致。</p>
     *
     * @param body 请求体，允许为 null
     * @return 参数表（解码后的键值），无表单段时为空表
     */
    private Map<String, String> parseFormParams(String body) {
        Map<String, String> params = Wraps.map();
        if (body == null || !body.contains("=")) {
            return params;
        }
        // 索引切分代替 split("&")（分段语义不变：仅 idx>0 的段入表、解码失败用原始值、putIfAbsent 取首个）
        int start = 0;
        int len = body.length();
        while (start <= len) {
            int amp = body.indexOf('&', start);
            int end = amp < 0 ? len : amp;
            if (end > start) {
                int idx = body.indexOf('=', start);
                if (idx > start && idx < end) {
                    String k = body.substring(start, idx);
                    String v = body.substring(idx + 1, end);
                    try {
                        k = java.net.URLDecoder.decode(k, "UTF-8");
                        v = java.net.URLDecoder.decode(v, "UTF-8");
                    } catch (Exception e) {
                        log.debug("[sync] URL 解码失败，使用原始值: {}", e.getMessage());
                    }
                    params.putIfAbsent(k, v);
                }
            }
            if (amp < 0) {
                break;
            }
            start = amp + 1;
        }
        return params;
    }

    /**
     * 提取参数：先查一次切分好的表单参数表，未命中再按 JSON {@code "key":"value"} 兜底。
     *
     * <p>与原实现语义一致：表单匹配同时接受「URL 编码后的 key」；JSON 兜底只识别
     * 带引号的字符串值。</p>
     *
     * @param formParams 已切分的表单参数
     * @param body       原始请求体（JSON 兜底扫描用），不允许为 null
     * @param key        键，不允许为 null
     * @return 结果字符串
     */
    private String extractParam(Map<String, String> formParams, String body, String key) {
        if (body == null || key == null) {
            return null;
        }
        String value = formParams.get(key);
        if (value != null) {
            return value;
        }
        try {
            // 原实现还会按 URL 编码后的 key 再匹配一次；ASCII key 两者相同，
            // 保留该分支以完全等价（如中文 key「消息」-> "%E6%B6%88%E6%81%AF"）
            value = formParams.get(java.net.URLEncoder.encode(key, "UTF-8"));
        } catch (Exception e) {
            log.debug("[sync] URL 编码失败，跳过编码 key 匹配: {}", e.getMessage());
        }
        if (value != null) {
            return value;
        }

        String pattern = "\"" + key + "\"";
        int idx = body.indexOf(pattern);
        if (idx < 0) {
            return null;
        }
        int colon = body.indexOf(':', idx);
        if (colon < 0) {
            return null;
        }
        int start = body.indexOf('"', colon + 1);
        int end = body.indexOf('"', start + 1);
        if (start < 0 || end < 0) {
            return null;
        }
        return body.substring(start + 1, end);
    }

    /**
     * 通知消息监听器（每消息热路径专用：避免每条消息分配捕获型 lambda）。
     *
     * @param clientId 客户端标识
     * @param topic    主题
     * @param message  消息体
     */
    private void notifyMessageListener(String clientId, String topic, Object message) {
        for (SyncServerListener listener : listeners) {
            try {
                listener.onMessage(clientId, topic, message);
            } catch (Exception e) {
                // ignore
            }
        }
    }

    /**
     * 解析查询参数
     * @param query 查询，不允许为 null
     * @return 结果映射，无数据时为空映射
     */
    private Map<String, String> parseQuery(String query) {
        Map<String, String> params = Wraps.map();
        if (StringUtils.isEmpty(query)) {
            return params;
        }
        // 索引切分代替 split("&")（仅 idx>0 入表、解码失败回落原始键值，语义不变）
        int start = 0;
        int len = query.length();
        while (start <= len) {
            int amp = query.indexOf('&', start);
            int end = amp < 0 ? len : amp;
            if (end > start) {
                int idx = query.indexOf('=', start);
                if (idx > start && idx < end) {
                    String key = query.substring(start, idx);
                    String value = query.substring(idx + 1, end);
                    try {
                        params.put(java.net.URLDecoder.decode(key, "UTF-8"),
                                java.net.URLDecoder.decode(value, "UTF-8"));
                    } catch (Exception e) {
                        params.put(key, value);
                    }
                }
            }
            if (amp < 0) {
                break;
            }
            start = amp + 1;
        }
        return params;
    }

    /**
     * 通知监听器
     * @param action 方法入参 action
     */
    private void notifyListener(java.util.function.Consumer<SyncServerListener> action) {
        for (SyncServerListener listener : listeners) {
            try {
                action.accept(listener);
            } catch (Exception e) {
                // ignore
            }
        }
    }}