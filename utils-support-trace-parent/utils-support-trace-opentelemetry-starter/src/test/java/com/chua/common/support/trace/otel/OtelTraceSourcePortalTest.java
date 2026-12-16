package com.chua.common.support.trace.otel;

import com.chua.common.support.trace.TraceContext;
import com.chua.common.support.trace.TraceFlow;
import com.chua.common.support.trace.TraceSource;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OpenTelemetry 数据来源的门户测试：经 {@link TraceFlow} 读取活动 Span 上下文。
 *
 * <p>用真实 OTel API 在 {@link Context#root()} 上注入活动 Span（不 mock 产品逻辑）；
 * 生产代码仍只走反射，因此本模块运行时不依赖 OTel API。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class OtelTraceSourcePortalTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

    private static final String SPAN_ID = "00f067aa0ba902b7";

    @Test
    void registeredAsSourceAndDiscoverableByName() {
        TraceSource source = TraceFlow.fromSource("opentelemetry");
        assertNotNull(source, "opentelemetry 来源应已注册");
        assertEquals("opentelemetry", source.name());
        assertTrue(TraceFlow.sources().contains("opentelemetry"), "sources() 应列出可用来源，实际=" + TraceFlow.sources());
    }

    @Test
    void readsActiveSpanContextWithSegmentNull() {
        SpanContext spanContext = SpanContext.create(TRACE_ID, SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault());
        try (Scope scope = Context.root().with(Span.wrap(spanContext)).makeCurrent()) {
            TraceContext context = TraceFlow.fromSource("opentelemetry").current();
            assertNotNull(context, "活动 Span 下应读到链路上下文");
            assertEquals(TRACE_ID, context.traceId(), "traceId 应取自 SpanContext");
            assertEquals(SPAN_ID, context.spanId(), "spanId 应取自 SpanContext");
            assertNull(context.segmentId(), "OTel 无 segment 概念，不得伪造");
            assertEquals("opentelemetry", context.source());
            assertTrue(context.sampled(), "注入的是采样 Span");
            assertEquals(TRACE_ID, TraceFlow.traceId(), "门户应把该来源作为当前链路");
        } finally {
            TraceFlow.detach();
        }
    }

    @Test
    void returnsNullWithoutActiveSpan() {
        try (Scope scope = Context.root().makeCurrent()) {
            assertNull(TraceFlow.fromSource("opentelemetry").current(), "无活动 Span 时应返回 null");
            assertFalse(TraceFlow.sources().isEmpty(), "来源发现不受活动上下文影响");
        } finally {
            TraceFlow.detach();
        }
    }
}
