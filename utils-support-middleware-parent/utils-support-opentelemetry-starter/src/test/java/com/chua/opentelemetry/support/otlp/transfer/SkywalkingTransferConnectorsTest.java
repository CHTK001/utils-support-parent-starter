package com.chua.opentelemetry.support.otlp.transfer;

import com.chua.common.support.network.server.transfer.TransferConnector;
import com.chua.common.support.network.server.transfer.TransferContext;
import com.chua.common.support.network.server.transfer.TransferFrame;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.opentelemetry.support.LocalHttpStub;
import com.chua.opentelemetry.support.otlp.OtlpExporters;
import com.chua.opentelemetry.support.otlp.OtlpJsonSerializer;
import com.chua.opentelemetry.support.otlp.OtlpSetting;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OTLP 旧版本兼容连接器测试（门户：{@link TransferConnector} SPI）。
 * <p>
 * 真实 HTTP 到本地桩，断言报文被真正改写并投递到正确路径，不 mock 产品逻辑。
 * </p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class SkywalkingTransferConnectorsTest {

    /**
     * JSON 解析器
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private LocalHttpStub stub;

    @AfterEach
    void tearDown() {
        if (stub != null) {
            stub.close();
            stub = null;
        }
    }

    @Test
    void legacyIdsConnectorRewritesHexToBase64() throws Exception {
        stub = new LocalHttpStub().respond("/v1/traces", 200, "{}");
        SpanData data = sampleSpan();
        TransferConnector connector = ServiceProvider.of(TransferConnector.class)
                .getExtension("skywalking-11.0");
        assertNotNull(connector, "skywalking-11.0 必须能从索引取到");

        TransferFrame response = connector.transferOnce(context(), request(data)).block(Duration.ofSeconds(5));

        assertNotNull(response);
        assertEquals("/v1/traces", stub.lastPath(), "11.0 兼容只改 ID，不改路径");
        JsonNode span = MAPPER.readTree(stub.lastBodyString())
                .path("resourceSpans").path(0).path("scopeSpans").path(0).path("spans").path(0);
        String expectedTrace = Base64.getEncoder().encodeToString(hex(data.getTraceId()));
        String expectedSpan = Base64.getEncoder().encodeToString(hex(data.getSpanId()));
        assertEquals(expectedTrace, span.path("traceId").asText(), "traceId 必须改写为 base64");
        assertEquals(expectedSpan, span.path("spanId").asText(), "spanId 必须改写为 base64");
        assertEquals("demo.call", span.path("name").asText(), "其余字段必须原样保留");
    }

    @Test
    void zipkinConnectorRewritesPayloadAndPath() throws Exception {
        stub = new LocalHttpStub().respond("/api/v2/spans", 200, "[]");
        SpanData data = sampleSpan();
        TransferConnector connector = ServiceProvider.of(TransferConnector.class)
                .getExtension("skywalking-10");
        assertNotNull(connector, "skywalking-10 必须能从索引取到");

        assertNotNull(connector.transferOnce(context(), request(data)).block(Duration.ofSeconds(5)));

        assertEquals("/api/v2/spans", stub.lastPath(), "Zipkin 接收路径必须是 /api/v2/spans");
        JsonNode span = MAPPER.readTree(stub.lastBodyString()).path(0);
        assertEquals(data.getTraceId(), span.path("traceId").asText());
        assertEquals(data.getSpanId(), span.path("id").asText());
        assertEquals("demo.call", span.path("name").asText());
        assertEquals("SERVER", span.path("kind").asText());
        assertEquals(data.getStartEpochNanos() / 1_000L, span.path("timestamp").asLong(),
                "Zipkin 时间单位是微秒");
        assertEquals((data.getEndEpochNanos() - data.getStartEpochNanos()) / 1_000L,
                span.path("duration").asLong());
        assertEquals("test-service", span.path("localEndpoint").path("serviceName").asText());
        assertTrue(span.path("tags").path("gen_ai.request.model").asText().contains("gpt-6-luna"));
        assertTrue(span.path("tags").hasNonNull("error"), "ERROR 状态必须打 error 标签");
    }

    @Test
    void exporterFallsBackToHttpWhenConnectorMissing() throws Exception {
        stub = new LocalHttpStub().respond("/v1/traces", 200, "{}");
        OtlpSetting setting = new OtlpSetting(stub.base(), OtlpSetting.PROTOCOL_JSON, Map.of(),
                "", "", "", 5_000L, "not-registered");

        assertTrue(OtlpExporters.exporter(setting).export(List.of(sampleSpan())).isSuccess(),
                "未知连接器必须回落 http 原样转发");
        assertEquals("/v1/traces", stub.lastPath());
    }

    @Test
    void exporterUsesConfiguredConnector() throws Exception {
        stub = new LocalHttpStub().respond("/api/v2/spans", 200, "[]");
        OtlpSetting setting = new OtlpSetting(stub.base(), OtlpSetting.PROTOCOL_JSON, Map.of(),
                "", "", "", 5_000L, "skywalking-10");

        assertTrue(OtlpExporters.exporter(setting).export(List.of(sampleSpan())).isSuccess());
        assertEquals("/api/v2/spans", stub.lastPath(), "导出器必须走配置的连接器");
        assertTrue(MAPPER.readTree(stub.lastBodyString()).isArray(), "报文应是 Zipkin 数组");
    }

    /**
     * 请求帧（OTLP/JSON 载荷）
     *
     * @param data Span
     * @return 请求帧
     */
    private static TransferFrame request(SpanData data) {
        Map<String, Object> metadata = new java.util.LinkedHashMap<>();
        metadata.put("uri", "/v1/traces");
        metadata.put("method", "POST");
        metadata.put("contentType", "application/json");
        return new TransferFrame(TransferFrame.Type.REQUEST, OtlpJsonSerializer.serialize(List.of(data)), metadata);
    }

    /**
     * 传输上下文（目标为本地桩）
     *
     * @return 上下文
     */
    private TransferContext context() {
        return new TransferContext("otlp", stub.base());
    }

    /**
     * 生成真实 SDK Span
     *
     * @return SpanData
     */
    private static SpanData sampleSpan() {
        InMemorySpanExporter memory = InMemorySpanExporter.create();
        SdkTracerProvider provider = SdkTracerProvider.builder()
                .setResource(Resource.create(Attributes.of(
                        AttributeKey.stringKey("service.name"), "test-service")))
                .addSpanProcessor(SimpleSpanProcessor.create(memory))
                .build();
        try {
            var span = provider.get("demo", "1.0")
                    .spanBuilder("demo.call")
                    .setSpanKind(SpanKind.SERVER)
                    .setAttribute(AttributeKey.stringKey("gen_ai.request.model"), "gpt-6-luna")
                    .startSpan();
            span.setStatus(StatusCode.ERROR, "boom");
            span.end();
            return memory.getFinishedSpanItems().get(0);
        } finally {
            provider.shutdown();
        }
    }

    /**
     * 十六进制转字节
     *
     * @param hex 十六进制
     * @return 字节
     */
    private static byte[] hex(String hex) {
        byte[] bytes = new byte[hex.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return bytes;
    }
}
