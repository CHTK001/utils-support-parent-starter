package com.chua.common.support.trace.skywalking;

import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.trace.TraceContext;
import com.chua.common.support.trace.TraceSource;

/**
 * SkyWalking 数据来源（{@code skywalking}）：反射读取官方 Toolkit 的
 * {@code org.apache.skywalking.apm.toolkit.trace.TraceContext}。
 *
 * <p>不硬依赖 SkyWalking Agent：类不存在时 {@link #available()} 返回 {@code false}，
 * 门户自动跳过。SkyWalking 的段标识只有它有，故 {@code segmentId} 一并透出。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("skywalking")
public class SkywalkingTraceSource implements TraceSource {

    /**
     * Toolkit 入口类
     */
    private static final String TOOLKIT = "org.apache.skywalking.apm.toolkit.trace.TraceContext";

    /**
     * 入口类缓存（-1 未探测，0 不存在，1 存在）
     */
    private static volatile int present = -1;

    @Override
    public String name() {
        return "skywalking";
    }

    @Override
    public boolean available() {
        int cached = present;
        if (cached >= 0) {
            return cached == 1;
        }
        synchronized (SkywalkingTraceSource.class) {
            if (present >= 0) {
                return present == 1;
            }
            present = ReflectUtils.forName(TOOLKIT) != null ? 1 : 0;
            return present == 1;
        }
    }

    @Override
    public TraceContext current() {
        if (!available()) {
            return null;
        }
        String traceId = call("traceId", String.class);
        if (traceId == null || traceId.isBlank()) {
            return null;
        }
        String spanId = call("spanId", int.class);
        String segmentId = call("segmentId", String.class);
        return new TraceContext(traceId, segmentId,
                spanId == null || spanId.isBlank() ? traceId : spanId, null, "skywalking", true);
    }

    /**
     * 调用 Toolkit 静态方法。
     *
     * <p>MethodHandle 按「精确返回类型 + 参数类型」查找，必须给出真实声明类型。</p>
     *
     * @param method     方法名
     * @param returnType 声明返回类型
     * @return 返回值字符串，失败返回 {@code null}
     */
    private static String call(String method, Class<?> returnType) {
        try {
            Class<?> type = ReflectUtils.forName(TOOLKIT);
            if (type == null) {
                return null;
            }
            Object value = ReflectUtils.invokeStatic(type, method, returnType);
            return value == null ? null : value.toString();
        } catch (Throwable e) {
            return null;
        }
    }
}
