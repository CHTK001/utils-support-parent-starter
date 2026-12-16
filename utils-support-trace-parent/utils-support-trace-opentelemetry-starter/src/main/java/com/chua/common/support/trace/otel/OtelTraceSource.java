package com.chua.common.support.trace.opentelemetry;

import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.trace.TraceContext;
import com.chua.common.support.trace.TraceSource;

/**
 * OpenTelemetry 数据来源（{@code opentelemetry}，别名 {@code otel}/{@code opnl}）：
 * 反射读取 {@code io.opentelemetry.api.trace.Span.current()} 的 {@code SpanContext}。
 *
 * <p>不硬依赖 OTel API：类不存在时 {@link #available()} 返回 {@code false}。OTel 无段概念，
 * {@code segmentId} 恒为 {@code null}（不伪造）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"opentelemetry", "otel", "opnl"})
public class OtelTraceSource implements TraceSource {

    /**
     * Span 门面类
     */
    private static final String SPAN = "io.opentelemetry.api.trace.Span";

    /**
     * SpanContext 类型（MethodHandle 查找需要精确声明类型）
     */
    private static final String SPAN_CONTEXT = "io.opentelemetry.api.trace.SpanContext";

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
            present = ReflectUtils.forName(SPAN) != null ? 1 : 0;
            return present == 1;
        }
    }

    @Override
    public TraceContext current() {
        if (!available()) {
            return null;
        }
        try {
            Class<?> spanType = ReflectUtils.forName(SPAN);
            if (spanType == null) {
                return null;
            }
            Class<?> spanContextType = ReflectUtils.forName(SPAN_CONTEXT);
            if (spanContextType == null) {
                return null;
            }
            // MethodHandle 按「精确返回类型 + 参数类型」查找，必须给出真实声明类型（不能用 Object.class）
            Object span = ReflectUtils.invokeStatic(spanType, "current", spanType);
            if (span == null) {
                return null;
            }
            Object spanContext = ReflectUtils.invoke(span, "getSpanContext", spanContextType);
            if (spanContext == null) {
                return null;
            }
            String traceId = text(ReflectUtils.invoke(spanContext, "getTraceId", String.class));
            if (traceId == null || traceId.isBlank()) {
                return null;
            }
            String spanId = text(ReflectUtils.invoke(spanContext, "getSpanId", String.class));
            Object sampled = ReflectUtils.invoke(spanContext, "isSampled", boolean.class);
            boolean isSampled = !(sampled instanceof Boolean flag) || flag;
            return new TraceContext(traceId, null,
                    spanId == null || spanId.isBlank() ? traceId : spanId, null, "opentelemetry", isSampled);
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * 值转文本（空值归一）。
     *
     * @param value 值
     * @return 文本或 {@code null}
     */
    private static String text(Object value) {
        return value == null ? null : value.toString();
    }
}
