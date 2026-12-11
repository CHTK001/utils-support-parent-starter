package com.chua.solr.support.sink;

import com.chua.datalake.support.model.DataEnvelope;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SolrSink} 门户测试：用本地 HTTP 桩替代真实 Solr，
 * 断言更新端点、请求体与失败降级。
 *
 * @author CH
 * @since 4.0.0.51
 */
class SolrSinkTest {

    /**
     * Solr 更新桩：记录路径与请求体，按预置状态码响应。
     */
    private static final class FakeSolr implements AutoCloseable {

        private final HttpServer server;
        private final List<String> paths = new CopyOnWriteArrayList<>();
        private final List<String> bodies = new CopyOnWriteArrayList<>();
        private volatile int status = 200;

        FakeSolr() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/solr", exchange -> {
                paths.add(exchange.getRequestURI().toString());
                bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                int code = status;
                byte[] body = "{\"responseHeader\":{\"status\":0}}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(code, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort() + "/solr";
        }

        String lastPath() {
            return paths.isEmpty() ? "" : paths.get(paths.size() - 1);
        }

        String lastBody() {
            return bodies.isEmpty() ? "" : bodies.get(bodies.size() - 1);
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    private FakeSolr fake;

    @AfterEach
    void tearDown() {
        if (fake != null) {
            fake.close();
            fake = null;
        }
    }

    /**
     * 正常写入：core 取 pipelineId，请求打到 /update/json/docs?commit=true。
     */
    @Test
    void writePostsDocumentToUpdateEndpoint() throws Exception {
        fake = new FakeSolr();
        SolrSink sink = new SolrSink().withUrl(fake.baseUrl(), null);
        DataEnvelope envelope = new DataEnvelope(new java.util.LinkedHashMap<>(Map.of(
                "level", "ERROR", "count", 3)));
        envelope.setPipelineId("logs");
        envelope.setTraceId("trace-1");

        assertTrue(sink.write(envelope, Map.of()));
        assertTrue(fake.lastPath().startsWith("/solr/logs/update/json/docs"),
                "必须走集合的更新端点，实际 " + fake.lastPath());
        assertTrue(fake.lastPath().contains("commit=true"), "必须提交，实际 " + fake.lastPath());
        assertTrue(fake.lastBody().contains("\"level\":\"ERROR\""), "请求体必须含业务字段，实际 " + fake.lastBody());
        assertTrue(fake.lastBody().contains("\"id\":\"trace-1\""),
                "缺少 id 时必须用 traceId 补齐，实际 " + fake.lastBody());
        assertTrue(fake.lastBody().contains("\"count\":3"), "数值字段必须原样，实际 " + fake.lastBody());
    }

    /**
     * config 覆盖 core / idField / url。
     */
    @Test
    void configOverridesInstanceSettings() throws Exception {
        fake = new FakeSolr();
        SolrSink sink = new SolrSink().withUrl(fake.baseUrl(), "instance_core").withIdField("docId");
        DataEnvelope envelope = new DataEnvelope(new java.util.LinkedHashMap<>(Map.of("docId", "d-1", "v", "x")));
        envelope.setPipelineId("p");

        assertTrue(sink.write(envelope, Map.of("core", "cfg_core")));
        assertTrue(fake.lastPath().startsWith("/solr/cfg_core/"), "config.core 必须优先，实际 " + fake.lastPath());
        assertTrue(fake.lastBody().contains("\"docId\":\"d-1\""), "已给主键时不得被 traceId 覆盖，实际 " + fake.lastBody());
    }

    /**
     * 空数据与未配置地址：返回 false，不谎报成功。
     */
    @Test
    void emptyDataAndMissingUrlReturnFalse() {
        SolrSink sink = new SolrSink();
        assertFalse(sink.write(null, Map.of()), "空信封必须返回 false");
        assertFalse(sink.write(new DataEnvelope(Map.of()), Map.of()), "空业务数据必须返回 false");
        assertFalse(sink.write(new DataEnvelope(Map.of("a", 1)), Map.of()), "未配置地址必须返回 false");
        assertNull(sink.getDataSource(), "访问型 Sink 不暴露数据源");
        assertEquals("solr", sink.type());
    }

    /**
     * 非 2xx：返回 false 而不是抛出。
     */
    @Test
    void nonSuccessStatusReturnsFalse() throws Exception {
        fake = new FakeSolr();
        fake.status = 500;
        SolrSink sink = new SolrSink().withUrl(fake.baseUrl(), "logs");
        DataEnvelope envelope = new DataEnvelope(Map.of("a", 1));
        envelope.setTraceId("t");
        assertFalse(sink.write(envelope, Map.of()), "HTTP 500 必须返回 false");
    }

    /**
     * 嵌套结构：Map 必须转 JSON 文本落字段。
     */
    @Test
    void nestedValueIsSerializedAsJson() throws Exception {
        fake = new FakeSolr();
        SolrSink sink = new SolrSink().withUrl(fake.baseUrl(), "logs");
        DataEnvelope envelope = new DataEnvelope(new java.util.LinkedHashMap<>(Map.of(
                "payload", Map.of("k", "v"))));
        envelope.setTraceId("t");
        assertTrue(sink.write(envelope, Map.of()));
        // JSON 文本被再次转义后嵌入文档
        assertTrue(fake.lastBody().contains("\\\"k\\\":\\\"v\\\""),
                "嵌套结构必须转 JSON 文本，实际 " + fake.lastBody());
    }

    /**
     * SPI 索引可达性。
     */
    @Test
    void spiIndexRegistersSolrSink() throws Exception {
        try (var in = SolrSink.class.getClassLoader()
                .getResourceAsStream("META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink")) {
            assertTrue(in != null, "SPI 索引缺失：solr sink 将静默不可发现");
            String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(content.contains("solr=com.chua.solr.support.sink.SolrSink"),
                    "SPI 索引必须登记 solr 别名");
        }
    }
}