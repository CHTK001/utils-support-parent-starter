package com.chua.common.support.network.com;

import com.chua.common.support.network.client.Client;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 串口客户端门户（Client 角色）：浏览器/宿主持久侧经此连代理或本地服务收发字节与控制。
 *
 * <p>异步面（reactor，内部处理）：</p>
 * <ul>
 *   <li>{@link #connect()} 返回 {@link Mono}，订阅即发起连接，传输关闭以 error
 *       或 complete 信号表达（建链失败走 error，不伪造成功）；</li>
 *   <li>{@link #dataFlux()} 是原始字节流（每帧一块，服务端 state/signals 等
 *       控制帧不进此流）；</li>
 *   <li>回调面（{@link ConnectorListener} / {@link DataListener}）与 reactor 面
 *       同源同序：回调由同一分发口触发，reactor 订阅者收同一批帧；</li>
 *   <li>{@link #switchPort(String)} 发切换控制帧，不重连 WS（权威切换在
 *       Agent/ComServer 侧，见契约）。</li>
 * </ul>
 *
 * <p>状态语义与 JS {@code ComClient} 一致：WS 建链只标记传输就绪，
 * 串口真实状态只认服务端 {@code c:"state"} 帧。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public final class ComClient implements Client {

    /**
     * 连接地址（ws://host:port/client?...）。
     */
    private final String url;

    /**
     * 连接回调集合。
     */
    private final java.util.List<ConnectorListener> connectorListeners = new CopyOnWriteArrayList<>();

    /**
     * 数据回调集合。
     */
    private final java.util.List<DataListener> dataListeners = new CopyOnWriteArrayList<>();

    /**
     * 原始字节流（多订阅者广播）。
     */
    private final Sinks.Many<byte[]> dataSink = Sinks.many().multicast().onBackpressureBuffer();

    /**
     * 连接生命周期流（true=建链成功后关闭）。
     */
    private final Sinks.One<Boolean> connectSink = Sinks.one();

    /**
     * 当前 socket（null 表示未连）。
     */
    private final AtomicReference<WebSocket> socketRef = new AtomicReference<>();

    /**
     * 是否已手动关闭（区分自动重连与主动断开）。
     */
    private final AtomicBoolean manuallyClosed = new AtomicBoolean(false);

    /**
     * 是否已在重连调度中（防重复调度）。
     */
    private final AtomicBoolean reconnectScheduled = new AtomicBoolean(false);

    /**
     * 重连尝试计数（建链成功清零）。
     */
    private final AtomicInteger reconnectAttempt = new AtomicInteger(0);

    /**
     * 自动重连退避基数（毫秒）。
     */
    private volatile long reconnectBaseMs = 1000L;

    /**
     * 自动重连退避上限（毫秒）。
     */
    private volatile long reconnectMaxMs = 30_000L;

    /**
     * 重连调度器（守护）。
     */
    private final ScheduledExecutorService reconnectScheduler;

    /**
     * 分片拼装缓冲（JDK Listener 线程写，分发线程读，加锁保护）。
     */
    private final Object assemblyLock = new Object();

    /**
     * 文本拼装缓冲。
     */
    private final StringBuilder textBuf = new StringBuilder();

    /**
     * 二进制拼装缓冲。
     */
    private final java.io.ByteArrayOutputStream binBuf = new java.io.ByteArrayOutputStream();

    /**
     * 构造客户端（不自动连接，订阅 {@link #connect()} 或调用 {@link #connect()} 后再订阅）。
     *
     * @param url 连接地址
     */
    public ComClient(String url) {
        this(url, defaultScheduler());
    }

    /**
     * 构造客户端（可注入重连调度器，测试用）。
     *
     * @param url       连接地址
     * @param scheduler 重连调度器（为 null 时新建守护调度器）
     */
    ComClient(String url, ScheduledExecutorService scheduler) {
        this.url = url;
        this.reconnectScheduler = scheduler == null ? defaultScheduler() : scheduler;
    }

    /**
     * 默认重连调度器（守护单线程）。
     *
     * @return 调度器
     */
    private static ScheduledExecutorService defaultScheduler() {
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "com-client-reconnect");
            thread.setDaemon(true);
            return thread;
        };
        return new ScheduledThreadPoolExecutor(1, factory);
    }

    // ------------------------------------------------------------------ 回调注册

    /**
     * 注册连接监听器。
     *
     * @param listener 监听器
     * @return 取消订阅句柄
     */
    public Disposable addConnectorListener(ConnectorListener listener) {
        if (listener == null) {
            return () -> { };
        }
        connectorListeners.add(listener);
        return () -> connectorListeners.remove(listener);
    }

    /**
     * 注册数据监听器。
     *
     * @param listener 监听器
     * @return 取消订阅句柄
     */
    public Disposable addDataListener(DataListener listener) {
        if (listener == null) {
            return () -> { };
        }
        dataListeners.add(listener);
        return () -> dataListeners.remove(listener);
    }

    // ------------------------------------------------------------------ reactor 面

    /**
     * 原始字节流（服务端二进制帧，一帧一块；订阅后收后续帧，不回放历史）。
     *
     * @return 字节流
     */
    public Flux<byte[]> dataFlux() {
        return dataSink.asFlux();
    }

    /**
     * 连接 Mono：首次订阅发起连接；建链成功 complete(true)，失败 error。
     *
     * <p>注：仅表达传输建链，不代表串口已开（见类注释）。</p>
     *
     * @return 连接 Mono
     */
    public Mono<Boolean> connect() {
        return Mono.defer(() -> {
            if (socketRef.get() != null) {
                return Mono.just(true);
            }
            return Mono.fromCallable(() -> {
                        startConnectOnce(null);
                        return Boolean.TRUE;
                    })
                    .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic())
                    .thenMany(connectSink.asMono())
                    .next()
                    .defaultIfEmpty(true);
        });
    }

    /**
     * 发起一次连接（命令式触发；已连则直接返回 true）。</p>
     *
     * <p>供不想用 reactor 订阅的调用方：链路结果同时经 {@link ConnectorListener}
     * 与 {@link #connectSink} 两个面表达。</p>
     *
     * @return 已连或已发起返回 true
     */
    public boolean connectNow() {
        if (socketRef.get() != null) {
            return true;
        }
        startConnectOnce(null);
        return true;
    }

    /**
     * 发送原始字节（异步；未连时 error）。
     *
     * @param data 字节
     * @return 完成 Mono
     */
    public Mono<Void> send(byte[] data) {
        return Mono.fromRunnable(() -> sendOrThrow(data));
    }

    /**
     * 发送文本控制帧（异步；未连时 error）。
     *
     * @param json 控制 JSON
     * @return 完成 Mono
     */
    public Mono<Void> sendText(String json) {
        return Mono.fromRunnable(() -> {
            WebSocket socket = requireOpen();
            socket.sendText(json, true).join();
        });
    }

    /**
     * 设置自动重连退避参数（默认 1s 起、30s 封顶、指数退避）。
     *
     * @param baseMs 基数毫秒
     * @param maxMs  上限毫秒
     * @return 本客户端
     */
    public ComClient reconnectBackoff(long baseMs, long maxMs) {
        if (baseMs > 0) {
            this.reconnectBaseMs = baseMs;
        }
        if (maxMs > 0) {
            this.reconnectMaxMs = maxMs;
        }
        return this;
    }

    // ------------------------------------------------------------------ 控制面

    /**
     * 发送原始字节（命令式；未连抛 {@link IllegalStateException}）。
     *
     * @param data 字节
     */
    public void sendOrThrow(byte[] data) {
        WebSocket socket = requireOpen();
        socket.sendBinary(ByteBuffer.wrap(data == null ? new byte[0] : data), true).join();
    }

    /**
     * 信号线（DTR/RTS 缺省不动）。
     *
     * @param dtr DTR（null 不动）
     * @param rts RTS（null 不动）
     */
    public void setSignals(Boolean dtr, Boolean rts) {
        StringBuilder json = new StringBuilder("{\"c\":\"signals\"");
        if (dtr != null) {
            json.append(",\"dtr\":").append(dtr ? "true" : "false");
        }
        if (rts != null) {
            json.append(",\"rts\":").append(rts ? "true" : "false");
        }
        json.append('}');
        sendOrThrowText(json.toString());
    }

    /**
     * 发送 BREAK。
     *
     * @param ms 保持毫秒
     */
    public void sendBreak(long ms) {
        sendOrThrowText("{\"c\":\"break\",\"ms\":" + (ms <= 0 ? 250 : ms) + "}");
    }

    /**
     * 重开串口（保留连接，服务端重新打开当前设备）。
     */
    public void reopen() {
        sendOrThrowText("{\"c\":\"reopen\"}");
    }

    /**
     * 交还串口（关串口保连接，供烧录器接管）。
     */
    public void release() {
        sendOrThrowText("{\"c\":\"release\"}");
    }

    /**
     * 切换串口设备（保留 WS 连接，服务端关旧开新）。
     *
     * @param device 新设备名（如 COM5 / /dev/ttyUSB0）
     */
    public void switchPort(String device) {
        if (device == null || device.isBlank()) {
            throw new IllegalArgumentException("switchPort: device 不能为空");
        }
        sendOrThrowText("{\"c\":\"switchPort\",\"device\":\""
                + ComProxyFrames.escape(device.trim()) + "\"}");
    }

    /**
     * 设置串口参数（服务端关口重开并回读 params 帧；任一字段为 -1 表示保持现值）。
     *
     * @param baudRate    波特率（&lt;=0 不改）
     * @param dataBits    数据位 5..8（&lt;=0 不改）
     * @param stopBits    停止位 0/1/2（负数不改）
     * @param parity      校验位 0..4（负数不改）
     * @param flowControl 流控掩码（负数不改）
     */
    public void setParams(int baudRate, int dataBits, int stopBits, int parity, int flowControl) {
        StringBuilder json = new StringBuilder("{\"c\":\"setParams\"");
        if (baudRate > 0) {
            json.append(",\"baud\":").append(baudRate);
        }
        if (dataBits > 0) {
            json.append(",\"dataBits\":").append(dataBits);
        }
        if (stopBits >= 0) {
            json.append(",\"stopBits\":").append(stopBits);
        }
        if (parity >= 0) {
            json.append(",\"parity\":").append(parity);
        }
        if (flowControl >= 0) {
            json.append(",\"flowControl\":").append(flowControl);
        }
        json.append('}');
        sendOrThrowText(json.toString());
    }

    /**
     * 请求真实端口清单（服务端回 ports 帧；只读 Client 亦可调用）。
     */
    public void listPorts() {
        sendOrThrowText("{\"c\":\"listPorts\"}");
    }

    /**
     * 审批裁决。
     *
     * @param id       代理改写序号
     * @param decision once/session/deny
     */
    public void approve(long id, String decision) {
        sendOrThrowText("{\"c\":\"approve\",\"id\":" + id
                + ",\"decision\":\"" + ComProxyFrames.escape(decision == null ? "deny" : decision)
                + "\"}");
    }

    /**
     * 窗口尺寸（服务端只记日志，不改变串口）。
     *
     * @param cols 列
     * @param rows 行
     */
    public void resize(int cols, int rows) {
        sendOrThrowText("{\"c\":\"resize\",\"cols\":" + cols + ",\"rows\":" + rows + "}");
    }

    /**
     * 是否已建链。
     *
     * @return 打开返回 true
     */
    public boolean isOpen() {
        WebSocket socket = socketRef.get();
        return socket != null && !socket.isInputClosed() && !socket.isOutputClosed();
    }

    /**
     * 主动关闭（不再自动重连）。
     */
    @Override
    public void close() {
        manuallyClosed.set(true);
        WebSocket socket = socketRef.getAndSet(null);
        if (socket != null) {
            try {
                socket.sendClose(WebSocket.NORMAL_CLOSURE, "client closing");
            } catch (Exception ignored) {
                // 关闭失败不重试，底层连接回收负责兜底
            }
        }
        dataSink.tryEmitComplete();
        connectSink.tryEmitValue(true);
        reconnectScheduler.shutdownNow();
    }

    // ------------------------------------------------------------------ 内部实现

    /**
     * 取已打开 socket，未连抛错。
     *
     * @return socket
     */
    private WebSocket requireOpen() {
        WebSocket socket = socketRef.get();
        if (socket == null || socket.isInputClosed() || socket.isOutputClosed()) {
            throw new IllegalStateException("serial socket is not open");
        }
        return socket;
    }

    /**
     * 发送文本（命令式）。
     *
     * @param json 控制 JSON
     */
    private void sendOrThrowText(String json) {
        requireOpen().sendText(json, true).join();
    }

    /**
     * 发起一次连接尝试；成功触发连接回调，失败触发失败回调并调度重连。
     *
     * @param preserved 未使用（保留签名扩展位）
     */
    private void startConnectOnce(Void preserved) {
        if (manuallyClosed.get()) {
            return;
        }
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        try {
            WebSocket socket = client.newWebSocketBuilder()
                    .buildAsync(URI.create(url), new DispatchListener())
                    .join();
            socketRef.set(socket);
            reconnectAttempt.set(0);
            for (ConnectorListener listener : connectorListeners) {
                safeConnector(listener::onConnected);
            }
            connectSink.tryEmitValue(true);
        } catch (Exception e) {
            Throwable cause = unwrap(e);
            for (ConnectorListener listener : connectorListeners) {
                safeConnector(() -> listener.onConnectFailed(cause));
            }
            connectSink.tryEmitError(cause);
            scheduleReconnect(cause);
        }
    }

    /**
     * 调度一次自动重连（退避指数增长）。
     *
     * @param lastError 最近失败
     */
    private void scheduleReconnect(Throwable lastError) {
        if (manuallyClosed.get() || !reconnectScheduled.compareAndSet(false, true)) {
            return;
        }
        int attempt = reconnectAttempt.incrementAndGet();
        long delay = Math.min(reconnectBaseMs << Math.min(attempt - 1, 5), reconnectMaxMs);
        for (ConnectorListener listener : connectorListeners) {
            safeConnector(() -> listener.onReconnecting(attempt, delay, lastError));
        }
        try {
            reconnectScheduler.schedule(() -> {
                reconnectScheduled.set(false);
                if (!manuallyClosed.get()) {
                    startConnectOnce(null);
                }
            }, delay, TimeUnit.MILLISECONDS);
        } catch (Exception rejected) {
            reconnectScheduled.set(false);
        }
    }

    /**
     * 解包 CompletionException 等包装异常。</p>
     *
     * @param error 异常
     * @return 根因（无包装时原异常）
     */
    private static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while ((current instanceof java.util.concurrent.CompletionException
                || current instanceof java.util.concurrent.ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    /**
     * 安全触发单个连接回调（单监听器抛错不影响其他监听器与分发）。</p>
     *
     * @param action 回调动作
     */
    private void safeConnector(Runnable action) {
        try {
            action.run();
        } catch (Throwable ignored) {
            // 单监听器异常隔离
        }
    }

    /**
     * 安全触发单个数据回调。</p>
     */
    private void safeData(java.util.function.Consumer<DataListener> action) {
        for (DataListener listener : dataListeners) {
            try {
                action.accept(listener);
            } catch (Throwable ignored) {
                // 单监听器异常隔离
            }
        }
    }

    /**
     * 内部分发监听器：分片重组 -> 回调面 + reactor 面同源分发。</p>
     */
    private final class DispatchListener implements WebSocket.Listener {

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            String completed = null;
            synchronized (assemblyLock) {
                textBuf.append(data);
                if (last) {
                    completed = textBuf.toString();
                    textBuf.setLength(0);
                }
            }
            if (completed != null) {
                dispatchText(completed);
            }
            return WebSocket.Listener.super.onText(webSocket, data, last);
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            byte[] completed = null;
            synchronized (assemblyLock) {
                byte[] chunk = new byte[data.remaining()];
                data.get(chunk);
                binBuf.write(chunk, 0, chunk.length);
                if (last) {
                    completed = binBuf.toByteArray();
                    binBuf.reset();
                }
            }
            if (completed != null) {
                dispatchBinary(completed);
            }
            return WebSocket.Listener.super.onBinary(webSocket, data, last);
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            // 按需批量开窗：一次请求一批，dispatchBinary 后续帧再补窗，避免单帧 request(1) 停滞
            webSocket.request(64);
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            handleClosed(statusCode, reason);
            return WebSocket.Listener.super.onClose(webSocket, statusCode, reason);
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            handleClosed(1006, error == null ? "websocket error" : error.getMessage());
        }
    }

    /**
     * 分发文本控制帧到回调面（state/signals/error/log/approval/approved/control）。</p>
     *
     * @param text 完整文本帧
     */
    private void dispatchText(String text) {
        String c = ComProxyFrames.readString(text, "c");
        if (c == null) {
            return;
        }
        switch (c) {
            case "state" -> {
                String state = ComProxyFrames.readString(text, "state");
                String error = ComProxyFrames.readString(text, "error");
                safeData(listener -> listener.onState(state, error, text));
            }
            case "signals" -> safeData(listener -> listener.onSignals(text));
            case "error" -> safeData(listener -> listener.onError(
                    ComProxyFrames.readString(text, "code"),
                    ComProxyFrames.readString(text, "msg"), text));
            case "log" -> safeData(listener -> listener.onLog(text));
            case "approval" -> safeData(listener -> listener.onApproval(text));
            case "approved" -> safeData(listener -> listener.onApproved(text));
            case "control" -> safeData(listener -> listener.onControl(
                    ComProxyFrames.readBoolean(text, "controller", false), text));
            case "params" -> safeData(listener -> listener.onParams(text));
            case "ports" -> safeData(listener -> listener.onPorts(text));
            default -> {
                // 未知控制帧仍进数据面字节流兜底，避免静默丢弃
                dispatchBinary(text.getBytes(StandardCharsets.UTF_8));
            }
        }
    }

    /**
     * 分发二进制帧到回调面与 reactor 字节流。</p>
     *
     * @param data 字节副本（回调与流共享同一数组，订阅方不得改写）
     */
    private void dispatchBinary(byte[] data) {
        byte[] copy = data.clone();
        safeData(listener -> listener.onData(copy));
        dataSink.tryEmitNext(copy);
        WebSocket socket = socketRef.get();
        if (socket != null && !socket.isInputClosed()) {
            try {
                socket.request(1);
            } catch (RuntimeException ignored) {
                // 窗口耗尽由对端停推，补窗失败在关闭时收口
            }
        }
    }

    /**
     * 连接关闭收口：回调断开、清 socket、非主动关闭时调度重连。</p>
     *
     * @param code   关闭码
     * @param reason 原因
     */
    private void handleClosed(int code, String reason) {
        socketRef.compareAndSet(socketRef.get(), null);
        if (manuallyClosed.get()) {
            return;
        }
        for (ConnectorListener listener : connectorListeners) {
            safeConnector(() -> listener.onDisconnected(code, reason));
        }
        scheduleReconnect(new IOException("websocket closed (" + code + ")"));
    }
}
