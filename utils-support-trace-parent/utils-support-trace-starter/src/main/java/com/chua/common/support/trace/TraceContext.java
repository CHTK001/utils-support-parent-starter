package com.chua.common.support.trace;

/**
 * 一次追踪上下文（不可变值对象）：一条链路内的 traceId 与该节点的 spanId。
 *
 * <p>与既有的 {@link TraceContextSnapshot} 关系：Snapshot 是「只读快照」（供日志写入），
 * 本类型是「门户上下文」，额外携带父节点、采样标志与来源名，并支持派生下一个 span。</p>
 *
 * @param traceId      链路标识，全局唯一、非空
 * @param segmentId    段标识，仅 SkyWalking 有；无段概念的实现为 {@code null}
 * @param spanId       当前节点标识，非空
 * @param parentSpanId 父节点标识，根节点为 {@code null}
 * @param source       数据来源名（mdc/arthas/skywalking/opentelemetry），自建链路为 {@code local}
 * @param sampled      是否采样
 * @author CH
 * @since 4.0.0.51
 */
public record TraceContext(String traceId, String segmentId, String spanId, String parentSpanId,
                           String source, boolean sampled) {

    /**
     * 规范化入参：traceId/spanId 必填，空白段标识与父节点归一为 {@code null}。
     */
    public TraceContext {
        if (traceId == null || traceId.isBlank()) {
            throw new IllegalArgumentException("traceId 不能为空");
        }
        if (spanId == null || spanId.isBlank()) {
            throw new IllegalArgumentException("spanId 不能为空");
        }
        segmentId = segmentId == null || segmentId.isBlank() ? null : segmentId;
        parentSpanId = parentSpanId == null || parentSpanId.isBlank() ? null : parentSpanId;
    }

    /**
     * 以当前节点为父，派生同一链路的子节点。
     *
     * @param childSpanId 子节点标识
     * @return 子上下文
     */
    public TraceContext child(String childSpanId) {
        return new TraceContext(traceId, segmentId, childSpanId, spanId, source, sampled);
    }

    /**
     * 转为日志用的只读快照。
     *
     * @return 快照
     */
    public TraceContextSnapshot snapshot() {
        return new TraceContextSnapshot(traceId, segmentId, spanId);
    }
}
