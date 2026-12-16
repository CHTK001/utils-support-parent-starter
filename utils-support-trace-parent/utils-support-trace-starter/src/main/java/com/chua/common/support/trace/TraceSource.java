package com.chua.common.support.trace;

/**
 * 追踪数据来源 SPI：从某个既有体系（MDC / Arthas / SkyWalking / OpenTelemetry …）读写当前上下文。
 *
 * <p>实现按名称注册（{@code META-INF/extensions/...TraceSource}），门户
 * {@link TraceFlow} 按优先级选取可用实现；不可用时返回 {@code null} 表示该体系当前无链路。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface TraceSource {

    /**
     * 来源名（小写，如 {@code mdc}/{@code arthas}/{@code skywalking}/{@code opentelemetry}）。
     *
     * @return 名称
     */
    String name();

    /**
     * 当前运行时是否可用（依赖类存在 / 上下文已激活）。
     *
     * @return 可用返回 {@code true}
     */
    boolean available();

    /**
     * 读取当前线程该来源的上下文。
     *
     * @return 上下文；该来源当前无链路时返回 {@code null}
     */
    TraceContext current();

    /**
     * 把上下文写入该来源（如 MDC put），供下游日志/调用读取。
     *
     * @param context 上下文，不可为 {@code null}
     * @return 写入成功返回 {@code true}；该来源不支持写入时返回 {@code false}
     */
    default boolean inject(TraceContext context) {
        return false;
    }

    /**
     * 清除当前线程该来源的上下文。
     */
    default void clear() {
    }
}
