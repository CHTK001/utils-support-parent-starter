package com.chua.common.support.concurrent.threadflow;

/**
 * 链路追踪透传钩子（SPI 契约）：把提交线程上的追踪上下文带到任务执行线程。
 *
 * <p>本接口定义在门面所在模块（不反向依赖任何追踪实现），由追踪门户模块
 * （{@code utils-support-trace-starter} 的 {@code ThreadTraceHookBridge}）提供实现，
 * 经 {@code META-INF/extensions} 索引登记。未装配追踪模块时门面不做任何动作，
 * 任务与之前完全一致。</p>
 *
 * <p>三个方法成对使用：提交线程 {@link #capture()} 取快照，执行线程先
 * {@link #restore(Object)} 再执行任务，任务结束 {@link #detach()} 解除线程绑定
 * （池化线程必须解除，否则下一个任务会看到上一个链路的标识）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface ThreadTraceHook {

    /**
     * 在提交线程捕获当前追踪上下文。
     *
     * @return 上下文快照；当前无链路返回 {@code null}（执行线程不做任何绑定）
     */
    Object capture();

    /**
     * 在执行线程绑定上下文（同时同步到该线程可见的各数据来源，如 MDC）。
     *
     * @param context {@link #capture()} 的返回值，可能为 {@code null}
     */
    void restore(Object context);

    /**
     * 在执行线程解除绑定并清空各数据来源。
     */
    void detach();
}
