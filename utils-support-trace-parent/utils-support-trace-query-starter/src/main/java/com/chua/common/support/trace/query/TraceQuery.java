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
}
