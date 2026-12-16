package com.chua.common.support.trace;

/**
 * 追踪标识专属转化器 SPI：同一标识在不同体系里的线上表示互不相同
 * （SkyWalking 段/追踪号是 base64、OpenTelemetry 是十六进制、MDC 是原样字符串）。
 *
 * <p>实现按名称注册（{@code META-INF/extensions/...TraceConverter}），门户在
 * 跨体系传输/落盘时用它统一表示；未注册时退回恒等转化。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface TraceConverter {

    /**
     * 转化器名（如 {@code hex}/{@code base64}/{@code skywalking}）。
     *
     * @return 名称
     */
    String name();

    /**
     * 内部追踪号 → 线上表示。
     *
     * @param traceId 内部 traceId
     * @return 线上字符串
     */
    String traceIdToWire(String traceId);

    /**
     * 线上表示 → 内部追踪号。
     *
     * @param wire 线上字符串
     * @return 内部 traceId
     */
    String traceIdFromWire(String wire);

    /**
     * 内部节点号 → 线上表示（默认原样）。
     *
     * @param spanId 内部 spanId
     * @return 线上字符串
     */
    default String spanIdToWire(String spanId) {
        return spanId;
    }

    /**
     * 线上表示 → 内部节点号（默认原样）。
     *
     * @param wire 线上字符串
     * @return 内部 spanId
     */
    default String spanIdFromWire(String wire) {
        return wire;
    }
}
