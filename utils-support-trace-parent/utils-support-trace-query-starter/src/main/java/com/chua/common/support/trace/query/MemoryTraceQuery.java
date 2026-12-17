package com.chua.common.support.trace.query;

import com.chua.common.support.spi.annotations.Spi;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 默认链路查询实现（{@code memory}）：进程内有界环形缓冲。
 *
 * <p>容量默认 {@value #DEFAULT_CAPACITY} 条，超出后淘汰最旧的记录；写路径 O(1)（尾部追加 + 按 spanId 覆盖），
 * 读路径加锁返回快照，调用方拿到的是独立列表。**不持久化**，进程重启即丢失——需要留存请另注册实现。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"memory", "default"})
public class MemoryTraceQuery implements TraceQuery {

    /**
     * 默认容量
     */
    public static final int DEFAULT_CAPACITY = 10_000;

    /**
     * 单条记录的最大保留跨度（毫秒），防止超大链路常驻
     */
    private static final int MAX_SPANS_PER_TRACE = 2_000;

    private final int capacity;

    /**
     * 记录表：key=spanId，value=最近一次记录（结束会覆盖开始）
     */
    private final Map<String, TraceSpan> spans = new LinkedHashMap<>();

    private final Object lock = new Object();

    /**
     * 默认容量实例。
     */
    public MemoryTraceQuery() {
        this(DEFAULT_CAPACITY);
    }

    /**
     * 指定容量实例。
     *
     * @param capacity 容量，&lt;1 回退默认
     */
    public MemoryTraceQuery(int capacity) {
        this.capacity = capacity < 1 ? DEFAULT_CAPACITY : capacity;
    }

    @Override
    public String name() {
        return "memory";
    }

    @Override
    public void record(TraceSpan span) {
        if (span == null) {
            return;
        }
        synchronized (lock) {
            spans.remove(span.spanId());
            spans.put(span.spanId(), span);
            while (spans.size() > capacity) {
                String oldest = spans.keySet().iterator().next();
                spans.remove(oldest);
            }
            trimTrace(span.traceId());
        }
    }

    @Override
    public List<TraceSpan> spans(String traceId) {
        if (traceId == null || traceId.isBlank()) {
            return List.of();
        }
        List<TraceSpan> result = new ArrayList<>();
        synchronized (lock) {
            for (TraceSpan span : spans.values()) {
                if (traceId.equals(span.traceId())) {
                    result.add(span);
                }
            }
        }
        // 同一毫秒开始的嵌套节点：外层结束更晚，按结束时刻降序保证父在子前
        result.sort((left, right) -> left.startTime() == right.startTime()
                ? Long.compare(right.endTime(), left.endTime())
                : Long.compare(left.startTime(), right.startTime()));
        return List.copyOf(result);
    }

    @Override
    public List<TraceSpan> recent(int limit) {
        int max = Math.max(1, limit);
        List<TraceSpan> result = new ArrayList<>(Math.min(max, 256));
        synchronized (lock) {
            List<TraceSpan> all = new ArrayList<>(spans.values());
            for (int i = all.size() - 1; i >= 0 && result.size() < max; i--) {
                result.add(all.get(i));
            }
        }
        return List.copyOf(result);
    }

    @Override
    public List<String> traceIds(int limit) {
        int max = Math.max(1, limit);
        List<String> result = new ArrayList<>(Math.min(max, 256));
        synchronized (lock) {
            List<TraceSpan> all = new ArrayList<>(spans.values());
            for (int i = all.size() - 1; i >= 0 && result.size() < max; i--) {
                String traceId = all.get(i).traceId();
                if (!result.contains(traceId)) {
                    result.add(traceId);
                }
            }
        }
        return List.copyOf(result);
    }

    @Override
    public void clear() {
        synchronized (lock) {
            spans.clear();
        }
    }

    /**
     * 单链路节点数封顶：超过上限时淘汰该链路最早的记录（防单条巨型链路占满缓冲）。
     *
     * @param traceId 链路标识
     */
    private void trimTrace(String traceId) {
        int count = 0;
        for (TraceSpan span : spans.values()) {
            if (traceId.equals(span.traceId())) {
                count++;
            }
        }
        if (count <= MAX_SPANS_PER_TRACE) {
            return;
        }
        int toRemove = count - MAX_SPANS_PER_TRACE;
        for (String spanId : new ArrayList<>(spans.keySet())) {
            if (toRemove <= 0) {
                break;
            }
            TraceSpan span = spans.get(spanId);
            if (span != null && traceId.equals(span.traceId())) {
                spans.remove(spanId);
                toRemove--;
            }
        }
    }
}
