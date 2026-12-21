package com.chua.common.support.network.sync;

import com.chua.common.support.network.client.AsyncClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * {@link SyncClient} → {@link AsyncClient} 的只读适配视图。
 *
 * <p>目的是让 sync 模块既有能力直接满足 {@link AsyncClient} 的调用方，
 * 而不必给每个 sync 实现各写一遍异步逻辑。这里<b>不另建连接与线程</b>：
 * 连接/断开委托给被适配的 {@link SyncClient}，数据帧来自它派发给
 * {@link SyncFlowListener} 的消息。</p>
 *
 * <p><b>四段回调和 sync 语义的对应</b>：sync 只有 {@code onStart}/{@code onStop} 两段，
 * 无法区分「发起」与「完成」。本适配按如下口径映射，语义保守且不撒谎：</p>
 * <ul>
 *   <li>{@code onStart}：在调用 {@link SyncClient#connect()} <b>之前</b>触发（确实是发起）；</li>
 *   <li>{@code onStarted}：在 {@code connect()} <b>返回之后</b>触发（该调用是同步阻塞的，
 *       返回即代表建连完成，因此这个时机是真实的，不是猜的）；</li>
 *   <li>{@code onClose}：调用 {@code disconnect()} 之前触发；</li>
 *   <li>{@code onClosed}：{@code disconnect()} 返回之后触发。</li>
 * </ul>
 *
 * <p>被适配的 {@link SyncClient} 自身的 {@link SyncFlowListener#onStart} / {@link SyncFlowListener#onStop}
 * 仍会在其内部原有位置触发，两者互不干扰——本视图只补「发起/完成」这两对，不复读既有回调。</p>
 *
 * @param <T> 数据帧类型
 * @author CH
 * @since 4.0.0.51
 */
final class SyncClientAsyncAdapter<T> implements AsyncClient<T> {

    /**
     * 被适配的同步客户端。
     */
    private final SyncClient delegate;

    /**
     * 本视图注册的回调（不进入 delegate，避免与既有监听器混淆）。
     */
    private final List<Runnable> startListeners = new CopyOnWriteArrayList<>();

    /**
     * 本视图的回调。
     */
    private final List<Runnable> startedListeners = new CopyOnWriteArrayList<>();

    /**
     * 本视图的回调。
     */
    private final List<Consumer<T>> eventListeners = new CopyOnWriteArrayList<>();

    /**
     * 本视图的回调。
     */
    private final List<Runnable> closeListeners = new CopyOnWriteArrayList<>();

    /**
     * 本视图的回调。
     */
    private final List<Runnable> closedListeners = new CopyOnWriteArrayList<>();

    /**
     * 本视图的回调。
     */
    private final List<Consumer<Throwable>> errorListeners = new CopyOnWriteArrayList<>();

    /**
     * 数据帧汇聚：多订阅广播 + 有界缓冲。
     */
    private final Sinks.Many<T> eventSink = Sinks.many().multicast().onBackpressureBuffer(1024);

    /**
     * 帧流单例（不 publish/refCount，避免订阅者归零断流）。
     */
    private final Flux<T> events = eventSink.asFlux();

    /**
     * 是否已关闭。
     */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * 挂到 delegate 上的桥接监听器（关闭时移除）。
     */
    private final SyncFlowListener bridge;

    /**
     * 构造适配视图，并把桥接监听器注册到 delegate。
     *
     * @param delegate 被适配的同步客户端
     */
    SyncClientAsyncAdapter(SyncClient delegate) {
        this.delegate = delegate;
        this.bridge = new SyncFlowListener() {
            @Override
            public void onMessage(String topic, Object message) {
                fireEvent((T) message);
            }

            @Override
            public void onError(String topic, Throwable cause) {
                fireError(cause);
            }
        };
        delegate.addListener(bridge);
    }

    @Override
    public Mono<Boolean> connectAsync() {
        return Mono.fromCallable(() -> {
                    fireStart();
                    delegate.connect();
                    // connect 是同步阻塞调用，返回即建连完成——这个时机是真实的
                    fireStarted();
                    return Boolean.TRUE;
                })
                .subscribeOn(Schedulers.boundedElastic())
                .doOnError(this::fireError);
    }

    @Override
    public Mono<Boolean> disconnectAsync() {
        return Mono.fromCallable(() -> {
                    fireClose();
                    delegate.disconnect();
                    fireClosed();
                    return Boolean.TRUE;
                })
                .subscribeOn(Schedulers.boundedElastic())
                .doOnError(this::fireError);
    }

    @Override
    public Flux<T> events() {
        return events;
    }

    @Override
    public AsyncClient<T> onStart(Runnable listener) {
        addQuietly(startListeners, listener);
        return this;
    }

    @Override
    public AsyncClient<T> onStarted(Runnable listener) {
        addQuietly(startedListeners, listener);
        return this;
    }

    @Override
    public AsyncClient<T> onEvent(Consumer<T> listener) {
        if (null != listener) {
            eventListeners.add(listener);
        }
        return this;
    }

    @Override
    public AsyncClient<T> onClose(Runnable listener) {
        addQuietly(closeListeners, listener);
        return this;
    }

    @Override
    public AsyncClient<T> onClosed(Runnable listener) {
        addQuietly(closedListeners, listener);
        return this;
    }

    @Override
    public AsyncClient<T> onError(Consumer<Throwable> listener) {
        if (null != listener) {
            errorListeners.add(listener);
        }
        return this;
    }

    @Override
    public boolean isConnected() {
        return delegate.isConnected();
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        fireClose();
        try {
            delegate.removeListener(bridge);
            delegate.disconnect();
        } finally {
            fireClosed();
            eventSink.tryEmitComplete();
        }
    }

    // ------------------------------------------------------------------
    // 内部派发
    // ------------------------------------------------------------------

    /**
     * 派发数据帧给回调与流。
     *
     * @param event 帧
     */
    private void fireEvent(T event) {
        if (null == event || closed.get()) {
            return;
        }
        for (Consumer<T> listener : eventListeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException ignored) {
                // 单个回调失败不得打断其余回调
            }
        }
        eventSink.tryEmitNext(event);
    }

    /**
     * 派发错误。
     *
     * @param cause 错误
     */
    private void fireError(Throwable cause) {
        if (null == cause) {
            return;
        }
        for (Consumer<Throwable> listener : errorListeners) {
            try {
                listener.accept(cause);
            } catch (RuntimeException ignored) {
                // 同上
            }
        }
    }

    /**
     * 触发 {@code onStart}。
     */
    private void fireStart() {
        runAll(startListeners);
    }

    /**
     * 触发 {@code onStarted}。
     */
    private void fireStarted() {
        runAll(startedListeners);
    }

    /**
     * 触发 {@code onClose}。
     */
    private void fireClose() {
        runAll(closeListeners);
    }

    /**
     * 触发 {@code onClosed}。
     */
    private void fireClosed() {
        runAll(closedListeners);
    }

    /**
     * 依次执行无参回调并吞掉异常。
     *
     * @param listeners 回调集合
     */
    private static void runAll(List<Runnable> listeners) {
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
                // 单个回调失败不得打断其余回调
            }
        }
    }

    /**
     * 注册无参回调。
     *
     * @param target 容器
     * @param value  回调
     */
    private static void addQuietly(List<Runnable> target, Runnable value) {
        if (null != value) {
            target.add(value);
        }
    }
}
