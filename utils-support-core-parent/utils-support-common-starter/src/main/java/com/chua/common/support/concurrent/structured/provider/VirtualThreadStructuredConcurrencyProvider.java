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
 * 兼容层：旧虚拟线程结构化并发提供者，内部委托新作用域契约 {@link ThreadScope}。
 *
 * <p>统一口径后本类不再自持执行器：无参构造经 {@code ThreadFlow.openScope()}
 * 打开作用域（SPI 按版本自动切换 JDK25 内置 ↔ 自研实现，策略 ALL_SUCCESS）；
 * 带执行器构造兼容旧调用——执行器升为作用域的任务执行器（平台池不关外部池）。
 * {@code submit} 保持旧语义（同步阻塞取结果），{@code join} 在新作用域里只做收口等待。</p>
 *
 * @author CH
 * @since 2026/07/24
 */
public class VirtualThreadStructuredConcurrencyProvider implements StructuredConcurrencyProvider {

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
    public VirtualThreadStructuredConcurrencyProvider() {
        this(null);
    }

    /**
     * 创建作用域提供者。
     *
     * @param executor 任务执行器，可为 {@code null}（按作用域默认虚拟线程模型建池）
     * @throws IllegalStateException 作用域打开失败
     */
    public VirtualThreadStructuredConcurrencyProvider(ExecutorService executor) {
        try {
            if (executor == null) {
                this.scope = ThreadFlow.of("structured-virtual").strategy(ThreadStrategy.ALL_SUCCESS).openScope();
            } else {
                // 外部执行器：经 ThreadScopeProvider.open 注入（不归作用域关闭）
                this.scope = ThreadFlow.of("structured-virtual")
                        .strategy(ThreadStrategy.ALL_SUCCESS)
                        .executor(executor)
                        .openScope();
            }
        } catch (RuntimeException e) {
            throw new IllegalStateException("打开结构化作用域失败", e);
        }
    }

    /**
     * 提交并同步取结果（旧语义不变）。
     */
    @Override
    public <T> T submit(Callable<T> task) throws Exception {
        requireOpen();
        Future<T> future = scope.fork(task);
        scope.join();
        try {
            return future.get();
        } catch (ExecutionException e) {
            throw asException(e);
        }
    }

    /**
     * 提交无返回值任务并等待完成（旧语义不变）。
     */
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

    /**
     * 收口等待：委托作用域 join 并按旧契约归一（submit 已收口时重复 join 幂等返回）。
     */
    @Override
    public void join() throws Exception {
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

    /**
     * 已关闭时明确拒绝新提交，与旧实现同文案。
     */
    private void requireOpen() {
        if (closed.get()) {
            throw new IllegalStateException("结构化并发已关闭");
        }
    }

    /**
     * 解包 ExecutionException 为原始异常（旧实现即如此透出）。
     */
    private static Exception asException(ExecutionException e) {
        Throwable cause = e.getCause() != null ? e.getCause() : e;
        return cause instanceof Exception exception ? exception : new IllegalStateException(cause);
    }
}
