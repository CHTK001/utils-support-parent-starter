package com.chua.common.support.apm.model;

import com.chua.common.support.apm.OtnlTag;

import java.util.List;

/**
 * 链路中的一个 Span。
 * <p>
 * 字段与 SkyWalking {@code Span} 对齐：{@code parentSpanId} 为空表示根 Span，
 * 段内父节点使用 {@code segmentId + parentSpanId}，跨段关系使用 {@code refs}。
 * </p>
 *
 * @param traceId      链路 ID
 * @param segmentId    段 ID（同一进程内的一段调用）
 * @param spanId       Span ID
 * @param parentSpanId 父 Span ID，根 Span 为 null/空；0 是合法父 Span ID
 * @param serviceName  所属服务
 * @param instanceName 所属实例
 * @param endpointName 端点名/操作名
 * @param layer        分层（HTTP / RPC_FRAMEWORK / DB / CACHE / MQ …）
 * @param type         类型（Entry / Exit / Local）
 * @param component    组件名（spring-mvc / mysql / redis …）
 * @param peer         对端地址（出口 Span 才有）
 * @param startTime    起始毫秒戳
 * @param endTime      结束毫秒戳
 * @param durationMs   耗时毫秒
 * @param error        是否错误
 * @param tags         标签
 * @param logs         日志事件（时间 + 标签）
 * @param refs         跨段/跨线程父节点引用；未提供时为空列表
 * @author CH
 * @since 4.0.0.51
 */
public record OtnlSpan(String traceId,
                       String segmentId,
                       String spanId,
                       String parentSpanId,
                       String serviceName,
                       String instanceName,
                       String endpointName,
                       String layer,
                       String type,
                       String component,
                       String peer,
                       long startTime,
                       long endTime,
                       long durationMs,
                       boolean error,
                       List<OtnlTag> tags,
                       List<OtnlSpanLog> logs,
                       List<OtnlSpanRef> refs) {

    public OtnlSpan {
        tags = tags == null ? List.of() : List.copyOf(tags);
        logs = logs == null ? List.of() : List.copyOf(logs);
        refs = refs == null ? List.of() : List.copyOf(refs);
    }

    /** 保留原 17 参数构造器，兼容未提供跨段引用的引擎。 */
    public OtnlSpan(String traceId, String segmentId, String spanId, String parentSpanId,
                    String serviceName, String instanceName, String endpointName,
                    String layer, String type, String component, String peer,
                    long startTime, long endTime, long durationMs, boolean error,
                    List<OtnlTag> tags, List<OtnlSpanLog> logs) {
        this(traceId, segmentId, spanId, parentSpanId, serviceName, instanceName, endpointName,
                layer, type, component, peer, startTime, endTime, durationMs, error, tags, logs, List.of());
    }

    /** 跨段父引用；保留 traceId，避免将跨链路引用错误连到当前链路。 */
    public record OtnlSpanRef(String traceId, String parentSegmentId, String parentSpanId, String type) {
    }

    /**
     * Span 日志事件
     *
     * @param time 毫秒戳
     * @param tags 标签（通常是 event=error / message=… / stack=…）
     * @author CH
     * @since 4.0.0.51
     */
    public record OtnlSpanLog(long time, List<OtnlTag> tags) {
        public OtnlSpanLog {
            tags = tags == null ? List.of() : List.copyOf(tags);
        }
    }
}
