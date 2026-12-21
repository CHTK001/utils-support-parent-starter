package com.chua.common.support.network.client;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 异步客户端抽象基类：把 {@link AsyncClient} 的四段生命周期、数据帧派发与
 * {@link Flux} 暴露统一实现好，子类只写「怎么连」与「怎么断」。
 *
 * <h2>子类需要实现什么</h2>
 * <ul>
 *   <li>{@link #doConnect()}：真正的建连动作（允许阻塞，会被调度到 {@code boundedElastic}）；</li>
 *   <li>{@link #doDisconnect()}：真正的断连动作；</li>
 *   <li>{@link #isConnected()}：真实连接状态（{@link Client} 的默认值恒 true 会冒充已连接，
 *       子类必须覆盖）。</li>
 * </ul>
 * <p>收到数据时调用 {@link #emit(Object)}，帧会同时推给 {@code onEvent} 回调与
 * {@link #events()} 流。</p>
 *
 * <h2>为什么用 {@code Sinks.many().multicast()}</h2>
 * <p>{@code multicast().onBackpressureBuffer(n)} 让多个订阅者共享同一份帧（每个订阅者都拿到全部帧），
 * 且无人消费时有界积压、不会无限增长；{@code Flux.create} 是单播语义，第二个订阅者会挤掉第一个，
 * 不适配「回调 + 流」双通道。</p>
 *
 * <h2>生命周期顺序</h2>
 * <pre>
 *   connect()    → onStart   → doConnect()    → onStarted
 *   disconnect() → onClose   → doDisconnect() → onClosed
 *   close()      → onClose   → doDisconnect() → onClosed → 结束帧流
 * </pre>
 * <p>{@link #close()} 幂等；重复调用不再触发任何回调。</p>
 *
 * <h2>线程约定</h2>
 * <p>所有回调在触发它的线程上同步执行（连接/断开走 {@code boundedElastic}，{@link #emit}
 * 走调用方线程）。回调里<b>禁止阻塞</b>：耗时处理请自行转到业务线程池，否则会拖慢事件派发。</p>
 *
 * @param <T> 数据帧类型
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public abstract class AbstractAsyncClient<T> implements AsyncClient<T> {

    /**
     * 数据帧缓冲上限：无人订阅时的积压上限。
     */
    private static final int EVENT_BUFFER = 1024;

    /**
     * {@code onStart} 回调。
     */
    private final List<Runnable> startListeners = new CopyOnWriteArrayList<>();

    /**
     * {@code onStarted} 回调。
     */
    private final List<Runnable> startedListeners = new CopyOnWriteArrayList<>();

    /**
     * {@code onEvent} 回调。
     */
    private final List<Consumer<T>> eventListeners = new CopyOnWriteArrayList<>();

    /**
     * {@code onClose} 回调。
     */
    private final List<Runnable> closeListeners = new CopyOnWriteArrayList<>();

    /**
     * {@code onClosed} 回调。
     */
    private final List<Runnable> closedListeners = new CopyOnWriteArrayList<>();

    /**
     * {@code onError} 回调。
     */
    private final List<Consumer<Throwable>> errorListeners = new CopyOnWriteArrayList<>();

    /**
     * 数据帧汇聚点：多订阅广播 + 有界缓冲。
     */
    private final Sinks.Many<T> eventSink = Sinks.many().multicast().onBackpressureBuffer(EVENT_BUFFER);

    /**
     * 帧流单例：直接取 {@code asFlux()}，不 publish/refCount（那会在订阅者归零时断流）。
     */
    private final Flux<T> events = eventSink.asFlux();

    /**
     * 是否已关闭，保证关闭回调只触发一次。
     */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * 在途连接数，用于重复调用判重（>0 表示有连接正在进行）。
     */
    private final AtomicInteger connecting = new AtomicInteger();

    /**
     * 在途断开数。
     */
    private final AtomicInteger disconnecting = new AtomicInteger();

    // ------------------------------------------------------------------
    // 子类扩展点
    // ------------------------------------------------------------------

    /**
     * 执行真正的建连动作。
     *
     * <p>在 {@code boundedElastic} 线程上执行，允许阻塞（握手、等响应）。
     * 抛异常即视为失败，会转成 {@code onError} 与 {@code Mono.onError}。</p>
     */
    protected abstract void doConnect();

    /**
     * 执行真正的断连动作。
     *
     * <p>在 {@code boundedElastic} 线程上执行；抛异常只记日志，不阻断关闭流程。</p>
     */
    protected abstract void doDisconnect();

    // ------------------------------------------------------------------
    // 异步连接
    // ------------------------------------------------------------------

    /**
     * {@inheritDoc}
     *
     * <p>已在连接中或已连接时不重复发起，直接返回 {@code Mono.just(true)}。</p>
     */
    @Override
    public Mono<Boolean> connectAsync() {
        return Mono.defer(() -> {
            if (closed.get()) {
                return Mono.error(new IllegalStateException("客户端已关闭，不能再次连接"));
            }
            if (isConnected()) {
                return Mono.just(Boolean.TRUE);
            }
            if (connecting.get() > 0) {
                // 已有连接在途：不重复发起，按成功返回（由在途任务负责真实结果）
                return Mono.just(Boolean.TRUE);
            }
            return Mono.fromCallable(() -> {
                        connecting.incrementAndGet();
                        try {
                            fireStart();
                            doConnect();
                            fireStarted();
                            return Boolean.TRUE;
                        } finally {
                            connecting.decrementAndGet();
                        }
                    })
                    .subscribeOn(Schedulers.boundedElastic())
                    .doOnError(this::fireError);
        });
    }

    /**
     * {@inheritDoc}
     *
     * <p>未连接时直接返回 true（幂等）。</p>
     */
    @Override
    public Mono<Boolean> disconnectAsync() {
        return Mono.defer(() -> {
            if (!isConnected()) {
                return Mono.just(Boolean.TRUE);
            }
            if (disconnecting.get() > 0) {
                return Mono.just(Boolean.TRUE);
            }
            return Mono.fromCallable(() -> {
                        disconnecting.incrementAndGet();
                        try {
                            fireClose();
                            try {
                                doDisconnect();
                            } catch (RuntimeException e) {
                                log.warn("{} 断开时出错（已忽略，继续收口）: {}",
                                        getClass().getSimpleName(), e.getMessage());
                            }
                            fireClosed();
                            return Boolean.TRUE;
                        } finally {
                            disconnecting.decrementAndGet();
                        }
                    })
                    .subscribeOn(Schedulers.boundedElastic())
                    .doOnError(this::fireError);
        });
    }

    // ------------------------------------------------------------------
    // 数据帧
    // ------------------------------------------------------------------

    /**
     * 推送一帧业务数据：同时给 {@code onEvent} 回调与 {@link #events()} 流。
     *
     * <p>已关闭或帧为 null 时丢弃并返回 false，避免关闭后仍向订阅者派发。</p>
     *
     * @param event 数据帧
     * @return true 表示已派发
     */
    protected final boolean emit(T event) {
        if (null == event || closed.get()) {
            return false;
        }
        for (Consumer<T> listener : eventListeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException e) {
                log.warn("{} 的 onEvent 回调抛异常，已忽略: {}",
                        getClass().getSimpleName(), e.getMessage());
            }
        }
        Sinks.EmitResult result = eventSink.tryEmitNext(event);
        if (result.isFailure()) {
            log.debug("{} 数据帧入流失败: {}", getClass().getSimpleName(), result);
        }
        return true;
    }

    /**
     * 把错误推给回调与帧流。
     *
     * @param cause 错误原因，null 时忽略
     */
    protected final void emitError(Throwable cause) {
        if (null == cause) {
            return;
        }
        fireError(cause);
        eventSink.tryEmitError(cause);
    }

    @Override
    public Flux<T> events() {
        return events;
    }

    // ------------------------------------------------------------------
    // 回调注册
    // ------------------------------------------------------------------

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

    // ------------------------------------------------------------------
    // Client 契约
    // ------------------------------------------------------------------

    /**
     * {@inheritDoc}
     *
     * <p>同步连接：{@link #connectAsync()} 的阻塞版本，便于只想同步用的调用方。</p>
     */
    @Override
    public Client connect() {
        connectAsync().block();
        return this;
    }

    /**
     * {@inheritDoc}
     *
     * <p>同步断开。</p>
     */
    @Override
    public Client disconnect() {
        disconnectAsync().block();
        return this;
    }

    /**
     * {@inheritDoc}
     *
     * <p>幂等：先 {@link #onClose}，再执行 {@link #doDisconnect()}，最后 {@link #onClosed}，
     * 并结束帧流。</p>
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        fireClose();
        try {
            doDisconnect();
        } catch (RuntimeException e) {
            log.warn("{} 关闭时出错（已忽略）: {}", getClass().getSimpleName(), e.getMessage());
        }
        fireClosed();
        eventSink.tryEmitComplete();
    }

    /**
     * 当前是否已关闭。
     *
     * @return true 表示已关闭
     */
    protected final boolean isClosed() {
        return closed.get();
    }

    // ------------------------------------------------------------------
    // 内部派发
    // ------------------------------------------------------------------

    /**
     * 注册无参回调。
     *
     * @param target 回调容器
     * @param value  回调，null 时忽略
     */
    private static void addQuietly(List<Runnable> target, Runnable value) {
        if (null != value) {
            target.add(value);
        }
    }

    /**
     * 触发 {@code onStart}。
     */
    private void fireStart() {
        for (Runnable listener : startListeners) {
            runQuietly(listener, "onStart");
        }
    }

    /**
     * 触发 {@code onStarted}。
     */
    private void fireStarted() {
        for (Runnable listener : startedListeners) {
            runQuietly(listener, "onStarted");
        }
    }

    /**
     * 触发 {@code onClose}。
     */
    private void fireClose() {
        for (Runnable listener : closeListeners) {
            runQuietly(listener, "onClose");
        }
    }

    /**
     * 触发 {@code onClosed}。
     */
    private void fireClosed() {
        for (Runnable listener : closedListeners) {
            runQuietly(listener, "onClosed");
        }
    }

    /**
     * 触发 {@code onError}。
     *
     * @param cause 错误原因
     */
    private void fireError(Throwable cause) {
        for (Consumer<Throwable> listener : errorListeners) {
            try {
                listener.accept(cause);
            } catch (RuntimeException e) {
                log.warn("{} 的 onError 回调抛异常，已忽略: {}",
                        getClass().getSimpleName(), e.getMessage());
            }
        }
    }

    /**
     * 执行无参回调并吞掉异常（单个回调失败不该打断其余回调与主流程）。
     *
     * @param listener 回调
     * @param name     回调名，用于日志
     */
    private void runQuietly(Runnable listener, String name) {
        try {
            listener.run();
        } catch (RuntimeException e) {
            log.warn("{} 的 {} 回调抛异常，已忽略: {}",
                    getClass().getSimpleName(), name, e.getMessage());
        }
    }
}
