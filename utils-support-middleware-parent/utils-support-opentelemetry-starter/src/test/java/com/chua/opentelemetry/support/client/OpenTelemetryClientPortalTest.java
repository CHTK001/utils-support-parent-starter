package com.chua.opentelemetry.support.client;

import com.chua.opentelemetry.support.otlp.OtlpLogBridge;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link OpenTelemetryClient} scoped 门户测试。
 * <p>
 * 被测能力挂在门户 {@link OpenTelemetryClient#scopeSpan} /
 * {@link OpenTelemetryClient#startScopedSpan} 上：scoped 建出的 Span 必须真的
 * {@code makeCurrent} 到当前线程（子 Span 的父指向它、traceId 延续），且远端父上下文
 * （如从 {@code traceparent} 提取）的 traceId/spanId 必须原样继承。
 * 用真实 SDK + 客户端本地内存查询断言，不 mock 产品逻辑。
 * </p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class OpenTelemetryClientPortalTest {

    private static final String REMOTE_TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String REMOTE_SPAN_ID = "00f067aa0ba902b7";

    @AfterEach
    void tearDown() {
        // 客户端构建会装配日志桥单例，强制收尾避免污染其他用例
        OtlpLogBridge.uninstall();
    }

    @Test
    void scopedSpanInheritsRemoteParentAndCurrentThread() {
        Context remoteParent = Context.root().with(Span.wrap(SpanContext.create(
                REMOTE_TRACE_ID, REMOTE_SPAN_ID, TraceFlags.getSampled(), TraceState.getDefault())));

        try (OpenTelemetryClient client = OpenTelemetryClient.builder()
                .serviceName("scoped-test").build()) {
            Span parent = client.startScopedSpan("scoped.parent", SpanKind.INTERNAL, remoteParent);
            assertEquals(REMOTE_TRACE_ID, parent.getSpanContext().getTraceId(),
                    "scoped Span 必须继承远端父的 traceId");
            try (Scope ignored = parent.makeCurrent()) {
                assertEquals(REMOTE_TRACE_ID, Span.current().getSpanContext().getTraceId(),
                        "makeCurrent 后当前 Span 必须是刚建的 scoped Span");
                assertEquals(parent.getSpanContext().getSpanId(),
                        Span.current().getSpanContext().getSpanId());
                Span child = client.startSpan("scoped.child", SpanKind.INTERNAL);
                child.end();
            }
            parent.end();

            var children = client.spans("scoped.child");
            assertEquals(1, children.size(), "子 Span 应能本地查到");
            assertEquals(REMOTE_TRACE_ID, children.get(0).getTraceId(), "子 Span 应延续远端 traceId");
            assertEquals(parent.getSpanContext().getSpanId(), children.get(0).getParentSpanId(),
                    "scoped 挂载生效时子 Span 的父必须是 scoped Span，不是远端或根");

            var parents = client.spans("scoped.parent");
            assertEquals(1, parents.size());
            assertEquals(REMOTE_SPAN_ID, parents.get(0).getParentSpanId(),
                    "scoped 父 Span 的父必须是传入的远端 spanId");
        }
    }

    @Test
    void scopeSpanAttachesToCurrentThreadContext() {
        try (OpenTelemetryClient client = OpenTelemetryClient.builder()
                .serviceName("scoped-test").build()) {
            Span outer = client.startSpan("scoped.outer", SpanKind.INTERNAL);
            String scopedSpanId;
            try (Scope outerScope = outer.makeCurrent();
                 Scope ignored = client.scopeSpan("scoped.root", SpanKind.INTERNAL, null)) {
                SpanContext current = Span.current().getSpanContext();
                scopedSpanId = current.getSpanId();
                assertTrue(current.isValid(), "scopeSpan 后当前上下文必须是有效 Span");
                assertEquals(outer.getSpanContext().getTraceId(), current.getTraceId(),
                        "未传父上下文时应以当前线程上下文为父（延续 outer 的 traceId）");
                assertNotEquals(outer.getSpanContext().getSpanId(), scopedSpanId,
                        "scopeSpan 建的是新 Span，不得复用 outer 的 spanId");
                Span child = client.startSpan("scoped.child", SpanKind.INTERNAL);
                child.end();
            }
            outer.end();

            var children = client.spans("scoped.child");
            assertEquals(1, children.size());
            assertEquals(scopedSpanId, children.get(0).getParentSpanId(),
                    "scopeSpan 挂载后子 Span 的父必须是 scopeSpan 建的 Span");
            assertEquals(outer.getSpanContext().getTraceId(), children.get(0).getTraceId());
        }
    }
}
