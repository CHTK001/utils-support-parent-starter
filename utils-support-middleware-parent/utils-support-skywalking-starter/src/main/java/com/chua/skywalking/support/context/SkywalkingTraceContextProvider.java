package com.chua.skywalking.support.context;

import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.trace.TraceContextProvider;
import com.chua.common.support.trace.TraceContextSnapshot;

/**
 * Reads the active context from the optional SkyWalking Java Agent toolkit.
 */
@Spi("skywalking")
public class SkywalkingTraceContextProvider implements TraceContextProvider {

    private static final String TRACE_CONTEXT_CLASS = "org.apache.skywalking.apm.toolkit.trace.TraceContext";
    private static final Class<?>[] NO_ARGUMENTS = new Class<?>[0];

    private final Class<?> traceContext = loadTraceContext();

    @Override
    public TraceContextSnapshot capture() {
        if (traceContext == null) {
            return null;
        }
        try {
            String traceId = (String) ReflectUtils.invokeStatic(traceContext, "traceId", String.class, NO_ARGUMENTS);
            String segmentId = (String) ReflectUtils.invokeStatic(traceContext, "segmentId", String.class, NO_ARGUMENTS);
            Integer spanId = (Integer) ReflectUtils.invokeStatic(traceContext, "spanId", int.class, NO_ARGUMENTS);
            if (traceId == null || traceId.isBlank() || segmentId == null || segmentId.isBlank()
                    || spanId == null || spanId < 0) {
                return null;
            }
            return new TraceContextSnapshot(traceId, segmentId, String.valueOf(spanId));
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Load the toolkit through the extension class loader without adding a compile dependency.
     *
     * @return the optional toolkit class
     */
    private static Class<?> loadTraceContext() {
        try {
            return ReflectUtils.forName(TRACE_CONTEXT_CLASS, SkywalkingTraceContextProvider.class.getClassLoader());
        } catch (Throwable ignored) {
            return null;
        }
    }
}
