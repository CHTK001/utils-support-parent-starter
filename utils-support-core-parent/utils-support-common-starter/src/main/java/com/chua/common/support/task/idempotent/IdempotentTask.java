package com.chua.common.support.task.idempotent;

import reactor.core.Disposable;
import reactor.core.publisher.Mono;

import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 异步幂等任务句柄。
 *
 * <p>执行在创建时<b>立即开始</b>（一次），结果被缓存：连续 {@code onXxx} 回调、
 * {@link #await()} 与 {@link #mono()} 多次订阅都只对应一次业务执行。</p>
 *
 * <pre>{@code
 * IdempotentFlow.of("order:pay").executeAsync(orderNo, () -> pay(orderNo))
 *         .onSuccess(IdempotentResult::value)
 *         .onFailure(result -> log.warn("支付失败: {}", result.message()))
 *         .onTimeout(result -> log.warn("支付超时: {}", result.elapsed()))
 *         .onDuplicate(() -> log.info("重复请求，未执行"))
 *         .await();
 * }</pre>
 *
 * @param <T> 动作返回值类型
 * @author CH
 * @since 4.0.0.51
 */
public final class IdempotentTask<T> {

    /** 终止信号（含异常），同时用于 {@link #mono()} 的对外视图 */
    private final CompletableFuture<IdempotentResult<T>> future;

    /** 结果流：完成前后订阅都拿到同一份结果 */
    private final Mono<IdempotentResult<T>> mono;

    /** 完成前登记的回调 */
    private final Queue<Runnable> pending = new ConcurrentLinkedQueue<>();

    /** 回调派发锁：保证 await 返回前，已登记的回调都真正执行完 */
    private final Object callbackLock = new Object();

    /** 取消标记：动作在每次尝试前检查，避免取消后继续重试 */
    private final AtomicBoolean cancelled;

    /** 调度句柄，用于取消时中断阻塞中的动作 */
    private volatile Disposable handle;

    /** 已完成的业务结果 */
    private volatile IdempotentResult<T> completed;

    /** 执行过程中的异常（如未捕获的 Error） */
    private volatile Throwable failure;

    IdempotentTask(CompletableFuture<IdempotentResult<T>> future, AtomicBoolean cancelled) {
        this.future = future;
        this.cancelled = cancelled;
        this.mono = Mono.fromFuture(future);
        this.future.whenComplete((result, error) -> {
            if (result != null) {
                completed = result;
            } else {
                failure = error;
            }
            drain();
        });
    }

    /**
     * 绑定调度句柄（由流程装配调用）。
     *
     * @param handle 调度句柄
     */
    void attach(Disposable handle) {
        this.handle = handle;
    }

    /**
     * 只在成功时回调。
     *
     * @param handler 成功处理
     * @return this
     */
    public IdempotentTask<T> onSuccess(Consumer<? super T> handler) {
        return whenDone(() -> {
            IdempotentResult<T> result = completed;
            if (result != null && result.succeeded()) {
                handler.accept(result.value());
            }
        });
    }

    /**
     * 只在失败（FAILED）时回调。
     *
     * @param handler 失败处理
     * @return this
     */
    public IdempotentTask<T> onFailure(Consumer<IdempotentResult<T>> handler) {
        return whenDone(() -> {
            IdempotentResult<T> result = completed;
            if (result != null && result.failed()) {
                handler.accept(result);
            }
        });
    }

    /**
     * 只在超时（TIMEOUT）时回调。
     *
     * @param handler 超时处理
     * @return this
     */
    public IdempotentTask<T> onTimeout(Consumer<IdempotentResult<T>> handler) {
        return whenDone(() -> {
            IdempotentResult<T> result = completed;
            if (result != null && result.timedOut()) {
                handler.accept(result);
            }
        });
    }

    /**
     * 只在幂等键被占用（DUPLICATE）时回调。
     *
     * @param handler 重复处理
     * @return this
     */
    public IdempotentTask<T> onDuplicate(Runnable handler) {
        return whenDone(() -> {
            IdempotentResult<T> result = completed;
            if (result != null && result.duplicate()) {
                handler.run();
            }
        });
    }

    /**
     * 只在抢占已失效（SUPERSEDED，动作完成但结果未标记完成）时回调。
     *
     * @param handler 失效处理
     * @return this
     */
    public IdempotentTask<T> onSuperseded(Consumer<IdempotentResult<T>> handler) {
        return whenDone(() -> {
            IdempotentResult<T> result = completed;
            if (result != null && result.superseded()) {
                handler.accept(result);
            }
        });
    }

    /**
     * 无论成功、失败、超时、重复还是抢占失效都会回调（执行异常时不回调）。
     *
     * @param handler 完成处理
     * @return this
     */
    public IdempotentTask<T> onComplete(Consumer<IdempotentResult<T>> handler) {
        return whenDone(() -> {
            IdempotentResult<T> result = completed;
            if (result != null) {
                handler.accept(result);
            }
        });
    }

    /**
     * 执行过程中抛出未收口异常（如 {@code captureErrors=false} 的 Error）时回调。
     *
     * @param handler 异常处理
     * @return this
     */
    public IdempotentTask<T> onError(Consumer<Throwable> handler) {
        return whenDone(() -> {
            Throwable error = failure;
            if (error != null) {
                handler.accept(error);
            }
        });
    }

    /**
     * 终态收尾（成功/失败/异常都执行一次）。
     *
     * @param handler 收尾动作
     * @return this
     */
    public IdempotentTask<T> doFinally(Runnable handler) {
        return whenDone(handler);
    }

    /**
     * 阻塞等待执行结束。
     *
     * @return 执行结果
     */
    public IdempotentResult<T> await() {
        try {
            IdempotentResult<T> result = future.get();
            drain();
            return result;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待幂等任务被中断", error);
        } catch (ExecutionException error) {
            throw rethrow(error.getCause());
        }
    }

    /**
     * 阻塞等待执行结束，异常时返回 null，不抛出。
     *
     * @return 执行结果或 null
     */
    public IdempotentResult<T> awaitQuietly() {
        try {
            return await();
        } catch (RuntimeException | Error ignored) {
            return null;
        }
    }

    /**
     * 已完成的结果；未完成返回 null。
     *
     * @return 结果
     */
    public IdempotentResult<T> result() {
        return completed;
    }

    /**
     * 是否已经结束（成功、失败或异常）。
     *
     * @return 已结束返回 true
     */
    public boolean isDone() {
        return future.isDone();
    }

    /**
     * 以 Reactor 方式消费同一份结果；多次订阅只会执行一次。
     *
     * @return 结果流
     */
    public Mono<IdempotentResult<T>> mono() {
        return mono;
    }

    /**
     * 尝试取消：置取消标记并中断正在执行的动作（依赖动作在可中断点上响应）。
     *
     * @return 确实发出了取消返回 true
     */
    public boolean cancel() {
        if (future.isDone()) {
            return false;
        }
        cancelled.set(true);
        // 先收口取消信号再中断，保证 await 拿到的是「已取消」而不是动作被打断后的 FAILED
        failure = new InterruptedException("幂等任务已取消");
        future.completeExceptionally(failure);
        Disposable current = handle;
        if (current != null) {
            current.dispose();
        }
        return true;
    }

    /**
     * 登记回调：未完成时入队，完成后立即执行。
     */
    private IdempotentTask<T> whenDone(Runnable handler) {
        pending.add(handler);
        if (future.isDone()) {
            drain();
        }
        return this;
    }

    /**
     * 顺序执行尚未触发的回调。
     *
     * <p>整体在锁内完成：派发期间 {@link #await()} 无法提前返回，避免「回调已出队但尚未执行」
     * 导致 await 之后读到的回调计数还是 0。</p>
     */
    private void drain() {
        synchronized (callbackLock) {
            Runnable handler;
            while ((handler = pending.poll()) != null) {
                handler.run();
            }
        }
    }

    private static RuntimeException rethrow(Throwable error) {
        if (error instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (error instanceof Error fatal) {
            throw fatal;
        }
        throw new IllegalStateException(error);
    }
}
