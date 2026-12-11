package com.chua.opentelemetry.support.otlp;

import java.util.List;

/**
 * 一条待导出的 OTLP 日志记录（与 {@code OtnlLogRecord} 同构，去掉展示无关字段）。
 *
 * <p>{@code traceId} / {@code spanId} 为空表示这条日志没有落在任何链路里；
 * 有值时即可与 {@code /v1/traces} 的 Span 对上，形成「日志 → 链路」的关联。</p>
 *
 * @param timestamp   毫秒时间戳
 * @param level       级别（INFO / WARN / ERROR …）
 * @param loggerName  日志器名（通常是类名）
 * @param message     正文
 * @param traceId     关联链路 ID，可空
 * @param spanId      关联 Span ID，可空
 * @param serviceName 服务名
 * @param instanceName 实例名
 * @param endpointName 端点名（可空）
 * @param attributes  附加标签（key/value），导出为 OTLP attributes
 * @author CH
 * @since 4.0.0.51
 */
public record OtlpLogData(long timestamp,
                          String level,
                          String loggerName,
                          String message,
                          String traceId,
                          String spanId,
                          String serviceName,
                          String instanceName,
                          String endpointName,
                          List<KeyValue> attributes) {

    /**
     * 紧凑构造器：集合字段做防御性拷贝。
     */
    public OtlpLogData {
        attributes = attributes == null ? List.of() : List.copyOf(attributes);
    }

    /**
     * 是否关联到链路。
     *
     * @return 有 traceId 返回 true
     */
    public boolean correlated() {
        return traceId != null && !traceId.isBlank();
    }

    /**
     * 一个 OTLP 属性。
     *
     * @param key   键
     * @param value 值
     */
    public record KeyValue(String key, String value) {
    }
}
