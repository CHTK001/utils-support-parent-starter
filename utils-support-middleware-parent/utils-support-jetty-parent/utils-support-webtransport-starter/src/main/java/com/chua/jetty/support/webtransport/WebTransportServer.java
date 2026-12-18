package com.chua.jetty.support.webtransport;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * WebTransport 服务端（{@code Server} SPI 实现，别名 {@code webtransport}）。
 *
 * <p>职责边界：
 * <ul>
 *   <li>本类负责生命周期、会话表、监听器分发与「引擎进程 + 本地桥」的编排；</li>
 *   <li>QUIC/HTTP/3/WebTransport 帧层由侧车引擎提供（Jetty 12.1 不支持 WT，见模块 README §6）；</li>
 *   <li>业务鉴权、Origin 白名单的具体判定由引擎侧执行（{@code WT_ORIGINS} 透传）。</li>
 * </ul>
 *
 * <p>与其它 {@code Server} 实现的差异：WebTransport 是**会话/流/数据报**模型，不是请求→响应模型，
 * 因此本实现不复用 {@code handleRequest(ServerRequest, ServerResponse)} 那条链路，
 * 只复用 {@link AbstractServer} 的生命周期、过滤器/对象上下文与指标容器。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("webtransport")
public class WebTransportServer extends AbstractServer {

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
     * 构造服务端。
     *
     * @param setting 服务器通用配置（host/port 参与监听地址与默认 UDP 端口）
     */
    public WebTransportServer(ServerSetting setting) {
        super(setting);
    }

    /**
     * 获取协议类型。
     *
     * <p>WebTransport 承载在 HTTP/3 之上，协议族归 {@link ProtocolType#HTTP}；
     * 协议名通过 {@link #getProtocol()} 单独覆写为 {@code webtransport}，避免与普通 HTTP 服务混淆。</p>
     *
     * @return {@link ProtocolType#HTTP}
     */
    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.HTTP;
    }

    /**
     * 获取协议名（小写）。
     *
     * @return 固定返回 {@code webtransport}
     */
    @Override
    public String getProtocol() {
        return "webtransport";
    }

    /**
     * 添加会话监听器（启动前后均可）。
     *
     * @param listener 监听器
     * @return 当前实例
     */
    public WebTransportServer addListener(WebTransportListener listener) {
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
    public WebTransportServer removeListener(WebTransportListener listener) {
        listeners.remove(listener);
        WebTransportBridge current = bridge;
        if (current != null) {
            current.removeListener(listener);
        }
        return this;
    }

    /**
     * 获取当前会话快照。
     *
     * @return 会话列表；未启动返回空列表
     */
    public List<WebTransportSession> getSessions() {
        WebTransportBridge current = bridge;
        return current == null ? List.of() : current.getSessions();
    }

    /**
     * 向指定会话发送消息。
     *
     * @param sessionId 会话标识
     * @param payload   消息内容
     * @return 写出成功返回 true
     */
    public boolean send(String sessionId, byte[] payload) {
        WebTransportBridge current = bridge;
        return current != null && current.send(sessionId, payload);
    }

    /**
     * 广播消息到全部在线会话。
     *
     * @param payload 消息内容
     * @return 成功写出的会话数
     */
    public int broadcast(byte[] payload) {
        WebTransportBridge current = bridge;
        if (current == null || payload == null) {
            return 0;
        }
        int delivered = 0;
        for (WebTransportSession session : current.getSessions()) {
            if (current.send(session.getId(), payload)) {
                delivered++;
            }
        }
        return delivered;
    }

    /**
     * 获取本地桥端口（排障用）。
     *
     * @return 桥端口；未启动返回 0
     */
    public int getBridgePort() {
        WebTransportBridge current = bridge;
        return current == null ? 0 : current.getPort();
    }

    /**
     * 获取生效配置快照。
     *
     * @return 配置；未启动返回 null
     */
    public WebTransportSettings getWebTransportSettings() {
        return settings;
    }

    /**
     * 启动：先开本地桥，再拉起引擎并等待就绪。
     */
    @Override
    protected void doStart() {
        WebTransportSettings config = WebTransportSettings.from(setting);
        config.validate();

        WebTransportBridge localBridge = new WebTransportBridge(config);
        try {
            localBridge.start();
        } catch (IOException e) {
            throw new IllegalStateException("WebTransport 本地桥启动失败", e);
        }

        WebTransportSidecar localSidecar = new WebTransportSidecar(config, localBridge.getPort());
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
        if (setting != null) {
            setting.setPort(localSidecar.getListenPort());
        }
        log.info("WebTransport 已启动: udp://{}:{}，桥=127.0.0.1:{}", config.getHost(),
                localSidecar.getListenPort(), localBridge.getPort());
    }

    /**
     * 停止：先停引擎，再关桥。
     */
    @Override
    protected void doStop() {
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
