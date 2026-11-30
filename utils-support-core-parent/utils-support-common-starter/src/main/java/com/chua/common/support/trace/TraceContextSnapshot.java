package com.chua.common.support.trace;

/**
 * Immutable identifiers for one active distributed span.
 *
 * @param traceId   trace identifier
 * @param segmentId segment identifier
 * @param spanId    span identifier
 */
public record TraceContextSnapshot(String traceId, String segmentId, String spanId) {

    /** Reject incomplete identifiers so values from different spans cannot be combined. */
    public TraceContextSnapshot {
        if (traceId == null || traceId.isBlank() || segmentId == null || segmentId.isBlank()
                || spanId == null || spanId.isBlank()) {
            throw new IllegalArgumentException("Trace context identifiers must be non-blank");
        }
    }
}
