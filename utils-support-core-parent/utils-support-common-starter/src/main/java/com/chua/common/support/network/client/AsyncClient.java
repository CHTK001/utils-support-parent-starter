package com.chua.common.support.network.client;

import com.chua.common.support.network.sync.SyncFlowListener;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.function.Consumer;

/**
 * 异步客户端二级契约：在 {@link Client} 的生命周期之上追加 Reactor 异步与事件回调。
 *
 * <p>{@link Client} 只回答「连上 / 断开 / 可用 / 关闭」四件事，是同步的、blocking 的最小集合；
 * 本接口补上三样它刻意不做的能力，供需要流式与事件驱动的协议客户端选用：</p>
 * <ol>
 *   <li><b>异步连接</b>：{@link #connectAsync()} / {@link #disconnectAsync()} 返回 {@link Mono}，
 *       不阻塞调用线程；</li>
 *   <li><b>事件回调</b>：{@link #onStart} / {@link #onStarted} / {@link #onClose} / {@link #onClosed}
 *       四段生命周期 + {@link #onEvent} 业务数据帧，语义区分「发起」与「已完成」；</li>
 *   <li><b>数据流</b>：{@link #events()} 把 {@link #onEvent} 收到的帧同时暴露成 {@link Flux}，
 *       便于 {@code flatMap}/{@code buffer}/{@code window} 这类流式组合。</li>
 * </ol>
 *
 * <h2>为什么不直接改 {@link Client}</h2>
 * <p>{@link Client} 已被 19 个协议客户端实现，其中 {@code NtpClient}（一问一答、无长连接）、
 * {@code NlipClient}（单次 HTTP 往返）根本没有「事件流」语义。把 Reactor 与四段回调塞进
 * {@link Client} 会逼它们全部给出无意义实现，也会让只想同步调用的调用方被迫接触 Reactor。
 * 因此这里做成<b>并列的二级接口</b>：需要流式的客户端才实现它。</p>
 *
 * <h2>与既有 {@link SyncFlowListener} 的关系</h2>
 * <p>本接口的回调签名刻意与 {@link SyncFlowListener} 对齐，并提供
 * {@link #listener(SyncFlowListener)} 把它适配成 {@link AsyncClient.Listener}，
 * 因此 sync 模块既有的监听器无需改动即可挂到任何 {@code AsyncClient} 上。
 * 语义映射：{@code onStart → onStart}、{@code onMessage → onEvent}、
 * {@code onStop → onClose}、{@code onError → onError}。</p>
 *
 * <h2>四段生命周期的区分</h2>
 * <pre>
 *   connect()    → onStart（开始建连）  → onStarted（建连完成，可收发）
 *   disconnect() → onClose（开始关闭）  → onClosed （已关闭，资源已释放）
 * </pre>
 * <p>之所以拆成四段而不是两段：建连/关闭都可能耗时（握手、排空、等服务端确认），
 * 调用方常需要在「已发起」时改 UI、在「已完成」时才认为状态生效。只给一个回调的话，
 * 这两件事无法区分，容易在握手未完成时就被当成已连接。</p>
 *
 * <h2>线程约定</h2>
 * <p>所有回调在客户端自有调度线程触发，<b>禁止阻塞</b>；需要耗时处理请自行
 * {@code subscribeOn} 或投入业务线程池，否则会拖慢该客户端的事件派发。</p>
 *
 * <h2>用法</h2>
 * <pre>{@code
 * try (AsyncClient<byte[]> client = MyAsyncClient.create(setting)) {
 *     client.onStart(() -> log.info("建连中"))
 *           .onStarted(() -> log.info("已连接"))
 *           .onEvent(frame -> handle(frame))
 *           .onClose(() -> log.info("关闭中"))
 *           .onClosed(() -> log.info("已关闭"));
 *
 *     client.connectAsync().block(Duration.ofSeconds(5));
 *
 *     // 数据帧也可以当流用
 *     client.events()
 *           .filter(f -> f.length > 0)
 *           .bufferTimeout(100, Duration.ofMillis(200))
 *           .subscribe(this::flush);
 * }
 * }</pre>
 *
 * @param <T> 业务数据帧类型
 * @author CH
 * @since 4.0.0.51
 */
public interface AsyncClient<T> extends Client {

    /**
     * 异步建立连接：订阅即发起，成功时 {@code onNext(true)} 并 {@code onComplete()}。
     *
     * <p>建连成功后必须触发 {@link #onStarted}（{@link #onStart} 在发起时已触发）。</p>
     *
     * @return 连接结果；失败时 {@code onError} 携带原因
     */
    Mono<Boolean> connectAsync();

    /**
     * 异步断开连接。
     *
     * <p>发起时触发 {@link #onClose}，完成后触发 {@link #onClosed}。</p>
     *
     * @return 断开结果
     */
    Mono<Boolean> disconnectAsync();

