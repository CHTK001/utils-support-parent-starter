package com.chua.common.support.trace;

/**
 * 只读链路快照（不可变值对象）。
 *
 * <p>{@code segmentId} 可选：只有按实例划分段的追踪体系（SkyWalking）才有该字段；
 * 没有段概念的实现（OpenTelemetry 的 span 由 {@code traceId} + {@code spanId} 唯一标识）
 * 留 {@code null}，不伪造。</p>
 *
 * @param traceId   链路标识，必填
 * @param segmentId 段标识，无段概念时为 {@code null}
 * @param spanId    节点标识，必填
 * @author CH
 * @since 4.0.0.51
 */
public record TraceContextSnapshot(String traceId, String segmentId, String spanId) {

    /**
     * 拒绝不完整的标识，避免把不同 span 的值拼在一起。
     */
    public TraceContextSnapshot {
        if (traceId == null || traceId.isBlank()) {
            throw new IllegalArgumentException("Trace identifier must be non-blank");
        }
        if (spanId == null || spanId.isBlank()) {
            throw new IllegalArgumentException("Span identifier must be non-blank");
        }
        segmentId = segmentId == null || segmentId.isBlank() ? null : segmentId;
    }
}
