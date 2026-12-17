package com.chua.common.support.trace.query;

import com.chua.common.support.trace.TraceFlow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 链路查询门户测试：埋点 → 按 traceId 看链路 → 按时间看最近记录。
 *
 * <p>全部经 {@link TraceQueries} 与 {@link TraceFlow} 的门面断言，不直接操作实现类。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class TraceQueryPortalTest {

    @BeforeEach
    void setUp() {
        TraceQueries.reset();
        TraceQueries.clear();
    }

    @AfterEach
    void cleanup() {
        TraceQueries.clear();
        TraceFlow.detach();
    }

    @Test
    void nestedSpansFormOneTraceAndRestoreContext() {
        AtomicReference<String> traceId = new AtomicReference<>();
        AtomicReference<String> innerTraceId = new AtomicReference<>();

        TraceQueries.span("outer", () -> {
            traceId.set(TraceFlow.traceId());
            TraceQueries.span("inner", () -> innerTraceId.set(TraceFlow.traceId()));
            assertEquals(traceId.get(), TraceFlow.traceId(), "内层 span 结束后应还原到外层上下文");
        });

        assertEquals(traceId.get(), innerTraceId.get(), "嵌套 span 必须同一条链路");
        List<TraceSpan> spans = TraceQueries.spans(traceId.get());
        assertEquals(2, spans.size(), "同一条链路应有 2 个节点，实际=" + spans);
        assertEquals("outer", spans.get(0).name(), "按开始时刻升序，首个是外层");
        assertEquals("inner", spans.get(1).name());
        assertEquals(spans.get(0).spanId(), spans.get(1).parentSpanId(), "内层应记录父 spanId");
        assertTrue(spans.get(0).finished() && spans.get(0).costMillis() >= 0, "节点应带起止时刻");
        assertFalse(spans.get(0).error(), "正常结束不应标记异常");
        assertNull(TraceFlow.traceId(), "最外层结束后必须解绑上下文");
    }

    @Test
    void failedSpanIsMarkedAndContextRestored() {
        assertThrows(IllegalStateException.class, () -> TraceQueries.span("boom", (java.util.function.Supplier<Object>) () -> {
            throw new IllegalStateException("boom");
        }));

        List<TraceSpan> recent = TraceQueries.recent(1);
        assertEquals(1, recent.size());
        assertEquals("boom", recent.get(0).name());
        assertTrue(recent.get(0).error(), "异常结束必须标记 error");
        assertNull(TraceFlow.traceId(), "异常路径同样要解绑上下文");
    }

    @Test
    void recentAndTraceIdsAreNewestFirstAndLimited() {
        TraceQueries.span("first", () -> {
        });
        String second = TraceQueries.span("second", () ->
                TraceFlow.traceId());

        List<TraceSpan> recent = TraceQueries.recent(2);
        assertEquals(2, recent.size(), "应能看到两条记录");
        assertEquals("second", recent.get(0).name(), "最近记录按时间降序");

        List<String> traceIds = TraceQueries.traceIds(1);
        assertEquals(1, traceIds.size(), "limit 应生效");
        assertEquals(second, traceIds.get(0), "最近链路应排在首位");

        assertEquals(1, TraceQueries.recent(0).size(), "limit<1 视为 1");
        assertTrue(TraceQueries.spans("no-such-trace").isEmpty(), "未知链路返回空列表");
    }

    @Test
    void clearEmptiesStore() {
        TraceQueries.span("one", () -> {
        });
        assertFalse(TraceQueries.recent(10).isEmpty());
        TraceQueries.clear();
        assertTrue(TraceQueries.recent(10).isEmpty(), "清空后不应再有记录");
    }

    @Test
    void topologyBuildsLocalSourceTargetEdges() {
        TraceQueries.span("SELECT", "db:mysql", () -> {
        });
        TraceQueries.span("SELECT", "db:mysql", () -> {
        });
        assertThrows(IllegalStateException.class, () -> TraceQueries.span("SELECT", "db:mysql",
                (java.util.function.Supplier<Object>) () -> {
                    throw new IllegalStateException("boom");
                }));
        TraceQueries.span("GET", "redis", () -> {
        });

        List<TraceEdge> edges = TraceQueries.topology(100);
        assertEquals(2, edges.size(), "应聚合出两条关系边，实际=" + edges);
        TraceEdge db = edges.get(0);
        assertEquals("local", db.from(), "来源缺省为 local");
        assertEquals("db:mysql", db.to());
        assertEquals(3, db.calls(), "db 边应聚合 3 次调用");
        assertEquals(1, db.errors(), "其中 1 次异常");
        assertTrue(db.errorRate() > 0.3D && db.errorRate() < 0.34D, "错误率应约 1/3，实际=" + db.errorRate());
        assertEquals("redis", edges.get(1).to(), "按调用次数降序，redis 在后");
    }

    @Test
    void topologyFallsBackToSpanNameWhenPeerMissing() {
        TraceQueries.span("localOnly", () -> {
        });
        List<TraceEdge> edges = TraceQueries.topology(10);
        assertEquals(1, edges.size(), "实际=" + edges);
        assertEquals("localOnly", edges.get(0).to(), "无 peer 属性时目标回落为节点名称");
        assertTrue(edges.get(0).avgCostMillis() >= 0, "已结束节点应能算出平均耗时");
    }

    @Test
    void searchFiltersByTraceServiceNameAndError() {
        TraceQueries.span("SELECT users", "db:mysql", () -> {
        });
        TraceQueries.span("GET cache", "redis", () -> {
        });
        assertThrows(IllegalStateException.class, () -> TraceQueries.span("Failing call", "db:mysql",
                (java.util.function.Supplier<Object>) () -> {
                    throw new IllegalStateException("boom");
                }));

        assertEquals(3, TraceQueries.search(null).size(), "空条件应返回全部记录");
        assertEquals(1, TraceQueries.search(new TraceQueryFilter(null, null, "select", null, null, null, null, 10)).size(),
                "名称包含检索应命中 1 条");
        assertEquals(1, TraceQueries.search(TraceQueryFilter.errors(10)).size(), "只取异常应命中 1 条");

        List<TraceSpan> all = TraceQueries.search(new TraceQueryFilter(null, null, null, null, null, null, null, 10));
        String traceId = all.get(0).traceId();
        List<TraceSpan> byTrace = TraceQueries.search(TraceQueryFilter.traceId(traceId));
        assertEquals(1, byTrace.size(), "按 traceId 检索应命中该链路");
        assertEquals(traceId, byTrace.get(0).traceId());
    }

    @Test
    void recordedSpansCarryClassMethodPidThreadAndPeer() {
        TraceQueries.span("probe", "db:mysql", () -> {
        });
        TraceSpan span = TraceQueries.recent(1).get(0);
        assertEquals(Long.toString(ProcessHandle.current().pid()), span.pid(), "应记录进程号");
        assertNotNull(span.thread(), "应记录线程名");
        assertTrue(span.className() != null && span.className().contains("TraceQueryPortalTest"),
                "应记录埋点类名，实际=" + span.className());
        assertEquals("recordedSpansCarryClassMethodPidThreadAndPeer", span.methodName(),
                "应记录埋点方法名，实际=" + span.methodName());
        assertEquals("db:mysql", span.peer(), "应记录下游目标");
    }

    @Test
    void queryUsesRegisteredSpiImplementation() {
        TraceQuery query = TraceQueries.query();
        assertEquals("memory", query.name(), "默认实现应为 memory");
        assertTrue(TraceQueries.query() == query, "实现应只解析一次并复用（否则记录会丢）");
    }
}
