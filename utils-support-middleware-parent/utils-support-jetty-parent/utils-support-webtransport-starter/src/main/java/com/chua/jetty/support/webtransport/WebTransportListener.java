package com.chua.jetty.support.webtransport;

/**
 * WebTransport 会话事件监听器。
 *
 * <p>所有回调都在桥接层的读线程上执行：实现方负责把耗时逻辑切走，
 * 不要在回调里做阻塞 IO，否则会拖慢同进程内其它会话的收发。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface WebTransportListener {

    /**
     * 会话建立。
     *
     * @param session 会话句柄
     */
    default void onOpen(WebTransportSession session) {
    }

    /**
     * 收到消息。
     *
     * @param session 会话句柄
     * @param payload 原始字节
     */
    default void onMessage(WebTransportSession session, byte[] payload) {
    }

    /**
     * 会话关闭。
     *
     * @param session 会话句柄
     * @param code    关闭码
     * @param reason  关闭原因
     */
    default void onClose(WebTransportSession session, int code, String reason) {
    }
}
