package com.chua.common.support.concurrent.threadflow;

import java.util.concurrent.Callable;
import java.util.concurrent.Future;

/**
 * 线程作用域契约：把一组子任务的生命周期收进一个作用域。
 *
 * <p>与 {@link ThreadFlow#execute()} 的「提交即聚合」不同，本接口是显式作用域模型：
 * 用 {@link #fork(Callable)} / {@link #fork(Runnable)} 注册子任务，调用
 * {@link #join()} 后在 {@link #close()} 里收口。两个实现经 {@link ThreadScopeProvider}
 * SPI 按运行时版本自动切换：高版本走 JDK 25 内置 {@code StructuredTaskScope}，
 * 低版本走本仓自研实现（虚拟线程 + Future）。</p>
 *
 * <p>策略（成功 / 失败如何定性）与回调（过程如何观察）统一在本契约层，
 * 实现方只负责任务调度与取消，不各自发明一套策略枚举：
 * 策略枚举见 {@link ThreadStrategy}，回调见 {@link ThreadFlowListener}。</p>
 *
 * <p>典型用法（try-with-resources）：</p>
 * <pre>{@code
 * try (ThreadScope scope = ThreadFlow.of("batch").scopeType(ThreadStrategy.ALL_SUCCESS).openScope()) {
 *     Future<String> f1 = scope.fork(() -> callApi1());
 *     scope.fork(() -> callApi2());
 *     scope.join();
 *     String result = f1.get();
 * }
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface ThreadScope extends AutoCloseable {

    /**
     * 注册一个有返回值的子任务并返回其句柄。
     *
     * @param task 子任务（在作用域线程上执行）
     * @param <T>  返回值类型
     * @return 子任务句柄；作用域关闭或已取消时仍返回句柄，取值见 {@link Future}
     */
    <T> Future<T> fork(Callable<T> task);

    /**
     * 注册一个无返回值的子任务。
     *
     * @param task 子任务（在作用域线程上执行）
     * @return 子任务句柄
     */
    Future<?> fork(Runnable task);

    /**
     * 等待并按策略收口：全部完成（或按策略短路）后返回聚合结果。
     *
     * <p>策略判定与 {@link ThreadFlow#execute()} 同口径（{@link ThreadStrategy}）；
     * 不满足策略时抛首个失败异常（无失败异常时抛 {@link IllegalStateException} 说明原因）。
     * 调用后作用域即进入关闭态，{@link #close()} 只做资源收尾。</p>
     *
     * @return 聚合结果（含各任务值、错误、计数、策略与耗时）
     * @throws Exception 等待被中断，或策略判定失败时抛首个任务异常
     */
    ThreadFlowResult<Object> join() throws Exception;

    /**
     * 取消全部在途子任务并释放作用域资源。从未调用 {@link #join()} 时直接取消。
     */
    @Override
    void close();
}
