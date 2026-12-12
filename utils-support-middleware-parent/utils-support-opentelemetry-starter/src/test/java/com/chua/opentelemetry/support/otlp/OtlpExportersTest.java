package com.chua.opentelemetry.support.otlp;

import com.chua.opentelemetry.support.LocalHttpStub;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OTLP 导出门户测试。
 * <p>
 * 被测能力挂在门户 {@link OtlpExporters} 上：真实 HTTP 请求发到本地桩，断言
 * 端点路径、认证头与 OTLP/JSON 报文形状（不 mock 产品逻辑，也不依赖外网）。
 * </p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class OtlpExportersTest {

    /**
     * JSON 解析器
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 本地桩
     */
    private LocalHttpStub stub;

    @AfterEach
    void tearDown() {
        if (stub != null) {
            stub.close();
            stub = null;
        }
    }

    @Test
    void genericEndpointAppendsTracesPathAndSendsValidPayload() throws Exception {
        stub = new LocalHttpStub().respond("/v1/traces", 200, "{}");
        OtlpSetting setting = new OtlpSetting(stub.base(), OtlpSetting.PROTOCOL_JSON,
                Map.of(), "", "", "", 5_000L);
        SpanExporter exporter = OtlpExporters.exporter(setting);
        SpanData data = sampleSpan();

        CompletableResultCode result = exporter.export(List.of(data));

        assertTrue(result.isSuccess(), "导出应成功");
        assertEquals("/v1/traces", stub.lastPath(), "通用端点应自动补 /v1/traces");
        assertNull(stub.header("Authorization"), "未配置凭据时不应发送认证头");

        JsonNode span = firstSpan(stub.lastBodyString());
        assertEquals(data.getTraceId(), span.path("traceId").asText(), "traceId 应为十六进制字符串");
        assertEquals(data.getSpanId(), span.path("spanId").asText(), "spanId 应为十六进制字符串");
        assertEquals("demo.call", span.path("name").asText());
        assertEquals(2, span.path("kind").asInt(), "SERVER 应映射为 OTLP 枚举 2");
        assertEquals(String.valueOf(data.getStartEpochNanos()), span.path("startTimeUnixNano").asText(),
                "纳秒时间应为十进制字符串");
        assertEquals(2, span.path("status").path("code").asInt(), "ERROR 应映射为 OTLP 枚举 2");
        assertTrue(span.path("attributes").toString().contains("gen_ai.request.model"),
                "业务属性必须原样透传");
    }

    @Test
    void basicAuthHeaderIsSentWhenCredentialsConfigured() throws Exception {
        stub = new LocalHttpStub().respond("/v1/traces", 200, "{}");
        OtlpSetting setting = new OtlpSetting(stub.base(), OtlpSetting.PROTOCOL_JSON, Map.of(),
                "user-test", "pass-test", "", 5_000L);
        SpanExporter exporter = OtlpExporters.exporter(setting);

        assertTrue(exporter.export(List.of(sampleSpan())).isSuccess(), "配置凭据后仍应导出成功");

        String expected = "Basic " + Base64.getEncoder()
                .encodeToString("user-test:pass-test".getBytes(StandardCharsets.UTF_8));
        assertEquals(expected, stub.header("Authorization"), "配置凭据时必须发送 Basic 认证头");
    }

    @Test
    void exportFailureIsReportedNotThrown() throws Exception {
        stub = new LocalHttpStub().respond("/v1/traces", 500, "{\"error\":\"boom\"}");
        SpanExporter exporter = OtlpExporters.exporter(new OtlpSetting(stub.base(),
                OtlpSetting.PROTOCOL_JSON, Map.of(), "", "", "", 5_000L));

        CompletableResultCode result = exporter.export(List.of(sampleSpan()));

        assertFalse(result.isSuccess(), "非 2xx 必须返回失败结果");
    }

    @Test
    void emptyExportSkipsNetwork() throws Exception {
        stub = new LocalHttpStub();

        assertTrue(OtlpExporters.exporter(new OtlpSetting(stub.base(), OtlpSetting.PROTOCOL_JSON,
                Map.of(), "", "", "", 5_000L)).export(List.of()).isSuccess());
        assertEquals(0, stub.requests(), "空集合不应发请求");
    }

    @Test
    void batchProcessorExportsSpans() throws Exception {
        stub = new LocalHttpStub().respond("/v1/traces", 200, "{}");
        io.opentelemetry.sdk.trace.SpanProcessor processor = OtlpExporters.processor(
                new OtlpSetting(stub.base(), OtlpSetting.PROTOCOL_JSON, Map.of(), "", "", "", 5_000L));
        SdkTracerProvider provider = SdkTracerProvider.builder().addSpanProcessor(processor).build();
        try {
            provider.get("demo", "1.0").spanBuilder("batch.call").startSpan().end();
            assertTrue(provider.forceFlush().join(5, java.util.concurrent.TimeUnit.SECONDS).isSuccess(),
                    "批量处理器应在 forceFlush 后完成导出");
            assertEquals(1, stub.requests(), "自动装配用的批量路径必须真的发出请求");
            assertEquals("/v1/traces", stub.lastPath());
        } finally {
            provider.shutdown();
        }
    }

    @Test
    void protobufAndGrpcProtocolsAreRejected() throws Exception {
        stub = new LocalHttpStub();

        assertThrows(IllegalArgumentException.class, () -> OtlpExporters.exporter(new OtlpSetting(
                stub.base(), "http/protobuf", Map.of(), "", "", "", 5_000L)));
        assertThrows(IllegalArgumentException.class, () -> OtlpExporters.exporter(new OtlpSetting(
                stub.base(), "grpc", Map.of(), "", "", "", 5_000L)));
    }

    @Test
    void createReturnsNullForUnsupportedProtocolInsteadOfThrowing() throws Exception {
        stub = new LocalHttpStub();

        // 装配口径：协议不支持时软降级回内存（返回 null），不炸宿主启动；
        // 显式 exporter() 仍抛错（见上一条），两条路径口径分明。
        assertNull(OtlpExporters.create(new OtlpSetting(
                stub.base(), "http/protobuf", Map.of(), "", "", "", 5_000L)));
        assertNull(OtlpExporters.create(new OtlpSetting(
                stub.base(), "grpc", Map.of(), "", "", "", 5_000L)));
        assertNull(OtlpExporters.create(new OtlpSetting(
                "", OtlpSetting.PROTOCOL_JSON, Map.of(), "", "", "", 5_000L)));
        assertNull(OtlpExporters.create(null));
        assertEquals(0, stub.requests(), "降级路径不应发任何网络请求");
    }

    @Test
    void fullSettingRetainsCredentialsAndConnector() throws Exception {
        stub = new LocalHttpStub().respond("/v1/traces", 200, "{}");
        OtlpSetting setting = OtlpSetting.of(stub.base(), "user-full", "pass-full", "gzip", 5_000L, "http");

        assertTrue(setting.usable());
        assertEquals("user-full", setting.publicKey());
        assertEquals("gzip", setting.compression());
        assertEquals("http", setting.connector());
        assertTrue(setting.gzip());

        SpanExporter exporter = OtlpExporters.exporter(setting);
        assertTrue(exporter.export(List.of(sampleSpan())).isSuccess(), "完整设置应能正常导出");

        String expected = "Basic " + Base64.getEncoder()
                .encodeToString("user-full:pass-full".getBytes(StandardCharsets.UTF_8));
        assertEquals(expected, stub.header("Authorization"), "完整设置的 Basic 认证必须带上");
        assertEquals("gzip", stub.header("Content-Encoding"), "完整设置的 gzip 必须生效");

        OtlpSetting derived = setting.withEndpoint(stub.base() + "/v1/traces/");
        assertEquals("user-full", derived.publicKey(), "withEndpoint 必须保留认证");
        assertEquals("http", derived.connector(), "withEndpoint 必须保留连接器");
        assertEquals("gzip", derived.compression(), "withEndpoint 必须保留压缩");
    }

    @Test
    void endpointNormalizationStripsSlashesAndSignalSuffixes() throws Exception {
        String base = "http://127.0.0.1:4318";

        assertEquals(base + "/v1/traces", OtlpSetting.of(base + "///").tracesEndpoint(),
                "基础地址尾斜杠必须剥净，不得拼出 //v1/traces");
        assertEquals(base + "/v1/traces", OtlpSetting.of(base + "/v1/traces/").tracesEndpoint());
        assertEquals(base + "/v1/logs", OtlpSetting.of(base + "/v1/traces/").logsEndpoint(),
                "已写 traces 后缀时 logs 端点应换后缀而不是双写");
        assertEquals(base + "/v1/traces", OtlpSetting.of(base + "/v1/logs").tracesEndpoint(),
                "已写 logs 后缀时 traces 端点应换后缀而不是双写");
        assertEquals(base + "/v1/traces", OtlpSetting.of(base + "/v1/traces/v1/logs").tracesEndpoint(),
                "叠写的双信号后缀必须全部剥掉");
        assertEquals(base + "/v1/logs", OtlpSetting.of(base + "/v1/traces/v1/logs").logsEndpoint());
        assertEquals(base + "/v1/logs", OtlpSetting.of(base + "/v1/logs/v1/traces//").logsEndpoint());
        assertEquals(base + "/v1/traces", OtlpSetting.of(base + "/v1/logs/v1/traces//").tracesEndpoint());

        // 网络口径：带多余斜杠的端点实际请求路径仍是单斜杠 /v1/traces
        stub = new LocalHttpStub().respond("/v1/traces", 200, "{}");
        SpanExporter exporter = OtlpExporters.exporter(OtlpSetting.of(stub.base() + "///"));
        assertTrue(exporter.export(List.of(sampleSpan())).isSuccess(), "归一化后的端点应能正常导出");
        assertEquals("/v1/traces", stub.lastPath(), "实际请求路径必须是 /v1/traces");
        assertEquals(1, stub.requests());
    }

    @Test
    void spanExporterCountsSuccessesAndFailures() throws Exception {
        stub = new LocalHttpStub().respond("/v1/traces", 200, "{}");
        OtlpSpanExporter exporter = (OtlpSpanExporter) OtlpExporters.exporter(new OtlpSetting(stub.base(),
                OtlpSetting.PROTOCOL_JSON, Map.of(), "", "", "", 5_000L));

        assertEquals("http", exporter.connectorName(), "默认连接器名应可回显");

        // 配置名拼错时已回落 HttpTransferConnector，connectorName 必须回实际的 http，
        // 不能把拼错的名字报回去误导排障（resolve 的 ConnectorResolution 双轨口径）。
        OtlpSpanExporter typo = (OtlpSpanExporter) OtlpExporters.exporter(OtlpSetting.of(
                stub.base(), "", "", "", 5_000L, "skywalking-11.o"));
        assertEquals("http", typo.connectorName(), "拼错的连接器名应回显实际回落的 http，而非配置名");
        assertTrue(typo.export(List.of(sampleSpan())).isSuccess(), "回落 http 后仍应正常导出");
        assertEquals("/v1/traces", stub.lastPath(), "回落 http 时路径不变");

        // 命中真实 SPI 名时回配置名
        OtlpSpanExporter legacy = (OtlpSpanExporter) OtlpExporters.exporter(OtlpSetting.of(
                stub.base(), "", "", "", 5_000L, "skywalking-11.0"));
        assertEquals("skywalking-11.0", legacy.connectorName(), "命中 SPI 时应回显配置名");

        assertTrue(exporter.export(List.of(sampleSpan())).isSuccess());
        assertEquals(1L, exporter.exportedCount(), "成功一条计一条");
        assertEquals(0L, exporter.droppedCount());
        assertEquals(0L, exporter.gzipFallbackCount());

        assertTrue(exporter.export(List.of(sampleSpan(), sampleSpan())).isSuccess());
        assertEquals(3L, exporter.exportedCount(), "整批成功应按 Span 条数累计");

        // 空集合不计数、不发请求（此前 typo 导出已发 1 次，故总数为 3）
        assertTrue(exporter.export(List.of()).isSuccess());
        assertEquals(3L, exporter.exportedCount());
        assertEquals(3, stub.requests());

        stub.respond("/v1/traces", 500, "{\"error\":\"boom\"}");
        assertFalse(exporter.export(List.of(sampleSpan())).isSuccess(), "500 仍必须返回失败");
        assertEquals(3L, exporter.exportedCount(), "失败不得计入成功");
        assertEquals(1L, exporter.droppedCount(), "整批失败应按 Span 条数计入丢弃");
    }

    @Test
    void logExporterCountsAndGzips() throws Exception {
        stub = new LocalHttpStub().respond("/v1/logs", 200, "{}");
        OtlpLogExporter exporter = new OtlpLogExporter(
                OtlpSetting.of(stub.base(), "", "", "gzip", 5_000L, "http"));

        assertEquals("http", exporter.connectorName());

        // 与 Span 侧同口径：配置名拼错回落 http 时，connectorName 回实际的 http 而非拼错名；
        // 命中的 SPI 名（skywalking-10）回配置名。
        OtlpLogExporter typo = new OtlpLogExporter(OtlpSetting.of(
                stub.base(), "", "", "", 5_000L, "skywalking-1o"));
        assertEquals("http", typo.connectorName(), "拼错的日志连接器名应回显实际回落的 http");
        OtlpLogExporter legacy = new OtlpLogExporter(OtlpSetting.of(
                stub.base(), "", "", "", 5_000L, "skywalking-10"));
        assertEquals("skywalking-10", legacy.connectorName(), "命中 SPI 时应回显配置名");

        assertTrue(exporter.export(List.of(sampleLog())), "日志导出应成功");
        assertEquals(1L, exporter.exportedCount(), "成功一条计一条");
        assertEquals(0L, exporter.droppedCount());
        assertEquals("gzip", stub.header("Content-Encoding"), "gzip 设置必须生效");
        byte[] body = stub.lastBodyBytes();
        assertTrue(body.length > 2 && body[0] == 0x1f && (body[1] & 0xff) == 0x8b,
                "报文应是真实 gzip 流（1f 8b 魔数）而非明文");
        assertEquals("/v1/logs", stub.lastPath());

        stub.respond("/v1/logs", 500, "{\"error\":\"boom\"}");
        assertFalse(exporter.export(List.of(sampleLog())), "500 必须返回失败");
        assertEquals(1L, exporter.exportedCount(), "失败不得计入成功");
        assertEquals(1L, exporter.droppedCount(), "失败整批计入丢弃");
    }

    /**
     * 一条待导出的日志（真实 record，经真实序列化路径发出）
     *
     * @return 日志
     */
    private static OtlpLogData sampleLog() {
        return new OtlpLogData(System.currentTimeMillis(), "INFO", "demo.Logger",
                "count probe", "", "", "demo", "inst", null, List.of());
    }

    /**
     * 生成真实 SDK Span（经 InMemorySpanExporter 取回 SpanData）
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
     * 取报文里的第一个 Span 节点
     *
     * @param body 响应体
     * @return JSON 节点
     * @throws Exception 解析失败
     */
    private static JsonNode firstSpan(String body) throws Exception {
        return MAPPER.readTree(body)
                .path("resourceSpans").path(0)
                .path("scopeSpans").path(0)
                .path("spans").path(0);
    }
}
