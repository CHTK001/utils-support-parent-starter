package com.chua.common.support.trace;

import com.chua.common.support.concurrent.threadflow.ThreadFlow;
import com.chua.common.support.concurrent.threadflow.ThreadFlowResult;
import com.chua.common.support.concurrent.threadflow.ThreadTraceHook;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 追踪门户的口碑测试：全局唯一 traceId、上下文绑定、跨进程传递、SPI 来源与门面集成。
 *
 * <p>挂在调用方真正使用的门户类型 {@link TraceFlow} 上，不单独测内部实现类。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class TraceFlowPortalTest {

    @AfterEach
    void cleanup() {
        TraceFlow.detach();
    }

    @Test
    void startGeneratesGloballyUniqueTraceIdAndBindsThread() {
        TraceContext context = TraceFlow.start();
        assertEquals(32, context.traceId().length(), "traceId 应为 32 位十六进制，实际=" + context.traceId());
        assertTrue(context.traceId().matches("[0-9a-f]{32}"), "traceId 应只含小写十六进制");
        assertEquals(16, context.spanId().length(), "spanId 应为 16 位十六进制");
        assertEquals(TraceFlow.LOCAL, context.source(), "自建链路来源应为 local");

        TraceFlow.attach(context);
        assertEquals(context.traceId(), TraceFlow.traceId(), "绑定后当前线程应读到同一 traceId");
        assertEquals(context.traceId(), TraceFlow.current().traceId());

        TraceFlow.detach();
        assertNull(TraceFlow.traceId(), "解绑后当前线程应无链路");
    }

    @Test
    void twoIndependentTracesNeverShareIds() {
        String first = TraceFlow.start().traceId();
        String second = TraceFlow.start().traceId();
        assertNotEquals(first, second, "两次开启链路必须得到不同 traceId");
    }

    @Test
    void childKeepsTraceIdAndLinksParentSpan() {
        TraceContext root = TraceFlow.start();
        TraceContext child = TraceFlow.child(root);
        assertEquals(root.traceId(), child.traceId(), "子节点必须沿用链路标识");
        assertNotEquals(root.spanId(), child.spanId(), "子节点必须有独立 spanId");
        assertEquals(root.spanId(), child.parentSpanId(), "子节点应记录父 spanId");
    }

    @Test
    void w3cHeaderRoundTripsThroughPortal() {
        TraceContext context = TraceFlow.start();
        TraceFlow.attach(context);
        String header = TraceFlow.injectHeader();
        assertNotNull(header, "有链路时应产出 traceparent");
        assertTrue(header.startsWith("00-"), "应为 W3C 版本 00，实际=" + header);

        TraceContext parsed = TraceFlow.extract(header);
        assertNotNull(parsed, "应能解析自己产出的头");
        assertEquals(context.traceId(), parsed.traceId());
        assertEquals(context.spanId(), parsed.spanId());
        assertTrue(parsed.sampled(), "生产的头应标记为采样");

        Map<String, String> carrier = new java.util.LinkedHashMap<>();
        assertTrue(TraceFlow.inject(carrier), "应能写入载体");
        assertEquals(context.traceId(), TraceFlow.extract(carrier).traceId());
    }

    @Test
    void parsersCoverW3cKeyValueAndSkywalking() {
        TraceContext w3c = TraceFlow.extract(
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
        assertNotNull(w3c, "W3C 头应可解析");
        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", w3c.traceId());

        TraceContext kv = TraceFlow.extract("traceId=abc123;spanId=def456;segmentId=seg1");
        assertNotNull(kv, "KV 载体应可解析");
        assertEquals("abc123", kv.traceId());
        assertEquals("def456", kv.spanId());
        assertEquals("seg1", kv.segmentId());

        TraceContext sw = TraceFlow.extract("[TID:1a2b3c.4d5e6f.7g8h9i] [SID:0a1b2c]");
        assertNotNull(sw, "SkyWalking 日志形态应可解析");
        assertEquals("1a2b3c.4d5e6f.7g8h9i", sw.traceId());
        assertEquals("0a1b2c", sw.spanId());

        assertNull(TraceFlow.extract("not-a-trace"), "无关文本不应解析出链路");
    }

    @Test
    void convertersNormalizeAndRoundTrip() {
        TraceConverter hex = TraceFlow.converter("hex");
        assertEquals("ab12cd", hex.traceIdToWire("AB-12.CD"), "hex 转化器应去分隔符并转小写");

        TraceConverter base64 = TraceFlow.converter("base64");
        String wire = base64.traceIdToWire("4bf92f3577b34da6a3ce929d0e0e4736");
        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", base64.traceIdFromWire(wire),
                "base64 转化器应可往返");

        assertEquals("raw", TraceFlow.converter("no-such-converter").traceIdToWire("raw"),
                "未注册的转化器应回退恒等");
    }

    @Test
    void sourcesListExposesRegisteredDataSource() {
        java.util.List<String> sources = TraceFlow.sources();
        assertTrue(sources.contains("flow"), "内置 flow 来源应可用，实际=" + sources);
        assertNotNull(TraceFlow.fromSource("flow"), "应能按名取到 flow 来源");
        assertNull(TraceFlow.fromSource("no-such-source"), "未注册来源应返回 null");
    }

    @Test
    void threadTraceHookBridgesContextAcrossThreads() throws Exception {
        ThreadTraceHook hook = ServiceProvider.of(ThreadTraceHook.class).getPriority();
        assertNotNull(hook, "追踪透传钩子应已注册");

        assertNull(hook.capture(), "无链路时快照应为 null");
        TraceContext context = TraceFlow.start();
        TraceFlow.attach(context);
        Object snapshot = hook.capture();
        assertNotNull(snapshot, "有链路时应产出快照");

        AtomicReference<String> seen = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            hook.restore(snapshot);
            try {
                seen.set(TraceFlow.traceId());
            } finally {
                hook.detach();
            }
        });
        worker.start();
        worker.join();
        assertEquals(context.traceId(), seen.get(), "执行线程应看到提交线程的 traceId");
    }

    @Test
    void threadFlowTasksInheritTraceAndCanOptOut() throws Exception {
        TraceContext context = TraceFlow.start();
        TraceFlow.attach(context);

        ThreadFlowResult<Object> inherited = ThreadFlow.of("trace-inherit")
                .executorType(com.chua.common.support.concurrent.threadflow.ThreadExecutorType.VIRTUAL)
                .addCallable(TraceFlow::traceId)
                .executeSync();
        assertEquals(context.traceId(), inherited.firstResult(), "任务应继承提交线程链路");

        ThreadFlowResult<Object> optedOut = ThreadFlow.of("trace-optout")
                .executorType(com.chua.common.support.concurrent.threadflow.ThreadExecutorType.VIRTUAL)
                .trace(false)
                .addCallable(TraceFlow::traceId)
                .executeSync();
        assertNull(optedOut.firstResult(), "关闭透传后任务不应看到链路");
        assertFalse(optedOut.getResults().contains(context.traceId()));
    }
}
