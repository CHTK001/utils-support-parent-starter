package com.chua.opentelemetry.support.engine;

import com.chua.common.support.apm.OtnlEngine;
import com.chua.common.support.apm.model.OtnlStatus;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.opentelemetry.support.client.OpenTelemetryClient;
import com.chua.opentelemetry.support.client.OpenTelemetryClientHolder;
import com.chua.opentelemetry.support.otlp.OtlpExporters;
import com.chua.opentelemetry.support.otlp.OtlpSetting;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OpenTelemetry {@link OtnlEngine} 状态门户测试。
 * <p>
 * 被测能力挂在门户 SPI {@code OtnlEngine("opentelemetry")} 的 {@code status()} 上：
 * 本地内存模式报 {@code in-memory/agent}，已配置外发模式报 {@code remote} 并明确
 * 「本地查询不可用，请到接收端查」，避免前端把「已外发」误报成「链路未采样」。
 * 用真实客户端构建（不 mock 引擎），本测试只读状态，不产生 Span、不发网络请求。
 * </p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class OpenTelemetryOtnlEngineStatusTest {

    @AfterEach
    void tearDown() {
        OpenTelemetryClientHolder.unregister(null);
    }

    @Test
    void reportsInMemoryWhenNotExporting() {
        OtnlEngine engine = ServiceProvider.of(OtnlEngine.class).getExtension("opentelemetry");
        assertNotNull(engine, "opentelemetry 必须能从 SPI 索引取到");
        assertEquals("opentelemetry", engine.name());

        try (OpenTelemetryClient client = OpenTelemetryClient.builder()
                .serviceName("status-test").build()) {
            OpenTelemetryClientHolder.register(client);
            assertTrue(client.locallyQueryable(), "未指定传输时应为本地查询模式");

            OtnlStatus status = engine.status();

            assertTrue(status.available(), "本地模式应可用");
            assertEquals("in-memory", status.endpoint());
            assertEquals("agent", status.mode());
        }
    }

    @Test
    void reportsRemoteWhenExporting() {
        OtnlEngine engine = ServiceProvider.of(OtnlEngine.class).getExtension("opentelemetry");
        assertNotNull(engine, "opentelemetry 必须能从 SPI 索引取到");

        String endpoint = "http://127.0.0.1:4318";
        io.opentelemetry.sdk.trace.SpanProcessor processor = OtlpExporters.create(new OtlpSetting(
                endpoint, OtlpSetting.PROTOCOL_JSON, Map.of(), "", "", "", 5_000L));
        assertNotNull(processor, "配置端点必须组装出处理器");

        try (OpenTelemetryClient client = OpenTelemetryClient.builder()
                .serviceName("status-test")
                .endpoint(endpoint)
                .spanProcessor(processor)
                .build()) {
            OpenTelemetryClientHolder.register(client);
            assertTrue(!client.locallyQueryable(), "指定外发处理器后应为传输模式");

            OtnlStatus status = engine.status();

            assertTrue(status.available(), "已外发模式引擎本身可用（可用≠本地可查）");
            assertEquals("remote", status.mode(), "已外发必须报 remote，不得伪装 in-memory");
            assertEquals(endpoint, status.endpoint(), "remote 状态应回显外发端点便于定位去哪查");
            assertTrue(status.message().contains("接收端"), "消息应明确引导去接收端查询: " + status.message());
        }
    }
}
