package com.chua.common.support.network.sync;

import com.chua.common.support.network.client.Client;

import java.util.Map;

/**
 * 同步客户端接口，基于长连接与服务端进行双向数据同步。
 * <p>
 * 客户端与服务端保持持久连接，支持主题订阅、消息发送和服务端主动推送接收。
 * </p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public interface SyncClient extends Client {

    /**
     * 连接到同步服务端。
     *
     * <p>返回类型收窄为 {@link SyncClient} 以支持链式调用；与 {@link Client#connect()}
     * 的 {@code Client} 返回值是协变关系。</p>
     *
     * @return 当前实例，支持链式调用
     */
    @Override
    SyncClient connect();

    /**
     * 断开与服务端的连接。
     *
     * <p>返回类型收窄为 {@link SyncClient}，与 {@link Client#disconnect()} 协变。</p>
     *
     * @return 当前实例，支持链式调用
     */
    @Override
    SyncClient disconnect();

    /**
     * 判断客户端是否已连接。
     *
     * @return true 表示已连接
     */
    boolean isConnected();

    /**
     * 获取客户端标识。
     *
     * @return 客户端标识
     */
    String getClientId();

    /**
     * 向指定主题发送消息。
     *
     * @param topic   主题
     * @param message 消息内容
     */
    void send(String topic, Object message);

    /**
     * 订阅指定主题的消息。
     *
     * @param topic   主题
     * @param handler 消息处理器
     */
    void subscribe(String topic, SyncMessageHandler handler);

    /**
     * 取消订阅指定主题。
     *
     * @param topic 主题
     */
    void unsubscribe(String topic);

    /**
     * 添加同步事件监听器。
     *
     * @param listener 监听器
     */
    void addListener(SyncFlowListener listener);

    /**
     * 移除同步事件监听器。
     *
     * @param listener 监听器
     */
    void removeListener(SyncFlowListener listener);

    /**
     * 把本客户端适配成 {@link com.chua.common.support.network.client.AsyncClient}。
     *
     * <p>适配口径：既有的 {@link SyncFlowListener} 通过
     * {@code AsyncClient#listener(SyncFlowListener)} 挂到返回的视图上，
     * 因此 sync 模块的监听器与 AsyncClient 的四段生命周期是<b>同一套回调</b>，
     * 不需要写两遍。语义映射：{@code onStart → onStart}、{@code onMessage → onEvent}、
     * {@code onStop → onClose}、{@code onError → onError}。</p>
     *
     * <p>默认实现返回只读视图：连接/断开委托给本客户端的 {@link #connect()} /
     * {@link #disconnect()}，事件来源是本客户端注册的监听器。实现类若已有原生异步能力
     * 可直接覆写以获得更精准的 {@code onStarted}/{@code onClosed} 时机。</p>
     *
     * @param <T> 数据帧类型
     * @return AsyncClient 视图，永不为 null
     */
    @SuppressWarnings("unchecked")
    default <T> com.chua.common.support.network.client.AsyncClient<T> asAsync() {
        return new SyncClientAsyncAdapter<>(this);
    }

    /**
     * 获取客户端元数据。
     *
     * @return 元数据映射
     */
    Map<String, Object> getMetadata();

    /**
     * 关闭并释放底层资源。
     */
    @Override
    void close();
}
