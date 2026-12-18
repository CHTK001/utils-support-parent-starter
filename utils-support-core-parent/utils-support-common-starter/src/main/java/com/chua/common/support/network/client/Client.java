package com.chua.common.support.network.client;

/**
 * 客户端顶层接口，协议无关，与服务端 {@link com.chua.common.support.network.server.Server} 成对。
 * <p>定义所有协议客户端共享的生命周期：连接、断开、可用性判断与资源释放。
 * 具体协议的收发能力（HTTP 请求、DNS 查询、KCP 主题消息等）由实现类自行追加，
 * 不在本接口上堆「人人都有但绝大多数用不上」的方法。</p>
 *
 * <p>连接语义按实现取舍：socket 类客户端（KCP/TCP 等）覆盖 {@link #connect()} /
 * {@link #disconnect()} / {@link #isConnected()}；无连接语义的实现（HTTP 连接池、
 * 单次查询的解析客户端）保持默认实现即可，默认值表示「创建后即可用、无握手阶段」。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface Client extends AutoCloseable {

    /**
     * 建立连接。
     * <p>无连接语义的实现保持默认空实现。</p>
     */
    default void connect() {
    }

    /**
     * 断开连接。
     * <p>缺省委托 {@link #close()}；实现需要区分「断开但可重连」与「释放资源」时可覆盖。</p>
     */
    default void disconnect() {
        close();
    }

    /**
     * 判断客户端当前是否可用。
     * <p>默认 true 表示「创建即可用」；有握手的实现必须覆盖为真实连接状态，
     * 不能靠默认值冒充已连接。</p>
     *
     * @return true 表示客户端可继续发起调用
     */
    default boolean isConnected() {
        return true;
    }

    /**
     * 关闭并释放底层资源。
     */
    @Override
    void close();
}
