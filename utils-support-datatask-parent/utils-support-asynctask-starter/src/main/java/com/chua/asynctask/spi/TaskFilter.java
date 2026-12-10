package com.chua.asynctask.spi;

import com.chua.asynctask.runtime.TaskContext;

/**
 * 任务过滤器（拦截器）。
 *
 * <p>与 Servlet Filter 同构：必须显式调用 {@link TaskChain#doFilter(TaskContext)} 才会继续
 * 向下传递，不调用即短路。执行顺序按 {@link #order()} 升序，同序按注册顺序。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public interface TaskFilter {

    /**
     * 过滤器名称（日志与排查用）。
     *
     * @return 名称
     */
    default String name() {
        return getClass().getSimpleName();
    }

    /**
     * 顺序，越小越先执行。
     *
     * @return 顺序值
     */
    int order();

    /**
     * 是否作用于本次任务。
     *
     * @param context 上下文
     * @return 作用返回 true
     */
    default boolean supports(TaskContext context) {
        return true;
    }

    /**
     * 进入处理器之前的钩子。
     *
     * @param context 上下文
     */
    default void before(TaskContext context) {
    }

    /**
     * 过滤逻辑本体。
     *
     * @param context 上下文
     * @param chain   过滤器链
     * @throws Exception 过滤失败（按任务失败处理）
     */
    void doFilter(TaskContext context, TaskChain chain) throws Exception;

    /**
     * 处理器返回之后的钩子（无论成败）。
     *
     * @param context 上下文
     */
    default void after(TaskContext context) {
    }

    /**
     * 处理器或后继过滤器抛错时调用。
     *
     * @param context 上下文
     * @param error   异常
     * @return 返回 true 表示已消化该异常（任务按成功处理）
     */
    default boolean onError(TaskContext context, Throwable error) {
        return false;
    }
}
