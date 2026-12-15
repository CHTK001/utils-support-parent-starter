package com.chua.common.support.concurrent.structured.provider;

import com.chua.common.support.concurrent.structured.StructuredConcurrencyProvider;
import com.chua.common.support.concurrent.threadflow.ThreadFlow;
import com.chua.common.support.concurrent.threadflow.ThreadFlowResult;
import com.chua.common.support.concurrent.threadflow.ThreadScope;
import com.chua.common.support.concurrent.threadflow.ThreadStrategy;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 兼容层：旧 ShutdownOnFailure 提供者，内部委托新作用域契约 {@link ThreadScope}。
 *
 * <p>统一口径后经 {@code ThreadFlow.openScope()} 打开作用域（策略 ALL_SUCCESS：
 * 任一失败取消其余并抛首错，与旧语义一致）。带执行器构造把执行器升为作用域执行器。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public class ShutdownOnFailureStructuredConcurrencyProvider implements StructuredConcurrencyProvider {

    /**
     * 委托的新作用域
     */
    private final ThreadScope scope;

    /**
     * 是否已关闭
     */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * 创建默认作用域提供者（经 ThreadFlow.openScope 自动切换实现）。
     */
    public ShutdownOnFailureStructuredConcurrencyProvider() {
        this(null);
    }

    /**
     * 创建作用域提供者。
     *
     * @param executor 任务执行器，可为 {@code null}
     * @throws IllegalStateException 作用域打开失败
     */
    public ShutdownOnFailureStructuredConcurrencyProvider(ExecutorService executor) {
        try {
            if (executor == null) {
                this.scope = ThreadFlow.of("structured-shutdown-failure").strategy(ThreadStrategy.ALL_SUCCESS).openScope();
            } else {
                this.scope = ThreadFlow.of("structured-shutdown-failure")
                        .strategy(ThreadStrategy.ALL_SUCCESS)
                        .executor(executor)
                        .openScope();
            }
        } catch (RuntimeException e) {
            throw new IllegalStateException("打开结构化作用域失败", e);
        }
    }

    @Override
    public <T> T submit(Callable<T> task) throws Exception {
        requireOpen();
        Future<T> future = scope.fork(task);
        // 旧契约 submit 同步取结果；新作用域要求 join 后才能取句柄，故先收口再取
        scope.join();
        try {
            return future.get();
        } catch (ExecutionException e) {
            throw asException(e);
        }
    }

    @Override
    public void submit(Runnable task) throws Exception {
        requireOpen();
        Future<?> future = scope.fork(task);
        scope.join();
        try {
            future.get();
        } catch (ExecutionException e) {
            throw asException(e);
        }
    }

    @Override
    public void join() throws Exception {
        // submit 已同步收口时重复 join 由作用域契约拒绝（已收口），旧契约幂等：直接返回
        try {
            ThreadFlowResult<Object> result = scope.join();
            if (!result.isSuccess()) {
                Throwable first = result.getErrors().isEmpty() ? null : result.getErrors().getFirst();
                if (first instanceof Exception exception) {
                    throw exception;
                }
                throw new IllegalStateException("结构化任务策略判定失败", first);
            }
        } catch (IllegalStateException e) {
            if (e.getMessage() != null && e.getMessage().contains("已收口")) {
                return;
            }
            throw e;
        }
    }

    @Override
    public void close() throws Exception {
        if (closed.compareAndSet(false, true)) {
            scope.close();
        }
    }

    private void requireOpen() {
        if (closed.get()) {
            throw new IllegalStateException("结构化并发已关闭");
        }
    }

    private static Exception asException(ExecutionException e) {
        Throwable cause = e.getCause() != null ? e.getCause() : e;
        return cause instanceof Exception exception ? exception : new IllegalStateException(cause);
    }
}
