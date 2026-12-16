package com.chua.common.support.trace;

/**
 * 只读链路上下文的 SPI 契约：在调用线程上读取当前活动的分布式追踪上下文。
 *
 * <p>由各追踪实现按名登记（{@code META-INF/extensions/...TraceContextProvider}），
 * 供日志写入等只读消费方使用；读写双向能力由 {@link TraceSource} 提供。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface TraceContextProvider {

    /**
     * 捕获当前线程的活动链路标识（不做任何网络 IO）。
     *
     * @return 不可变快照；当前没有受支持的活动上下文时返回 {@code null}
     */
    TraceContextSnapshot capture();
}
