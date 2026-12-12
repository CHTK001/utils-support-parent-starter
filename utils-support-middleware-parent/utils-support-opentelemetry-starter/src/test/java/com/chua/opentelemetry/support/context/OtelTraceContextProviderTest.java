package com.chua.opentelemetry.support.context;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.trace.TraceContextProvider;
import com.chua.common.support.trace.TraceContextSnapshot;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code opentelemetry} 链路上下文提供者测试（门户：{@link TraceContextProvider} SPI）。
 * <p>
 * 用 OpenTelemetry 官方 API 构造活动的 {@link SpanContext} 并注入当前 {@link Context}，
 * 断言提供者读出的就是该 traceId/spanId；没有活动上下文时返回 null。
 * 不 mock 产品逻辑。另断言 SPI 双实现（opentelemetry/skywalking）均已注册；
 * SkyWalking 真实捕获需 agent 上下文，标未实测。
 * </p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class OtelTraceContextProviderTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String SPAN_ID = "00f067aa0ba902b7";

    @Test
    void capturesActiveSpanIdentifiers() {
        TraceContextProvider contextProvider = ServiceProvider.of(TraceContextProvider.class)
                .getExtension("opentelemetry");
        assertNotNull(contextProvider, "opentelemetry 必须能从 SPI 索引取到");

        SpanContext spanContext = SpanContext.create(TRACE_ID, SPAN_ID,
                TraceFlags.getSampled(), TraceState.getDefault());
        Context context = Context.root().with(Span.wrap(spanContext));

        TraceContextSnapshot snapshot;
        try (Scope ignored = context.makeCurrent()) {
            snapshot = contextProvider.capture();
        }

        assertNotNull(snapshot, "活动 span 必须能读到上下文");
        assertEquals(TRACE_ID, snapshot.traceId(), "traceId 必须与活动 span 一致");
        assertEquals(SPAN_ID, snapshot.spanId(), "spanId 必须与活动 span 一致");
        assertNull(snapshot.segmentId(), "OpenTelemetry 没有 segment 概念，不得伪造");
    }

    @Test
    void returnsNullWhenNoSpanIsActive() {
        TraceContextProvider contextProvider = ServiceProvider.of(TraceContextProvider.class)
                .getExtension("opentelemetry");
        assertNotNull(contextProvider);

        try (Scope ignored = Context.root().makeCurrent()) {
            assertNull(contextProvider.capture(), "无活动 span 时必须返回 null，而不是空 ID");
        }
    }

    @Test
    void bothProvidersAreRegistered() {
        java.util.Set<String> names = ServiceProvider.of(TraceContextProvider.class).getExtensions();
        assertTrue(names.contains("OPENTELEMETRY"), "注册表必须含 OPENTELEMETRY，实际 " + names);
        assertTrue(names.contains("SKYWALKING"), "注册表必须含 SKYWALKING，实际 " + names);
        assertNotNull(ServiceProvider.of(TraceContextProvider.class).getExtension("skywalking"),
                "skywalking 实现必须能从 SPI 索引取到（真实捕获需 SkyWalking agent 上下文，未实测）");
        assertNull(ServiceProvider.of(TraceContextProvider.class).getExtension("no-such-provider"),
                "未知实现必须返回 null");
    }
}
