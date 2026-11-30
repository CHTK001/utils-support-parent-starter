package com.chua.common.support.trace;

/**
 * Optional SPI for reading the active distributed trace context on the calling thread.
 */
public interface TraceContextProvider {

    /**
     * Capture the active trace, segment, and span identifiers without network I/O.
     *
     * @return an immutable snapshot, or null when no supported context is active
     */
    TraceContextSnapshot capture();
}
