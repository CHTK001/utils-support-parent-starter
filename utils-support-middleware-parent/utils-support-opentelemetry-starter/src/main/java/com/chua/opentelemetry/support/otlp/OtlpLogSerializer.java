package com.chua.opentelemetry.support.otlp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OTLP/HTTP JSON 日志序列化。
 *
 * <p>字段口径与 {@link OtlpJsonSerializer}（Span）保持一致：{@code resourceLogs →
 * scopeLogs → logRecords}，ID 用十六进制字符串（与 traceId/spanId 的 OTLP/JSON 约定一致）。
 * 只有 {@code traceId} 非空时才写 `traceId`/`spanId` 字段，避免给后端送去全零 ID。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class OtlpLogSerializer {

    /**
     * JSON 序列化器
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 仪器库名
     */
    private static final String SCOPE_NAME = "com.chua.log";

    /**
     * 无参禁止构造
     */
    private OtlpLogSerializer() {
    }

    /**
     * 序列化为 OTLP/JSON 报文。
     *
     * @param logs 日志记录
     * @return UTF-8 报文
     */
    public static byte[] serialize(Collection<OtlpLogData> logs) {
        ObjectNode root = MAPPER.createObjectNode();
        ArrayNode resourceLogs = root.putArray("resourceLogs");
        // 按服务名分组：OTLP 的 resource 是「同一来源」的边界，服务名不同必须分开
        Map<String, List<OtlpLogData>> grouped = new LinkedHashMap<>();
        for (OtlpLogData log : logs) {
            String service = log.serviceName() == null || log.serviceName().isBlank() ? "unknown-service" : log.serviceName();
            grouped.computeIfAbsent(service, key -> new ArrayList<>()).add(log);
        }
        for (Map.Entry<String, List<OtlpLogData>> entry : grouped.entrySet()) {
            ObjectNode resourceLog = resourceLogs.addObject();
            ObjectNode resource = resourceLog.putObject("resource");
            ArrayNode resourceAttributes = resource.putArray("attributes");
            resourceAttributes.add(attribute("service.name", entry.getKey()));
            ObjectNode scopeLog = resourceLog.putArray("scopeLogs").addObject();
            scopeLog.putObject("scope").put("name", SCOPE_NAME);
            ArrayNode records = scopeLog.putArray("logRecords");
            for (OtlpLogData log : entry.getValue()) {
                records.add(logRecord(log));
            }
        }
        return root.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 单条日志记录。
     *
     * @param log 日志
     * @return JSON 节点
     */
    private static ObjectNode logRecord(OtlpLogData log) {
        ObjectNode node = MAPPER.createObjectNode();
        // OTLP 的 timeUnixNano 是 uint64 字符串，毫秒 * 1e6
        node.put("timeUnixNano", String.valueOf(log.timestamp() * 1_000_000L));
        node.put("severityText", log.level() == null || log.level().isBlank() ? "INFO" : log.level());
        node.putObject("body").put("stringValue", log.message() == null ? "" : log.message());
        ArrayNode attributes = node.putArray("attributes");
        attributes.add(attribute("logger.name", log.loggerName() == null ? "" : log.loggerName()));
        if (log.instanceName() != null && !log.instanceName().isBlank()) {
            attributes.add(attribute("service.instance.id", log.instanceName()));
        }
        if (log.endpointName() != null && !log.endpointName().isBlank()) {
            attributes.add(attribute("http.route", log.endpointName()));
        }
        for (OtlpLogData.KeyValue kv : log.attributes()) {
            if (kv != null && kv.key() != null) {
                attributes.add(attribute(kv.key(), kv.value() == null ? "" : kv.value()));
            }
        }
        if (log.correlated()) {
            node.put("traceId", log.traceId());
            if (log.spanId() != null && !log.spanId().isBlank()) {
                node.put("spanId", log.spanId());
            }
        }
        return node;
    }

    /**
     * 构造一个字符串属性。
     *
     * @param key   键
     * @param value 值
     * @return JSON 节点
     */
    private static ObjectNode attribute(String key, String value) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("key", key);
        node.putObject("value").put("stringValue", value);
        return node;
    }
}
