package com.chua.opentelemetry.support.otlp.transfer;

import com.chua.common.support.network.server.transfer.TransferFrame;
import com.chua.common.support.spi.annotations.Spi;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SkyWalking 10.x 及更早版本兼容连接器（SPI 名 {@code skywalking-10}）。
 * <p>
 * 11.0 之前 OAP 没有 OTLP/HTTP 接收端（只有 OTLP/gRPC），但一直带 Zipkin 接收端：
 * 该连接器把 OTLP/JSON traces 转成 **Zipkin v2 JSON**，投递到
 * {@code POST /api/v2/spans}（Zipkin 接收端默认 {@code 9411}），由 OAP 的
 * {@code receiver-zipkin} 落库并用 Zipkin/Lens 查询。
 * </p>
 * <p>
 * 转换口径：{@code traceId}/{@code spanId}/{@code parentId} 保持十六进制；时间从纳秒换微秒
 * （Zipkin v2 单位为微秒）；服务名取 resource 的 {@code service.name}；span 属性进 {@code tags}，
 * 事件转 {@code annotations}，状态码 ERROR 打 {@code error} 标签。
 * </p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("skywalking-10")
public class SkywalkingZipkinConnector extends AbstractOtlpTransferConnector {

    /**
     * JSON 解析器（线程安全）
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * Zipkin 接收路径
     */
    private static final String ZIPKIN_PATH = "/api/v2/spans";

    /**
     * 未声明服务名时的占位
     */
    private static final String UNKNOWN_SERVICE = "unknown";

    @Override
    protected String name() {
        return "skywalking-10";
    }

    @Override
    protected TransferFrame transform(TransferFrame frame) {
        if (!convertible(frame)) {
            return frame;
        }
        try {
            byte[] zipkin = toZipkin((byte[]) frame.payload());
            Map<String, Object> metadata = new LinkedHashMap<>(frame.metadata());
            metadata.put("uri", ZIPKIN_PATH);
            return withPayload(frame, zipkin, metadata);
        } catch (Exception e) {
            log.warn("[OTLP] skywalking-10 转 Zipkin 失败，原样转发: {}", e.toString());
            return frame;
        }
    }

    /**
     * OTLP/JSON → Zipkin v2 JSON
     *
     * @param body OTLP 报文
     * @return Zipkin 报文
     * @throws Exception 解析失败
     */
    private static byte[] toZipkin(byte[] body) throws Exception {
        JsonNode root = MAPPER.readTree(body);
        ArrayNode result = MAPPER.createArrayNode();
        for (JsonNode resourceSpan : root.path("resourceSpans")) {
            String service = serviceName(resourceSpan.path("resource"));
            for (JsonNode scopeSpan : resourceSpan.path("scopeSpans")) {
                for (JsonNode span : scopeSpan.path("spans")) {
                    result.add(zipkinSpan(span, service));
                }
            }
        }
        return MAPPER.writeValueAsBytes(result);
    }

    /**
     * 单个 Zipkin span
     *
     * @param span    OTLP span
     * @param service 服务名
     * @return Zipkin span
     */
    private static ObjectNode zipkinSpan(JsonNode span, String service) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("traceId", lower(span.path("traceId").asText("")));
        node.put("id", lower(span.path("spanId").asText("")));
        String parent = span.path("parentSpanId").asText("");
        if (!parent.isEmpty() && !isAllZero(parent)) {
            node.put("parentId", lower(parent));
        }
        node.put("name", span.path("name").asText(""));
        long startNanos = nanos(span.path("startTimeUnixNano").asText("0"));
        long endNanos = nanos(span.path("endTimeUnixNano").asText("0"));
        node.put("timestamp", startNanos / 1_000L);
        node.put("duration", Math.max(0L, (endNanos - startNanos) / 1_000L));
        String kind = kind(span.path("kind").asInt(0));
        if (kind != null) {
            node.put("kind", kind);
        }
        ObjectNode local = node.putObject("localEndpoint");
        local.put("serviceName", service);
        ObjectNode tags = node.putObject("tags");
        for (JsonNode attribute : span.path("attributes")) {
            String key = attribute.path("key").asText("");
            if (!key.isEmpty()) {
                tags.put(key, valueText(attribute.path("value")));
            }
        }
        JsonNode status = span.path("status");
        if (status.path("code").asInt(0) == 2) {
            String message = status.path("message").asText("");
            tags.put("error", message.isEmpty() ? "true" : message);
        }
        ArrayNode annotations = node.putArray("annotations");
        for (JsonNode event : span.path("events")) {
            ObjectNode annotation = annotations.addObject();
            annotation.put("timestamp", nanos(event.path("timeUnixNano").asText("0")) / 1_000L);
            annotation.put("value", event.path("name").asText(""));
        }
        return node;
    }

    /**
     * resource 里的服务名
     *
     * @param resource resource 节点
     * @return 服务名
     */
    private static String serviceName(JsonNode resource) {
        for (JsonNode attribute : resource.path("attributes")) {
            if ("service.name".equals(attribute.path("key").asText(""))) {
                return valueText(attribute.path("value"));
            }
        }
        return UNKNOWN_SERVICE;
    }

    /**
     * Zipkin kind 名称
     *
     * @param kind OTLP 枚举
     * @return 名称；内部 span 返回 null（Zipkin 无对应）
     */
    private static String kind(int kind) {
        return switch (kind) {
            case 2 -> "SERVER";
            case 3 -> "CLIENT";
            case 4 -> "PRODUCER";
            case 5 -> "CONSUMER";
            default -> null;
        };
    }

    /**
     * AnyValue 转文本
     *
     * @param value AnyValue 节点
     * @return 文本
     */
    private static String valueText(JsonNode value) {
        if (value == null || value.isMissingNode() || value.isNull()) {
            return "";
        }
        if (value.hasNonNull("stringValue")) {
            return value.get("stringValue").asText();
        }
        if (value.hasNonNull("intValue")) {
            return value.get("intValue").asText();
        }
        if (value.hasNonNull("doubleValue")) {
            return value.get("doubleValue").asText();
        }
        if (value.hasNonNull("boolValue")) {
            return value.get("boolValue").asText();
        }
        return value.toString();
    }

    /**
     * 纳秒字符串转 long
     *
     * @param text 纳秒字符串
     * @return 纳秒；非法返回 0
     */
    private static long nanos(String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /**
     * 小写
     *
     * @param text 文本
     * @return 小写
     */
    private static String lower(String text) {
        return text.toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * 是否全零
     *
     * @param text 文本
     * @return 全零返回 true
     */
    private static boolean isAllZero(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) != '0') {
                return false;
            }
        }
        return true;
    }
}
