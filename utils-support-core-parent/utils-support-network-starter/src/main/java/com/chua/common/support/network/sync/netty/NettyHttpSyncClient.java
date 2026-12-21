package com.chua.common.support.network.sync.netty;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.sync.SyncFlowListener;
import com.chua.common.support.network.sync.SyncMessageHandler;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于 Netty 的 HTTP 同步客户端实现。
 *
 * @author CH
 * @since 4.0.0.42
 */
public class NettyHttpSyncClient implements com.chua.common.support.network.sync.SyncClient {

    /**
     * 客户端标识
    */
    private final String clientId = UUID.randomUUID().toString();
    /**
     * 服务器URL
    */
    private final String serverUrl;
    /**
     * HTTP客户端
    */
    private final HttpClient httpClient;
    /**
     * 连接
    */
    private volatile boolean connected;
    /**
     * subscriptions
    */
    private final Map<String, SyncMessageHandler> subscriptions = new ConcurrentHashMap<>();
    /**
     * 监听器
    */
    private final java.util.List<SyncFlowListener> listeners = Wraps.list();
    /**
     * 拉手线程
    */
    private Thread pullThread;

    /**
     * 创建 nettyhttp同步客户端 实例
     * @param serverUrl 服务端url
     */
    public NettyHttpSyncClient(String serverUrl) {
        this.serverUrl = serverUrl.endsWith("/") ? serverUrl.substring(0, serverUrl.length() - 1) : serverUrl;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    /**
     * 连接
    */
    @Override
    public NettyHttpSyncClient connect() {
        if (connected) {
            return this;
        }
        connected = true;
        startPull();
        notifyListeners(SyncFlowListener::onStart);
        return this;
    }

    /**
     * 断开
    */
    @Override
    public NettyHttpSyncClient disconnect() {
        if (!connected) {
            return this;
        }
        connected = false;
        stopPull();
        subscriptions.clear();
        notifyListeners(SyncFlowListener::onStop);
        return this;
    }

    /**
     * 是否连接
    */
    @Override
    public boolean isConnected() {
        return connected;
    }

    /**
     * 获取客户端标识
    */
    @Override
    public String getClientId() {
        return clientId;
    }

    /**
     * 发送
    */
    @Override
    public void send(String topic, Object message) {
        if (!connected) {
            throw new IllegalStateException("客户端未连接");
        }
        try {
            // 服务端按 topic / message 两个表单参数解析；原来把 topic 当参数名，
            // 拼出的是 "up=from-client" 这种谁也解析不了的 body，send() 静默失败。
            String body = "topic=" + java.net.URLEncoder.encode(topic, "UTF-8")
                    + "&message=" + java.net.URLEncoder.encode(message.toString(), "UTF-8");
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(serverUrl + "/api/sync/send"))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("同步服务端拒绝上行消息: " + response.statusCode());
            }
        } catch (Exception e) {
            throw new RuntimeException("发送消息失败", e);
        }
    }

    /**
     * 订阅
    */
    @Override
    public void subscribe(String topic, SyncMessageHandler handler) {
        subscriptions.put(topic, handler);
    }

    /**
     * 取消订阅
    */
    @Override
    public void unsubscribe(String topic) {
        subscriptions.remove(topic);
    }

    /**
     * 添加监听器
    */
    @Override
    public void addListener(SyncFlowListener listener) {
        listeners.add(listener);
    }

    /**
     * 移除监听器
    */
    @Override
    public void removeListener(SyncFlowListener listener) {
        listeners.remove(listener);
    }

    /**
     * 获取Metadata
    */
    @Override
    public Map<String, Object> getMetadata() {
        return Map.of("clientId", clientId, "serverUrl", serverUrl, "protocol", "http");
    }

    /**
     * 关闭
    */
    @Override
    public void close() {
        disconnect();
    }

    /**
     * 开始拉取
    */
    private void startPull() {
// 守护/后台线程：有独立生命周期，不适合交给通用执行器
        pullThread = new Thread(() -> {
            while (connected) {
                try {
                    pullMessages();
                } catch (Exception e) {
                    if (connected) {
                        notifyListeners(l -> l.onError("pull", e));
                    }
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }, "http-sync-pull-" + clientId);
        pullThread.setDaemon(true);
        pullThread.start();
    }

    /**
     * 停止拉取
    */
    private void stopPull() {
        if (pullThread != null) {
            pullThread.interrupt();
            pullThread = null;
        }
    }

    /**
     * 拉取消息
     * @return 返回值
     * @throws Exception 异常
    */
    private void pullMessages() throws Exception {
        if (subscriptions.isEmpty()) {
            Thread.sleep(500);
            return;
        }
        var topics = new StringBuilder();
        for (String topic : subscriptions.keySet()) {
            if (topics.length() > 0) {
                topics.append(",");
            }
            topics.append(topic);
        }
        String url = serverUrl + "/api/sync/pull?clientId=" + java.net.URLEncoder.encode(clientId, "UTF-8")
                + "&topics=" + java.net.URLEncoder.encode(topics.toString(), "UTF-8")
                + "&timeout=30";
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .GET()
                .timeout(Duration.ofSeconds(35))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 200 && response.body() != null && !response.body().isEmpty()) {
            String[] parts = response.body().split(":", 2);
            if (parts.length == 2) {
                String topic = parts[0];
                String message = parts[1];
                SyncMessageHandler handler = subscriptions.get(topic);
                if (handler != null) {
                    handler.handle(topic, message);
                }
            }
        }
    }

    /**
     * 通知监听器
     *
     * @param action 动作
     */
    private void notifyListeners(java.util.function.Consumer<SyncFlowListener> action) {
        for (SyncFlowListener listener : listeners) {
            try {
                action.accept(listener);
            } catch (Exception e) {
                // ignore
            }
        }
    }
}
