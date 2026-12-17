package com.chua.common.support.trace.query;

import java.util.List;

/**
 * 链路查询 SPI：记录链路节点并提供两种读法——**按 traceId 看链路**与**按时间看最近记录**。
 *
 * <p>实现按名称注册（{@code META-INF/extensions/com.chua.common.support.trace.query.TraceQuery}），
 * 默认实现 {@link MemoryTraceQuery}（进程内有界环形缓冲）。需要跨进程/落库查询时新增实现
 * （如写 logger 的 KV 存储或 APM 后端），门户 {@link TraceQueries} 按优先级取用。</p>
 *
 * <p>写路径要求 O(1) 且不阻塞业务线程；查询路径只读快照，不得返回内部可变集合。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface TraceQuery {

    /**
     * 实现名（小写，如 {@code memory}）。
     *
     * @return 名称
     */
    default String name() {
        return "memory";
    }

    /**
     * 追加一条链路记录（同一 span 结束时再调用一次，由实现按 {@code spanId} 覆盖）。
     *
     * @param span 记录，不可为 {@code null}
     */
    void record(TraceSpan span);

    /**
     * 按 traceId 取链路：同一链路的全部节点，按开始时刻升序。
     *
     * @param traceId 链路标识
     * @return 节点列表；无记录返回空列表
     */
    List<TraceSpan> spans(String traceId);

    /**
     * 最近的记录（跨链路），按开始时刻降序。
     *
     * @param limit 上限，&lt;1 视为 1
     * @return 记录列表
     */
    List<TraceSpan> recent(int limit);

    /**
     * 最近出现过的 traceId（去重，按最近一条记录的时间降序）。
     *
     * @param limit 上限，&lt;1 视为 1
     * @return 链路标识列表
     */
    List<String> traceIds(int limit);

    /**
     * 清空实现内的全部记录（治理/排障用）。
     */
    void clear();

    /**
     * 检索（默认实现基于 {@link #recent(int)} 过滤；有索引的存储应覆写为下推查询）。
     *
     * @param filter 条件，{@code null} 等价于「取最近 200 条」
     * @return 命中的记录（最近优先）
     */
    default List<TraceSpan> search(TraceQueryFilter filter) {
        TraceQueryFilter condition = filter == null
                ? new TraceQueryFilter(null, null, null, null, null, null, null, 200) : filter;
        List<TraceSpan> result = new java.util.ArrayList<>();
        for (TraceSpan span : recent(Math.max(condition.limit() * 8, 1000))) {
            if (condition.matches(span)) {
                result.add(span);
                if (result.size() >= condition.limit()) {
                    break;
                }
            }
        }
        return List.copyOf(result);
    }

    /**
     * 服务链路图谱（本地视角）：按 {@code service → peer} 聚合最近记录形成关系边。     *
     * <p>来源取节点属性 {@code service}（缺省 {@code local}），目标取属性 {@code peer}
     * （缺省节点名称）。默认实现只基于 {@link #recent(int)} 计算，因此任何存储实现都自动具备该能力；
     * 有索引的存储可覆写为更高效实现。</p>
     *
     * @param limit 参与聚合的最大记录数（跨链路，最近优先），&lt;1 视为 1000
     * @return 关系边列表（按调用次数降序）
     */
    default List<TraceEdge> topology(int limit) {
        int window = limit < 1 ? 1000 : limit;
        java.util.Map<String, long[]> counters = new java.util.LinkedHashMap<>();
        java.util.Map<String, long[]> costs = new java.util.LinkedHashMap<>();
        java.util.Map<String, Long> lastSeen = new java.util.LinkedHashMap<>();
        for (TraceSpan span : recent(window)) {
            String from = span.attributes().getOrDefault("service", "local");
            String to = span.attributes().getOrDefault("peer", span.name());
            String key = from + "\u0000" + to;
            long[] counter = counters.computeIfAbsent(key, k -> new long[2]);
            counter[0]++;
            if (span.error()) {
                counter[1]++;
            }
            if (span.finished()) {
                long[] cost = costs.computeIfAbsent(key, k -> new long[2]);
                cost[0] += span.costMillis();
                cost[1]++;
            }
            Long previous = lastSeen.get(key);
            lastSeen.put(key, previous == null ? span.startTime() : Math.max(previous, span.startTime()));
        }
        List<TraceEdge> edges = new java.util.ArrayList<>(counters.size());
        counters.forEach((key, counter) -> {
            String[] parts = key.split("\u0000", 2);
            long[] cost = costs.get(key);
            long avg = cost == null || cost[1] == 0 ? -1L : cost[0] / cost[1];
            edges.add(new TraceEdge(parts[0], parts[1], counter[0], counter[1], avg, lastSeen.get(key)));
        });
        edges.sort((left, right) -> right.calls() == left.calls()
                ? Long.compare(right.lastSeen(), left.lastSeen())
                : Long.compare(right.calls(), left.calls()));
        return List.copyOf(edges);
    }
}
