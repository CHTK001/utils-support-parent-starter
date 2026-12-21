package com.chua.jetty.support.webtransport;

import com.chua.common.support.network.client.Client;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * WebTransport 客户端（{@link Client} SPI 实现，别名 {@code webtransport}）。
 *
 * <p>与 {@link WebTransportServer} 对称：Java 侧负责生命周期与事件分发，
 * QUIC/HTTP3/WebTransport 帧层由随模块交付的 Rust 侧车以 `client` 模式提供。</p>
 *
 * <p>每个客户端实例对应一条 WebTransport 会话（一条双向流），消息按行（`\n`）分隔：
 * {@link #send(byte[])} 写出到该流，对端消息经 {@link WebTransportListener#onMessage} 回调。</p>
 *
 * <p>配置（系统属性 `plugin.webtransport.*`）：
 * <ul>
 *   <li>{@code sidecar} — 引擎命令（必填）</li>
 *   <li>{@code url} — 远端地址 {@code https://host:port}（必填）</li>
 *   <li>{@code insecure} — 关闭证书校验（仅开发/验收，缺省 false 用系统根证书）</li>
 *   <li>{@code bridge-port} / {@code start-timeout} — 回环桥端口与就绪超时</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("webtransport")
public class WebTransportClient implements Client {

    /**
     * 客户端模式下的会话标识（Rust 侧车固定开一条流）
     */
    private static final String SESSION_ID = "s1";

    /**
     * 会话监听器
     */
    private final List<WebTransportListener> listeners = new CopyOnWriteArrayList<>();

    /**
     * 生效配置
     */
    private WebTransportSettings settings;

    /**
     * 本地桥
     */
    private WebTransportBridge bridge;

    /**
     * 引擎进程
     */
    private WebTransportSidecar sidecar;

    /**
     * 连接标志
     */
    private volatile boolean connected;

    /**
     * 添加会话监听器（连接前后均可）。
     *
     * @param listener 监听器
     * @return 当前实例
     */
    public WebTransportClient addListener(WebTransportListener listener) {
        if (listener != null) {
            listeners.add(listener);
            WebTransportBridge current = bridge;
            if (current != null) {
                current.addListener(listener);
            }
        }
        return this;
    }

    /**
     * 移除会话监听器。
     *
     * @param listener 监听器
     * @return 当前实例
     */
    public WebTransportClient removeListener(WebTransportListener listener) {
        listeners.remove(listener);
        WebTransportBridge current = bridge;
        if (current != null) {
            current.removeListener(listener);
        }
        return this;
    }

    /**
     * 建立连接：起桥 → 拉起 `client` 模式引擎 → 等就绪。
     */
    @Override
    public WebTransportClient connect() {
        if (connected) {
            return this;
        }
        WebTransportSettings config = WebTransportSettings.from(null);
        config.validateClient();

        WebTransportBridge localBridge = new WebTransportBridge(config);
        try {
            localBridge.start();
        } catch (IOException e) {
            throw new IllegalStateException("WebTransport 客户端桥启动失败", e);
        }

        WebTransportSidecar localSidecar = new WebTransportSidecar(config, localBridge.getPort(), true);
        try {
            localSidecar.start();
        } catch (RuntimeException e) {
            localBridge.close();
            throw e;
        }

        this.settings = config;
        this.bridge = localBridge;
        this.sidecar = localSidecar;
        listeners.forEach(localBridge::addListener);
        this.connected = true;
        log.info("WebTransport 客户端已连接: {}（桥=127.0.0.1:{}）", config.getRemoteUrl(), localBridge.getPort());
        return this;
    }

    /**
     * 发送二进制消息（写出一条行消息）。
     *
     * @param payload 消息内容
     * @return 写出成功返回 true
     */
    public boolean send(byte[] payload) {
        WebTransportBridge current = bridge;
        return current != null && current.send(SESSION_ID, payload);
    }

    /**
     * 发送文本消息（UTF-8）。
     *
     * @param text 文本
     * @return 写出成功返回 true
     */
    public boolean sendText(String text) {
        return text != null && send(text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 获取会话快照。
     *
     * @return 会话列表；未连接返回空列表
     */
    public List<WebTransportSession> sessions() {
        WebTransportBridge current = bridge;
        return current == null ? List.of() : current.getSessions();
    }

    /**
     * 获取回环桥端口（排障用）。
     *
     * @return 桥端口；未连接返回 0
     */
    public int getBridgePort() {
        WebTransportBridge current = bridge;
        return current == null ? 0 : current.getPort();
    }

    /**
     * 获取生效配置。
     *
     * @return 配置；未连接返回 null
     */
    public WebTransportSettings getWebTransportSettings() {
        return settings;
    }

    /**
     * 是否已连接。
     *
     * @return 引擎与桥都就绪返回 true
     */
    @Override
    public boolean isConnected() {
        WebTransportBridge current = bridge;
        return connected && current != null && current.isOpen();
    }

    /**
     * 断开连接（与 {@link #close()} 同义）。
     */
    @Override
    public WebTransportClient disconnect() {
        close();
        return this;
    }

    /**
     * 关闭并释放资源。
     */
    @Override
    public void close() {
        connected = false;
        WebTransportSidecar localSidecar = sidecar;
        sidecar = null;
        if (localSidecar != null) {
            localSidecar.close();
        }
        WebTransportBridge localBridge = bridge;
        bridge = null;
        if (localBridge != null) {
            localBridge.close();
        }
        settings = null;
    }
}