    /**
     * 订阅业务数据帧。
     *
     * <p>与 {@link #onEvent} 是同一份数据的两条通道：{@code onEvent} 推给回调，
     * {@link Flux} 供流式组合。实现应把两者都从同一处派发，避免顺序不一致。</p>
     *
     * @return 数据帧流，永不为 null；未连接时订阅会等待后续帧
     */
    Flux<T> events();

    /**
     * 连接发起时回调（开始建连 / 开始重连）。
     *
     * @param listener 回调，null 时忽略
     * @return 当前实例，支持链式注册
     */
    AsyncClient<T> onStart(Runnable listener);

    /**
     * 连接建立完成时回调（可收发数据）。
     *
     * @param listener 回调，null 时忽略
     * @return 当前实例，支持链式注册
     */
    AsyncClient<T> onStarted(Runnable listener);

    /**
     * 收到业务数据帧时回调。
     *
     * @param listener 回调，null 时忽略
     * @return 当前实例，支持链式注册
     */
    AsyncClient<T> onEvent(Consumer<T> listener);

    /**
     * 关闭发起时回调（开始断开 / 开始排空）。
     *
     * @param listener 回调，null 时忽略
     * @return 当前实例，支持链式注册
     */
    AsyncClient<T> onClose(Runnable listener);

    /**
     * 关闭完成时回调（资源已释放）。
     *
     * @param listener 回调，null 时忽略
     * @return 当前实例，支持链式注册
     */
    AsyncClient<T> onClosed(Runnable listener);

    /**
     * 发生错误时回调。
     *
     * @param listener 回调，null 时忽略
     * @return 当前实例，支持链式注册
     */
    default AsyncClient<T> onError(Consumer<Throwable> listener) {
        return this;
    }

    /**
     * 注册一个完整监听器（一次挂上全部回调）。
     *
     * @param listener 监听器，null 时忽略
     * @return 当前实例，支持链式注册
     */
    default AsyncClient<T> listener(Listener<T> listener) {
        if (null == listener) {
            return this;
        }
        onStart(listener::onStart);
        onStarted(listener::onStarted);
        onEvent(listener::onEvent);
        onClose(listener::onClose);
        onClosed(listener::onClosed);
        onError(listener::onError);
        return this;
    }

    /**
     * 把既有的 {@link SyncFlowListener} 适配成本接口的监听器。
     *
     * <p>映射关系：{@code onStart → onStart}、{@code onMessage → onEvent}、
     * {@code onStop → onClose}、{@code onError(topic, cause) → onError(cause)}。
     * sync 模块的既有监听器因此无需改一行就能挂到这里。</p>
     *
     * @param delegate 既有的同步流程监听器，null 时返回空监听器
     * @param <T>      数据帧类型
     * @return 适配后的监听器
     */
    static <T> Listener<T> listener(SyncFlowListener delegate) {
        return new SyncFlowListenerAdapter<>(delegate);
    }

    /**
     * 完整监听器：一次挂上全部回调（各回调默认空实现，只覆写关心的即可）。
     *
     * @param <T> 数据帧类型
     */
    interface Listener<T> {

        /**
         * 连接发起。
         */
        default void onStart() {
        }

        /**
         * 连接建立完成。
         */
        default void onStarted() {
        }

        /**
         * 收到数据帧。
         *
         * @param event 数据帧
         */
        default void onEvent(T event) {
        }

        /**
         * 关闭发起。
         */
        default void onClose() {
        }

        /**
         * 关闭完成。
         */
        default void onClosed() {
        }

        /**
         * 发生错误。
         *
         * @param cause 错误原因
         */
        default void onError(Throwable cause) {
        }
    }

    /**
     * {@link SyncFlowListener} → {@link Listener} 的适配器。
     *
     * <p>只为兼容既有实现而存在；新代码应直接用 {@link Listener}。</p>
     *
     * @param <T> 数据帧类型
     */
    final class SyncFlowListenerAdapter<T> implements Listener<T> {

        /**
         * 被适配的既有监听器。
         */
        private final SyncFlowListener delegate;

        /**
         * 构造适配器。
         *
         * @param delegate 既有监听器，可为 null
         */
        SyncFlowListenerAdapter(SyncFlowListener delegate) {
            this.delegate = delegate;
        }

        @Override
        public void onStart() {
            if (null != delegate) {
                delegate.onStart();
            }
        }

        @Override
        public void onEvent(T event) {
            if (null != delegate) {
                delegate.onMessage(null, event);
            }
        }

        @Override
        public void onClose() {
            if (null != delegate) {
                delegate.onStop();
            }
        }

        @Override
        public void onError(Throwable cause) {
            if (null != delegate) {
                delegate.onError(null, cause);
            }
        }
    }

    /**
     * 便捷工具：把一次性订阅转成可释放句柄。
     *
     * <p>用于「先订阅、后关闭」的场景，避免忘记 dispose 导致回调持续触发。</p>
     *
     * @param disposable 订阅句柄，可为 null
     * @return 可关闭句柄；入参为 null 时返回空句柄
     */
    static AutoCloseable closeable(Disposable disposable) {
        return () -> {
            if (null != disposable && !disposable.isDisposed()) {
                disposable.dispose();
            }
        };
    }
}
