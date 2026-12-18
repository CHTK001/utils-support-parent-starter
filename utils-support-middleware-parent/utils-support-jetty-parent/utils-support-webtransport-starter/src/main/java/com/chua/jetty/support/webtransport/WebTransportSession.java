package com.chua.jetty.support.webtransport;

import java.nio.charset.StandardCharsets;

/**
 * WebTransport 会话句柄。
 *
 * <p>一个会话对应一次 HTTP/3 extended CONNECT 建立的双向会话语义：服务端可向其推送消息、
 * 也可在收到对端消息/关闭事件时回调 {@link WebTransportListener}。</p>
 *
 * <p>线程安全：{@link #send(byte[])} 与 {@link #close()} 可从任意线程调用；
 * 关闭后再次发送由桥接层静默丢弃。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class WebTransportSession {

    /**
     * 会话标识（由引擎分配，进程内唯一）
     */
    private final String id;

    /**
     * 对端描述（地址或引擎侧生成的标识）
     */
    private final String peer;

    /**
     * 会话建立时的 Origin
     */
    private final String origin;

    /**
     * 所属桥
     */
    private final WebTransportBridge bridge;

    /**
     * 会话是否仍打开
     */
    private volatile boolean open = true;

    /**
     * 构造会话。
     *
     * @param id     会话标识
     * @param peer   对端描述
     * @param origin 会话 Origin
     * @param bridge 所属桥
     */
    WebTransportSession(String id, String peer, String origin, WebTransportBridge bridge) {
        this.id = id;
        this.peer = peer;
        this.origin = origin;
        this.bridge = bridge;
    }

    /**
     * 获取会话标识。
     *
     * @return 会话标识
     */
    public String getId() {
        return id;
    }

    /**
     * 获取对端描述。
     *
     * @return 对端描述
     */
    public String getPeer() {
        return peer;
    }

    /**
     * 获取会话 Origin。
     *
     * @return Origin；引擎未提供时为空串
     */
    public String getOrigin() {
        return origin;
    }

    /**
     * 会话是否仍打开。
     *
     * @return 未关闭返回 true
     */
    public boolean isOpen() {
        return open && bridge.isOpen();
    }

    /**
     * 发送二进制消息。
     *
     * @param payload 消息内容
     * @return 实际发送返回 true；会话已关闭或桥未就绪返回 false
     */
    public boolean send(byte[] payload) {
        if (!isOpen()) {
            return false;
        }
        return bridge.send(id, payload);
    }

    /**
     * 发送文本消息（UTF-8）。
     *
     * @param text 文本
     * @return 实际发送返回 true
     */
    public boolean sendText(String text) {
        return text != null && send(text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 主动关闭会话。
     *
     * @param code   关闭码（引擎侧透传，0 表示正常关闭）
     * @param reason 关闭原因
     */
    public void close(int code, String reason) {
        open = false;
        bridge.closeSession(id, code, reason);
    }

    /**
     * 由桥在收到引擎关闭事件时调用。
     */
    void markClosed() {
        open = false;
    }

    /**
     * 转为可读字符串。
     *
     * @return 字符串表示
     */
    @Override
    public String toString() {
        return "WebTransportSession{" + id + ", peer=" + peer + ", origin=" + origin + ", open=" + open + '}';
    }
}
