package com.chua.common.support.concurrent.threadflow;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.function.NamedThreadFactory;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.ThreadUtils;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 自研线程作用域实现（别名 {@code self}）。
 *
 * <p>基于虚拟线程执行器 + {@link Future} 的本仓实现，任意 JDK 版本可用，
 * 是 JDK 25 内置 {@code StructuredTaskScope} 之外的兜底路径：
 * 低版本运行时、或显式指定 {@code self} 时走本实现。其余能力（策略判定、回调）
 * 与内置实现同契约、同语义。</p>
 *
 * <p>取消语义：{@link #join()} 按 {@link ThreadStrategy} 判定，满足短路条件时
 * {@code cancel(true)} 其余在途任务；未 join 直接 {@link #close()} 时全部取消。
 * 认领的执行器若由外部传入，不归本作用域关闭（调用方负责生命周期）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("self")
public class SelfThreadScopeProvider implements ThreadScopeProvider {

    /**
     * 本实现任意版本可用。
     *
     * @return 恒 {@code true}
     */
    @Override
    public boolean available() {
        return true;
    }

    /**
     * 打开自研作用域。
     *
     * @param name      作用域名称
     * @param executor  子任务执行器，可为 {@code null}（按工厂建虚拟线程执行器）
     * @param factory   线程工厂，可为 {@code null}
     * @param strategy  聚合策略
     * @param threshold 策略阈值
     * @param listener  生命周期回调，可为 {@code null}
     * @return 作用域实例
     */
    @Override
    public ThreadScope open(String name, ExecutorService executor, ThreadFactory factory,
                            ThreadStrategy strategy, int threshold, ThreadFlowListener listener) {
        ExecutorService owned = executor;
        boolean ownsExecutor = false;
        if (owned == null) {
            ThreadFactory effectiveFactory = factory != null ? factory : new NamedThreadFactory(name);
            owned = ThreadUtils.newVirtualThreadPerTaskExecutor(effectiveFactory);
            ownsExecutor = true;
        }
        return new SelfThreadScope(name, owned, ownsExecutor, strategy, threshold, listener);
    }

    /**
     * 自研作用域：Future 列表 + 策略轮询收口。
     */
    static final class SelfThreadScope implements ThreadScope {

        /**
         * 作用域名称
         */
        private final String name;

        /**
         * 子任务执行器
         */
        private final ExecutorService executor;

        /**
         * 是否拥有执行器（自建时 close 时关闭；外部传入不关）
         */
        private final boolean ownsExecutor;

        /**
         * 聚合策略
         */
        private final ThreadStrategy strategy;

        /**
         * 策略阈值
         */
        private final int threshold;

        /**
         * 生命周期回调，可为 {@code null}
         */
        private final ThreadFlowListener listener;

        /**
         * 子任务句柄（提交顺序即下标顺序）
         */
        private final java.util.List<Future<Object>> futures = Wraps.list();

        /**
         * 是否已收口（join 或 close 后为 true）
         */
        private final AtomicBoolean finished = new AtomicBoolean(false);

        SelfThreadScope(String name, ExecutorService executor, boolean ownsExecutor,
                        ThreadStrategy strategy, int threshold, ThreadFlowListener listener) {
            this.name = name;
            this.executor = executor;
            this.ownsExecutor = ownsExecutor;
            this.strategy = strategy;
            this.threshold = threshold;
            this.listener = listener;
            if (listener != null) {
                listener.onStart(null);
            }
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> Future<T> fork(Callable<T> task) {
            if (finished.get()) {
                throw new IllegalStateException("作用域已关闭，不能再提交子任务: " + name);
            }
            Future<Object> future = executor.submit((Callable<Object>) task);
            synchronized (futures) {
                futures.add(future);
            }
            return (Future<T>) future;
        }

        @Override
        public Future<?> fork(Runnable task) {
            if (finished.get()) {
                throw new IllegalStateException("作用域已关闭，不能再提交子任务: " + name);
            }
            Future<Object> future = executor.submit(() -> {
                task.run();
                return null;
            });
            synchronized (futures) {
                futures.add(future);
            }
            return future;
        }

        @Override
        public ThreadFlowResult<Object> join() throws Exception {
            if (!finished.compareAndSet(false, true)) {
                throw new IllegalStateException("作用域已收口（join/close 已执行）: " + name);
            }
            long start = System.currentTimeMillis();
            List<Future<Object>> snapshot;
            synchronized (futures) {
                snapshot = Wraps.list(futures);
            }
            int total = snapshot.size();
            List<Object> results = Wraps.list();
            List<Throwable> errors = Wraps.list();
            int successCount = 0;
            int failCount = 0;
            boolean done = false;
            for (int i = 0; i < snapshot.size(); i++) {
                Future<Object> future = snapshot.get(i);
                if (listener != null) {
                    listener.onTaskStart(i);
                }
                try {
                    Object result = future.get();
                    if (result != null) {
                        results.add(result);
                    }
                    successCount++;
                    if (listener != null) {
                        listener.onNext(i, result);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    cancelRemaining(snapshot, i);
                    throw e;
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    errors.add(cause);
                    failCount++;
                    if (listener != null) {
                        listener.onError(i, cause);
                    }
                }
                if (listener != null) {
                    listener.onProcess(successCount + failCount, total);
                }
                if (ThreadStrategySupport.canShortCircuit(strategy, successCount, failCount, total, threshold)) {
                    done = true;
                    cancelRemaining(snapshot, i + 1);
                    break;
                }
            }
            boolean overallSuccess = ThreadStrategySupport.evaluate(strategy, successCount, failCount, total, threshold);
            long cost = System.currentTimeMillis() - start;
            ThreadFlowResult<Object> result = new ThreadFlowResult<>(overallSuccess, results, errors,
                    total, successCount, failCount, cost, strategy);
            if (listener != null) {
                listener.onComplete(result);
            }
            shutdownOwnedExecutor();
            if (!overallSuccess) {
                Throwable first = errors.isEmpty() ? null : errors.getFirst();
                if (first instanceof Exception exception) {
                    throw exception;
                }
                throw new IllegalStateException("作用域策略判定失败: strategy=" + strategy
                        + ", success=" + successCount + ", fail=" + failCount + ", total=" + total, first);
            }
            return result;
        }

        @Override
        public void close() {
            if (!finished.compareAndSet(false, true)) {
                return;
            }
            List<Future<Object>> snapshot;
            synchronized (futures) {
                snapshot = Wraps.list(futures);
            }
            for (Future<Object> future : snapshot) {
                future.cancel(true);
            }
            shutdownOwnedExecutor();
        }

        /**
         * 取消从 {@code fromIndex} 起的在途任务。
         */
        private void cancelRemaining(List<Future<Object>> futures, int fromIndex) {
            for (int i = fromIndex; i < futures.size(); i++) {
                futures.get(i).cancel(true);
            }
        }

        /**
         * 关闭自建执行器（外部传入的执行器不关，生命周期归调用方）。
         */
        private void shutdownOwnedExecutor() {
            if (ownsExecutor) {
                try {
                    executor.shutdownNow();
                } catch (RejectedExecutionException ignored) {
                    // 已关闭/拒绝时忽略
                }
            }
        }
    }
}
