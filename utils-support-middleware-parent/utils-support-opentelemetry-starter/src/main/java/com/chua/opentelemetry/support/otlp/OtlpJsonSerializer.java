package com.chua.opentelemetry.support.otlp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.KeyValue;
import io.opentelemetry.api.common.Value;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.data.StatusData;

import java.nio.ByteBuffer;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * OTLP/HTTP JSON 报文序列化。
 * <p>
 * 按 OTLP 规范（{@code ExportTraceServiceRequest} 的 proto3 JSON 映射）输出，四处与
 * 标准 protobuf JSON 不同、必须照规范写：
 * </p>
 * <ol>
 *   <li>{@code traceId} / {@code spanId} 用<b>小写十六进制</b>，不是 base64；</li>
 *   <li>64 位整数（{@code startTimeUnixNano} 等）写成<b>十进制字符串</b>，避免精度丢失；</li>
 *   <li>枚举写成<b>整数</b>，不接受枚举名；</li>
 *   <li>键名用 lowerCamelCase。</li>
 * </ol>
 * <p>
 * 只做序列化，不发网络请求；传输在 {@link OtlpSpanExporter}。
 * </p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class OtlpJsonSerializer {

    /**
     * JSON 序列化器（线程安全）
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * SpanKind 枚举序号：UNSPECIFIED=0，与 SDK 的 ordinal 不同，必须显式映射
     */
    private static final int KIND_UNSPECIFIED = 0;

    private OtlpJsonSerializer() {
    }

    /**
     * 序列化为 OTLP/JSON 报文
     *
     * @param spans Span 集合
     * @return JSON 字节
     */
    public static byte[] serialize(Collection<SpanData> spans) {
        ObjectNode root = MAPPER.createObjectNode();
        ArrayNode resourceSpans = root.putArray("resourceSpans");
        if (spans == null || spans.isEmpty()) {
            return toBytes(root);
        }
        // 按 Resource + InstrumentationScope 分组：同一服务/作用域只写一次元数据
        Map<ResourceScopeKey, List<SpanData>> grouped = new java.util.LinkedHashMap<>();
        for (SpanData span : spans) {
            grouped.computeIfAbsent(ResourceScopeKey.of(span), key -> new java.util.ArrayList<>()).add(span);
        }
        for (Map.Entry<ResourceScopeKey, List<SpanData>> entry : grouped.entrySet()) {
            ObjectNode resourceSpan = resourceSpans.addObject();
            resourceSpan.set("resource", resource(entry.getKey()));
            ArrayNode scopeSpans = resourceSpan.putArray("scopeSpans");
            ObjectNode scopeSpan = scopeSpans.addObject();
            scopeSpan.set("scope", scope(entry.getKey().scope));
            ArrayNode spanArray = scopeSpan.putArray("spans");
            for (SpanData span : entry.getValue()) {
                spanArray.add(span(span));
            }
        }
        return toBytes(root);
    }

    /**
     * 单个 Span
     *
     * @param span SpanData
     * @return JSON 节点
     */
    private static ObjectNode span(SpanData span) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("traceId", hex(span.getSpanContext().getTraceId()));
        node.put("spanId", hex(span.getSpanContext().getSpanId()));
        String parentSpanId = span.getParentSpanId();
        if (parentSpanId != null && !parentSpanId.isEmpty() && !isAllZero(parentSpanId)) {
            node.put("parentSpanId", hex(parentSpanId));
        }
        node.put("name", span.getName());
        node.put("kind", kind(span.getKind()));
        node.put("startTimeUnixNano", Long.toString(span.getStartEpochNanos()));
        node.put("endTimeUnixNano", Long.toString(span.getEndEpochNanos()));
        node.set("attributes", attributes(span.getAttributes()));
        node.put("droppedAttributesCount", droppedAttributes(span));
        node.set("events", events(span.getEvents()));
        node.put("droppedEventsCount", Math.max(0, span.getTotalRecordedEvents() - size(span.getEvents())));
        node.set("links", links(span.getLinks()));
        node.put("droppedLinksCount", Math.max(0, span.getTotalRecordedLinks() - size(span.getLinks())));
        node.set("status", status(span.getStatus()));
        return node;
    }

    /**
     * Span 状态
     *
     * @param status 状态
     * @return JSON 节点
     */
    private static ObjectNode status(StatusData status) {
        ObjectNode node = MAPPER.createObjectNode();
        if (status == null) {
            node.put("code", 0);
            return node;
        }
        StatusCode code = status.getStatusCode();
        node.put("code", code == StatusCode.OK ? 1 : code == StatusCode.ERROR ? 2 : 0);
        if (status.getDescription() != null && !status.getDescription().isEmpty()) {
            node.put("message", status.getDescription());
        }
        return node;
    }

    /**
     * 事件列表
     *
     * @param events 事件
     * @return JSON 数组
     */
    private static ArrayNode events(List<EventData> events) {
        ArrayNode array = MAPPER.createArrayNode();
        if (events == null) {
            return array;
        }
        for (EventData event : events) {
            ObjectNode node = array.addObject();
            node.put("timeUnixNano", Long.toString(event.getEpochNanos()));
            node.put("name", event.getName());
            node.set("attributes", attributes(event.getAttributes()));
            node.put("droppedAttributesCount", Math.max(0,
                    event.getTotalAttributeCount() - attributesSize(event.getAttributes())));
        }
        return array;
    }

    /**
     * 链接列表
     *
     * @param links 链接
     * @return JSON 数组
     */
    private static ArrayNode links(List<LinkData> links) {
        ArrayNode array = MAPPER.createArrayNode();
        if (links == null) {
            return array;
        }
        for (LinkData link : links) {
            ObjectNode node = array.addObject();
            node.put("traceId", hex(link.getSpanContext().getTraceId()));
            node.put("spanId", hex(link.getSpanContext().getSpanId()));
            node.set("attributes", attributes(link.getAttributes()));
            node.put("droppedAttributesCount", Math.max(0,
                    link.getTotalAttributeCount() - attributesSize(link.getAttributes())));
        }
        return array;
    }

    /**
     * Resource 节点
     *
     * @param key 分组键
     * @return JSON 节点
     */
    private static ObjectNode resource(ResourceScopeKey key) {
        ObjectNode node = MAPPER.createObjectNode();
        node.set("attributes", key.resourceAttributes == null ? MAPPER.createArrayNode()
                : attributes(key.resourceAttributes));
        if (key.resourceSchemaUrl != null && !key.resourceSchemaUrl.isEmpty()) {
            node.put("schemaUrl", key.resourceSchemaUrl);
        }
        return node;
    }

    /**
     * InstrumentationScope 节点
     *
     * @param scope 作用域
     * @return JSON 节点
     */
    private static ObjectNode scope(InstrumentationScopeInfo scope) {
        ObjectNode node = MAPPER.createObjectNode();
        if (scope == null) {
            node.put("name", "unknown");
            return node;
        }
        node.put("name", scope.getName() == null ? "unknown" : scope.getName());
        if (scope.getVersion() != null && !scope.getVersion().isEmpty()) {
            node.put("version", scope.getVersion());
        }
        if (scope.getAttributes() != null && !scope.getAttributes().isEmpty()) {
            node.set("attributes", attributes(scope.getAttributes()));
        }
        if (scope.getSchemaUrl() != null && !scope.getSchemaUrl().isEmpty()) {
            node.put("schemaUrl", scope.getSchemaUrl());
        }
        return node;
    }

    /**
     * 属性数组
     *
     * @param attributes 属性
     * @return JSON 数组
     */
    private static ArrayNode attributes(Attributes attributes) {
        ArrayNode array = MAPPER.createArrayNode();
        if (attributes == null || attributes.isEmpty()) {
            return array;
        }
        attributes.forEach((key, value) -> array.add(attribute(key, value)));
        return array;
    }

    /**
     * 单个属性
     *
     * @param key   键
     * @param value 值
     * @return JSON 节点
     */
    private static ObjectNode attribute(AttributeKey<?> key, Object value) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("key", key.getKey());
        node.set("value", anyValue(value));
        return node;
    }

    /**
     * AnyValue 节点
     *
     * @param value 任意值
     * @return JSON 节点
     */
    private static ObjectNode anyValue(Object value) {
        ObjectNode node = MAPPER.createObjectNode();
        if (value == null) {
            return node;
        }
        if (value instanceof Value<?> otelValue) {
            return otelValue(otelValue);
        }
        if (value instanceof Boolean bool) {
            node.put("boolValue", bool);
        } else if (value instanceof Integer || value instanceof Long
                || value instanceof Short || value instanceof Byte) {
            node.put("intValue", Long.toString(((Number) value).longValue()));
        } else if (value instanceof Double || value instanceof Float) {
            node.put("doubleValue", ((Number) value).doubleValue());
        } else if (value instanceof byte[] bytes) {
            node.put("bytesValue", java.util.Base64.getEncoder().encodeToString(bytes));
        } else if (value instanceof Collection<?> collection) {
            ArrayNode values = node.putObject("arrayValue").putArray("values");
            for (Object item : collection) {
                values.add(anyValue(item));
            }
        } else if (value instanceof Map<?, ?> map) {
            ArrayNode values = node.putObject("kvlistValue").putArray("values");
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                ObjectNode kv = values.addObject();
                kv.put("key", String.valueOf(entry.getKey()));
                kv.set("value", anyValue(entry.getValue()));
            }
        } else {
            node.put("stringValue", String.valueOf(value));
        }
        return node;
    }

    /**
     * OTel {@link Value} 转 AnyValue
     *
     * @param value 值
     * @return JSON 节点
     */
    private static ObjectNode otelValue(Value<?> value) {
        ObjectNode node = MAPPER.createObjectNode();
        if (value == null || value.getType() == null) {
            return node;
        }
        switch (value.getType()) {
            case STRING:
                node.put("stringValue", value.asString());
                break;
            case BOOLEAN:
                node.put("boolValue", Boolean.TRUE.equals(value.getValue()));
                break;
            case LONG:
                node.put("intValue", Long.toString(((Number) value.getValue()).longValue()));
                break;
            case DOUBLE:
                node.put("doubleValue", ((Number) value.getValue()).doubleValue());
                break;
            case BYTES:
                Object raw = value.getValue();
                if (raw instanceof ByteBuffer buffer) {
                    byte[] bytes = new byte[buffer.remaining()];
                    buffer.duplicate().get(bytes);
                    node.put("bytesValue", java.util.Base64.getEncoder().encodeToString(bytes));
                }
                break;
            case ARRAY:
                ArrayNode array = node.putObject("arrayValue").putArray("values");
                if (value.getValue() instanceof Collection<?> collection) {
                    for (Object item : collection) {
                        array.add(anyValue(item));
                    }
                }
                break;
            case KEY_VALUE_LIST:
                ArrayNode values = node.putObject("kvlistValue").putArray("values");
                if (value.getValue() instanceof Collection<?> collection) {
                    for (Object item : collection) {
                        if (item instanceof KeyValue kv) {
                            ObjectNode kvNode = values.addObject();
                            kvNode.put("key", kv.getKey());
                            kvNode.set("value", otelValue(kv.getValue()));
                        }
                    }
                }
                break;
            case EMPTY:
            default:
                break;
        }
        return node;
    }

    /**
     * SpanKind 转 OTLP 枚举整数
     *
     * @param kind SDK 类型
     * @return OTLP 枚举值
     */
    private static int kind(SpanKind kind) {
        if (kind == null) {
            return KIND_UNSPECIFIED;
        }
        return switch (kind) {
            case INTERNAL -> 1;
            case SERVER -> 2;
            case CLIENT -> 3;
            case PRODUCER -> 4;
            case CONSUMER -> 5;
        };
    }

    /**
     * 十六进制 ID 规整（SDK 已是小写 hex，这里只做防御）
     *
     * @param id ID
     * @return 小写 hex
     */
    private static String hex(String id) {
        return id == null ? "" : id.toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * 是否全零 ID（OTLP 视为无效）
     *
     * @param id ID
     * @return 全零返回 true
     */
    private static boolean isAllZero(String id) {
        for (int i = 0; i < id.length(); i++) {
            if (id.charAt(i) != '0') {
                return false;
            }
        }
        return true;
    }

    /**
     * 记录丢弃属性数（SDK 不直接暴露，按总数与保留数差计算）
     *
     * @param span Span
     * @return 丢弃数
     */
    private static int droppedAttributes(SpanData span) {
        return Math.max(0, span.getTotalAttributeCount() - attributesSize(span.getAttributes()));
    }

    /**
     * 属性数量
     *
     * @param attributes 属性
     * @return 数量
     */
    private static int attributesSize(Attributes attributes) {
        return attributes == null ? 0 : attributes.size();
    }

    /**
     * 列表长度（null 安全）
     *
     * @param list 列表
     * @return 长度
     */
    private static int size(List<?> list) {
        return list == null ? 0 : list.size();
    }

    /**
     * 转字节
     *
     * @param node JSON 节点
     * @return 字节
     */
    private static byte[] toBytes(ObjectNode node) {
        try {
            return MAPPER.writeValueAsBytes(node);
        } catch (Exception e) {
            throw new IllegalStateException("OTLP 报文序列化失败: " + e.getMessage(), e);
        }
    }

    /**
     * Resource + Scope 分组键
     */
    private static final class ResourceScopeKey {
        private final Attributes resourceAttributes;
        private final String resourceSchemaUrl;
        private final InstrumentationScopeInfo scope;

        private ResourceScopeKey(Attributes resourceAttributes, String resourceSchemaUrl,
                                 InstrumentationScopeInfo scope) {
            this.resourceAttributes = resourceAttributes;
            this.resourceSchemaUrl = resourceSchemaUrl;
            this.scope = scope;
        }

        private static ResourceScopeKey of(SpanData span) {
            var resource = span.getResource();
            return new ResourceScopeKey(resource == null ? Attributes.empty() : resource.getAttributes(),
                    resource == null ? null : resource.getSchemaUrl(),
                    span.getInstrumentationScopeInfo());
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof ResourceScopeKey other)) {
                return false;
            }
            return java.util.Objects.equals(resourceAttributes, other.resourceAttributes)
                    && java.util.Objects.equals(resourceSchemaUrl, other.resourceSchemaUrl)
                    && java.util.Objects.equals(scopeName(scope), scopeName(other.scope))
                    && java.util.Objects.equals(scopeVersion(scope), scopeVersion(other.scope));
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(resourceAttributes, resourceSchemaUrl,
                    scopeName(scope), scopeVersion(scope));
        }

        private static String scopeName(InstrumentationScopeInfo scope) {
            return scope == null ? null : scope.getName();
        }

        private static String scopeVersion(InstrumentationScopeInfo scope) {
            return scope == null ? null : scope.getVersion();
        }
    }
}
