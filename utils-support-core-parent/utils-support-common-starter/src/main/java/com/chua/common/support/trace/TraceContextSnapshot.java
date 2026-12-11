package com.chua.common.support.trace;

/**
 * Immutable identifiers for one active distributed span.
 *
 * <p>{@code segmentId} is optional: it only exists in tracing systems that model a
 * per-instance segment (SkyWalking). A provider without that concept (OpenTelemetry,
 * whose span is already identified by {@code traceId} + {@code spanId}) leaves it null
 * instead of inventing one.</p>
 *
 * @param traceId   trace identifier, required
 * @param segmentId segment identifier, null when the backend has no segment concept
 * @param spanId    span identifier, required
 */
public record TraceContextSnapshot(String traceId, String segmentId, String spanId) {

    /** Reject incomplete trace/span identifiers so values from different spans cannot be combined. */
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
