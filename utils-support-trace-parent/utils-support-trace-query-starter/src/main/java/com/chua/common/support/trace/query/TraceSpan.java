package com.chua.common.support.trace.query;

import java.util.Map;

/**
 * 一条链路记录（不可变值对象）：一个 span 的完整快照，供「按 traceId 看链路」与「按时间看最近记录」共用。
 *
 * <p>字段与门户 {@code TraceContext} 对齐（{@code traceId}/{@code spanId}/{@code parentSpanId}），
 * 额外带上业务名称、起止时刻与异常标记；{@code attributes} 为只读扩展位（如 SQL、URL、状态码）。</p>
 *
 * @param traceId      链路标识，非空
 * @param spanId       节点标识，非空
 * @param parentSpanId 父节点标识，根节点为 {@code null}
 * @param name         业务名称（如 {@code "UserService#load"}），非空
 * @param source       来源（{@code local} / {@code mdc} / {@code skywalking} / {@code opentelemetry} …）
 * @param startTime    开始时刻（毫秒时间戳）
 * @param endTime      结束时刻（毫秒时间戳），未结束为 0
 * @param error        是否异常结束
 * @param attributes   只读扩展属性，可为空 Map
 * @author CH
 * @since 4.0.0.51
 */
public record TraceSpan(String traceId, String spanId, String parentSpanId, String name, String source,
                        long startTime, long endTime, boolean error, Map<String, String> attributes) {

    /**
     * 规范化入参：标识与名称为必填，属性做防御性拷贝。
     */
    public TraceSpan {
        if (traceId == null || traceId.isBlank()) {
            throw new IllegalArgumentException("traceId 不能为空");
        }
        if (spanId == null || spanId.isBlank()) {
            throw new IllegalArgumentException("spanId 不能为空");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("span 名称不能为空");
        }
        attributes = attributes == null || attributes.isEmpty() ? Map.of() : Map.copyOf(attributes);
    }

    /**
     * 是否已结束。
     *
     * @return 结束时刻 &gt; 0 返回 {@code true}
     */
    public boolean finished() {
        return endTime > 0L;
    }

    /**
     * 耗时（毫秒）；未结束返回 -1。
     *
     * @return 耗时毫秒或 -1
     */
    public long costMillis() {
        return finished() ? Math.max(0L, endTime - startTime) : -1L;
    }

    /**
     * 结束该记录（不可变类型，返回新实例）。
     *
     * @param endTime 结束时刻
     * @param error   是否异常结束
     * @return 结束后的记录
     */
    public TraceSpan finish(long endTime, boolean error) {
        return new TraceSpan(traceId, spanId, parentSpanId, name, source, startTime,
                endTime <= 0L ? System.currentTimeMillis() : endTime, error, attributes);
    }

    /**
     * 埋点类名（来自属性 {@code class}）。
     *
     * @return 类名，未记录返回 {@code null}
     */
    public String className() {
        return attributes.get("class");
    }

    /**
     * 埋点方法名（来自属性 {@code method}）。
     *
     * @return 方法名，未记录返回 {@code null}
     */
    public String methodName() {
        return attributes.get("method");
    }

    /**
     * 进程号（来自属性 {@code pid}）。
     *
     * @return 进程号，未记录返回 {@code null}
     */
    public String pid() {
        return attributes.get("pid");
    }

    /**
     * 线程名（来自属性 {@code thread}）。
     *
     * @return 线程名，未记录返回 {@code null}
     */
    public String thread() {
        return attributes.get("thread");
    }

    /**
     * 下游目标（来自属性 {@code peer}），用于服务链路图谱。
     *
     * @return 目标，未记录返回 {@code null}
     */
    public String peer() {
        return attributes.get("peer");
    }
}
