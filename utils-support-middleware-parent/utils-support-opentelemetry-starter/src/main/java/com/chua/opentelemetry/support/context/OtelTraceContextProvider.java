package com.chua.opentelemetry.support.context;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.trace.TraceContextProvider;
import com.chua.common.support.trace.TraceContextSnapshot;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;

/**
 * 读取当前线程活动 OpenTelemetry Span 的链路上下文（SPI 名 {@code opentelemetry}）。
 * <p>
 * 只读 {@link Span#current()}，不做任何网络或 SDK 调用；没有活动 span（或 span 无效）时返回
 * {@code null}，让调用方保持「无链路」状态而不是伪造一个 ID。
 * </p>
 * <p>
 * OpenTelemetry 没有 SkyWalking 的「segment」概念，span 由 {@code traceId + spanId} 唯一确定，
 * 因此 {@code segmentId} 恒为 null；需要按 segment 聚合的能力不适用本实现。
 * </p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("opentelemetry")
public class OtelTraceContextProvider implements TraceContextProvider {

    @Override
    public TraceContextSnapshot capture() {
        try {
            SpanContext context = Span.current().getSpanContext();
            if (context == null || !context.isValid()) {
                return null;
            }
            return new TraceContextSnapshot(context.getTraceId(), null, context.getSpanId());
        } catch (Throwable ignored) {
            return null;
        }
    }
}
