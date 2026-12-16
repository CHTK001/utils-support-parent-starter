package com.chua.common.support.trace.mdc;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.trace.TraceContext;
import com.chua.common.support.trace.TraceSource;
import org.slf4j.MDC;

/**
 * MDC 数据来源（{@code mdc}）：把门户上下文读写到 SLF4J MDC，供日志模板直接取用。
 *
 * <p>默认键：{@code traceId} / {@code spanId} / {@code segmentId}（空段标识不写入）。
 * 只依赖 {@code slf4j-api}，具体日志实现（logback/log4j2）由宿主提供。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("mdc")
public class MdcTraceSource implements TraceSource {

    /**
     * traceId 键
     */
    public static final String KEY_TRACE_ID = "traceId";

    /**
     * spanId 键
     */
    public static final String KEY_SPAN_ID = "spanId";

    /**
     * segmentId 键
     */
    public static final String KEY_SEGMENT_ID = "segmentId";

    @Override
    public String name() {
        return "mdc";
    }

    @Override
    public boolean available() {
        try {
            // MDC 在任何 slf4j 实现下都可用（NOP 时写入被忽略但不抛错）
            return MDC.getMDCAdapter() != null;
        } catch (Throwable e) {
            return false;
        }
    }

    @Override
    public TraceContext current() {
        String traceId = MDC.get(KEY_TRACE_ID);
        if (traceId == null || traceId.isBlank()) {
            return null;
        }
        String spanId = MDC.get(KEY_SPAN_ID);
        return new TraceContext(traceId, MDC.get(KEY_SEGMENT_ID),
                spanId == null || spanId.isBlank() ? traceId : spanId, null, "mdc", true);
    }

    @Override
    public boolean inject(TraceContext context) {
        if (context == null) {
            return false;
        }
        MDC.put(KEY_TRACE_ID, context.traceId());
        MDC.put(KEY_SPAN_ID, context.spanId());
        if (context.segmentId() != null) {
            MDC.put(KEY_SEGMENT_ID, context.segmentId());
        } else {
            MDC.remove(KEY_SEGMENT_ID);
        }
        return true;
    }

    @Override
    public void clear() {
        MDC.remove(KEY_TRACE_ID);
        MDC.remove(KEY_SPAN_ID);
        MDC.remove(KEY_SEGMENT_ID);
    }
}
