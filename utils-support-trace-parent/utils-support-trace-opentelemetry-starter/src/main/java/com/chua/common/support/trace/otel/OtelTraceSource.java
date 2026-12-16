package com.chua.common.support.trace.otel;

import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.trace.TraceContext;
import com.chua.common.support.trace.TraceSource;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;

/**
 * OpenTelemetry 数据来源（{@code opentelemetry}，别名 {@code otel}/{@code opnl}）。
 *
 * <p>读取 {@link Span#current()} 的 {@link SpanContext}。OTel API 由宿主提供
 * （{@code provided} 作用域，与其它 APM 适配同口径）；未装配时 {@link #available()}
 * 返回 {@code false}，{@link #current()} 一律返回 {@code null}，绝不伪造 ID。</p>
 *
 * <p>OTel 无 SkyWalking 的「segment」概念，{@code segmentId} 恒为 {@code null}；
 * 链路由 {@code traceId} + {@code spanId} 唯一确定。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"opentelemetry", "otel", "opnl"})
public class OtelTraceSource implements TraceSource {

    /**
     * Span 门面类（仅用于可用性探测，方法体直接调用 API）
     */
    private static final String SPAN = "io.opentelemetry.api.trace.Span";

    /**
     * 入口类缓存（-1 未探测，0 不存在，1 存在）
     */
    private static volatile int present = -1;

    @Override
    public String name() {
        return "opentelemetry";
    }

    @Override
    public boolean available() {
        int cached = present;
        if (cached >= 0) {
            return cached == 1;
        }
        synchronized (OtelTraceSource.class) {
            if (present >= 0) {
                return present == 1;
            }
            present = ReflectUtils.forName(SPAN) == null ? 0 : 1;
            return present == 1;
        }
    }

    @Override
    public TraceContext current() {
        if (!available()) {
            return null;
        }
        try {
            SpanContext spanContext = Span.current().getSpanContext();
            if (spanContext == null || !spanContext.isValid()) {
                return null;
            }
            return new TraceContext(spanContext.getTraceId(), null, spanContext.getSpanId(),
                    null, "opentelemetry", spanContext.isSampled());
        } catch (Throwable e) {
            return null;
        }
    }
}
