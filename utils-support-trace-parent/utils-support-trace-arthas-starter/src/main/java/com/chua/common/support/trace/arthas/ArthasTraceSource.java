package com.chua.common.support.trace.arthas;

import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.trace.TraceContext;
import com.chua.common.support.trace.TraceSource;
import org.slf4j.MDC;

/**
 * Arthas 数据来源（{@code arthas}）。
 *
 * <p>Arthas 目前不提供稳定的「全局 traceId」公开 API，其诊断上下文是命令级的，
 * 因此本实现按以下顺序取标识，并且只在 Arthas 核心类存在时才算可用：</p>
 * <ol>
 *   <li>反射读取候选类上的 {@code getTraceId()/getSpanId()}（Arthas 演进版本若有此类即可直接接入，探测多个候选 FQN）；</li>
 *   <li>回退读 MDC 中的 {@code traceId}/{@code spanId}（Arthas 脚本或 appender 常写入 MDC）；</li>
 *   <li>再回退读系统属性 {@code arthas.traceId} / {@code arthas.spanId}。</li>
 * </ol>
 *
 * <p><b>状态</b>：本机未安装 Arthas，反射路径未实测；MDC/系统属性路径与
 * {@code TraceSource} 契约由门户测试覆盖。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("arthas")
public class ArthasTraceSource implements TraceSource {

    /**
     * Arthas 核心类（判定是否装/挂载了 Arthas）
     */
    private static final String CORE = "com.taobao.arthas.core.shell.ShellServer";

    /**
     * 候选上下文类（不同 Arthas 版本/定制版可能提供）
     */
    private static final String[] CANDIDATES = {
            "com.taobao.arthas.core.advisor.ArthasTraceContext",
            "com.taobao.arthas.core.trace.ArthasTraceContext",
            "com.taobao.arthas.core.util.ArthasTraceContext"
    };

    /**
     * 系统属性键：traceId
     */
    public static final String PROP_TRACE_ID = "arthas.traceId";

    /**
     * 系统属性键：spanId
     */
    public static final String PROP_SPAN_ID = "arthas.spanId";

    /**
     * 入口类缓存（-1 未探测，0 不存在，1 存在）
     */
    private static volatile int present = -1;

    @Override
    public String name() {
        return "arthas";
    }

    @Override
    public boolean available() {
        int cached = present;
        if (cached >= 0) {
            return cached == 1;
        }
        synchronized (ArthasTraceSource.class) {
            if (present >= 0) {
                return present == 1;
            }
            present = ReflectUtils.forName(CORE) != null ? 1 : 0;
            return present == 1;
        }
    }

    @Override
    public TraceContext current() {
        if (!available()) {
            return null;
        }
        TraceContext fromReflection = fromCandidates();
        if (fromReflection != null) {
            return fromReflection;
        }
        String traceId = MDC.get("traceId");
        String spanId = MDC.get("spanId");
        if (traceId == null || traceId.isBlank()) {
            traceId = System.getProperty(PROP_TRACE_ID);
            spanId = System.getProperty(PROP_SPAN_ID);
        }
        if (traceId == null || traceId.isBlank()) {
            return null;
        }
        return new TraceContext(traceId, null,
                spanId == null || spanId.isBlank() ? traceId : spanId, null, "arthas", true);
    }

    /**
     * 反射尝试候选上下文类。
     *
     * @return 上下文或 {@code null}
     */
    private static TraceContext fromCandidates() {
        for (String candidate : CANDIDATES) {
            Class<?> type = ReflectUtils.forName(candidate);
            if (type == null) {
                continue;
            }
            Object traceId = ReflectUtils.invokeStatic(type, "getTraceId", Object.class);
            if (traceId == null || traceId.toString().isBlank()) {
                continue;
            }
            Object spanId = ReflectUtils.invokeStatic(type, "getSpanId", Object.class);
            return new TraceContext(traceId.toString(), null,
                    spanId == null || spanId.toString().isBlank() ? traceId.toString() : spanId.toString(),
                    null, "arthas", true);
        }
        return null;
    }
}
