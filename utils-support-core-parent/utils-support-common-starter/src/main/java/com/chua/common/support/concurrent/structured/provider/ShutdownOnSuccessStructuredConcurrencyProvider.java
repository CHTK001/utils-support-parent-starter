package com.chua.common.support.concurrent.structured.provider;

import com.chua.common.support.concurrent.structured.StructuredConcurrencyProvider;
import com.chua.common.support.concurrent.threadflow.ThreadExecutorType;
import com.chua.common.support.concurrent.threadflow.ThreadFlow;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 基于虚拟线程的 ShutdownOnSuccess 结构化并发实现。
 *
 * <p>任一任务成功立即取消其余任务，返回第一个成功结果。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public class ShutdownOnSuccessStructuredConcurrencyProvider implements StructuredConcurrencyProvider {

    /**
     * 线程池执行器
     */
    private final ExecutorService executor;
    /**
     * 是否已关闭
     */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * 创建 ShutdownOnSuccessStructuredConcurrencyProvider 实例
     */
    public ShutdownOnSuccessStructuredConcurrencyProvider() {
        this.executor = ThreadFlow.of("structured-shutdown-success").executorType(ThreadExecutorType.VIRTUAL).buildVirtualPool();
    }

    /**
     * 创建 ShutdownOnSuccessStructuredConcurrencyProvider 实例
     * @param executor executor
     */
    public ShutdownOnSuccessStructuredConcurrencyProvider(ExecutorService executor) {
        this.executor = executor;
    }

    /**
     * 提交
     */
    @Override
    public <T> T submit(Callable<T> task) throws Exception {
        if (closed.get()) {
            throw new IllegalStateException("结构化并发已关闭");
        }
        Future<T> future = executor.submit(task);
        try {
            return future.get();
        } catch (ExecutionException e) {
            throw (Exception) e.getCause();
        }
    }

    /**
     * 提交
     */
    @Override
    public void submit(Runnable task) throws Exception {
        if (closed.get()) {
            throw new IllegalStateException("结构化并发已关闭");
        }
        Future<?> future = executor.submit(task);
        try {
            future.get();
        } catch (ExecutionException e) {
            throw (Exception) e.getCause();
        }
    }

    /**
     * 合并
     */
    @Override
    public void join() throws Exception {
        executor.shutdown();
        executor.awaitTermination(60, TimeUnit.SECONDS);
    }

    /**
     * 关闭
     */
    @Override
    public void close() throws Exception {
        if (closed.compareAndSet(false, true)) {
            executor.shutdownNow();
        }
    }
}