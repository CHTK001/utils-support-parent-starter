package com.chua.influxdb.support.sink;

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
 * {@link InfluxdbSink} 门户测试：用本地 HTTP 桩替代真实 InfluxDB，
 * 断言写入路径、行协议内容与失败语义。
 *
 * @author CH
 * @since 4.0.0.51
 */
class InfluxdbSinkTest {

    /**
     * 本地写入桩：记录路径与请求体，按预置状态码响应。
     */
    private static final class FakeInflux implements AutoCloseable {

        private final HttpServer server;
        private final List<String> paths = new CopyOnWriteArrayList<>();
        private final List<String> bodies = new CopyOnWriteArrayList<>();
        private volatile int status = 204;

        FakeInflux() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api", exchange -> {
                paths.add(exchange.getRequestURI().toString());
                bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                int code = status;
                if (code == 204) {
                    exchange.sendResponseHeaders(204, -1);
                } else {
                    byte[] body = "rejected".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(code, body.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(body);
                    }
                }
                exchange.close();
            });
            server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        String lastPath() {
            return paths.get(paths.size() - 1);
        }

        String lastBody() {
            return bodies.get(bodies.size() - 1);
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    private FakeInflux fake;

    @AfterEach
    void tearDown() {
        if (fake != null) {
            fake.close();
            fake = null;
        }
    }

    /**
     * v2 写入：路径带 org/bucket/precision，行协议包含 tag 与 field 类型。
     */
    @Test
    void v2WriteBuildsLineProtocol() throws Exception {
        fake = new FakeInflux();
        InfluxdbSink sink = new InfluxdbSink()
                .withUrl(fake.baseUrl())
                .withV2("datalake", "chua", "tok")
                .withMeasurement(null, "host");

        DataEnvelope envelope = new DataEnvelope(new java.util.LinkedHashMap<>(Map.of(
                "cpu", 12.5, "count", 7, "host", "node-1", "ok", true)));
        envelope.setPipelineId("metric");
        envelope.setTimestamp(1_767_000_000_000L);

        assertTrue(sink.write(envelope, Map.of()));
        String path = fake.lastPath();
        assertTrue(path.startsWith("/api/v2/write?"), "必须走 v2 写入端点，实际 " + path);
        assertTrue(path.contains("bucket=datalake") && path.contains("org=chua")
                && path.contains("precision=ms"), "查询参数缺失，实际 " + path);

        String body = fake.lastBody();
        assertTrue(body.startsWith("metric,host=node-1 "), "measurement/tag 部分不合法，实际 " + body);
        assertTrue(body.contains("cpu=12.5"), "浮点字段必须原样，实际 " + body);
        assertTrue(body.contains("count=7i"), "整数字段必须带 i 后缀，实际 " + body);
        assertTrue(body.contains("ok=true"), "布尔字段必须小写，实际 " + body);
        assertTrue(body.endsWith(" 1767000000000"), "时间戳必须是毫秒，实际 " + body);
    }

    /**
     * v3 写入：路径为 /api/v3/write_lp?db=...&precision=millisecond。
     */
    @Test
    void v3WriteUsesWriteLpEndpoint() throws Exception {
        fake = new FakeInflux();
        InfluxdbSink sink = new InfluxdbSink()
                .withUrl(fake.baseUrl())
                .withV3("datalake", "tok");

        DataEnvelope envelope = new DataEnvelope(Map.of("v", 1.0));
        envelope.setPipelineId("metric");

        assertTrue(sink.write(envelope, Map.of()));
        String path = fake.lastPath();
        assertTrue(path.startsWith("/api/v3/write_lp?"), "必须走 v3 写入端点，实际 " + path);
        assertTrue(path.contains("db=datalake") && path.contains("precision=millisecond"),
                "v3 查询参数缺失，实际 " + path);
    }

    /**
     * 行协议转义：measurement / tag 值里的逗号、空格、等号必须转义；字符串字段转义引号。
     */
    @Test
    void lineProtocolEscapesSpecialCharacters() throws Exception {
        fake = new FakeInflux();
        InfluxdbSink sink = new InfluxdbSink()
                .withUrl(fake.baseUrl())
                .withV2("b", "o", null)
                .withMeasurement("my measure", "host");

        DataEnvelope envelope = new DataEnvelope(new java.util.LinkedHashMap<>(Map.of(
                "host", "a,b c=d", "note", "say \"hi\"")));
        envelope.setPipelineId("p");

        assertTrue(sink.write(envelope, Map.of()));
        String body = fake.lastBody();
        assertTrue(body.startsWith("my\\ measure,host=a\\,b\\ c\\=d "),
                "measurement 与 tag 必须转义，实际 " + body);
        assertTrue(body.contains("note=\"say \\\"hi\\\"\""),
                "字符串字段必须转义引号，实际 " + body);
    }

    /**
     * 配置缺失与空数据：返回 false，不谎报成功。
     */
    @Test
    void missingConfigAndEmptyDataReturnFalse() throws Exception {
        InfluxdbSink sink = new InfluxdbSink();
        assertFalse(sink.write(new DataEnvelope(Map.of()), Map.of()), "空数据必须返回 false");
        assertFalse(sink.write(new DataEnvelope(Map.of("a", 1)), Map.of()), "未配置地址必须返回 false");

        fake = new FakeInflux();
        InfluxdbSink noBucket = new InfluxdbSink().withUrl(fake.baseUrl());
        assertFalse(noBucket.write(new DataEnvelope(Map.of("a", 1)), Map.of()),
                "v2 缺 bucket/org 必须返回 false");

        assertNull(sink.getDataSource());
        assertEquals("influxdb", sink.type());
    }

    /**
     * 非 2xx：返回 false 而不是抛出（管线按 DataSink 契约处理）。
     */
    @Test
    void nonSuccessStatusReturnsFalse() throws Exception {
        fake = new FakeInflux();
        fake.status = 400;
        InfluxdbSink sink = new InfluxdbSink().withUrl(fake.baseUrl()).withV2("b", "o", null);
        DataEnvelope envelope = new DataEnvelope(Map.of("a", 1));
        envelope.setPipelineId("p");
        assertFalse(sink.write(envelope, Map.of()), "HTTP 400 必须返回 false");
    }

    /**
     * config 覆盖实例配置：measurement 与 tags 都按本次 config 生效。
     */
    @Test
    void configOverridesInstanceSettings() throws Exception {
        fake = new FakeInflux();
        InfluxdbSink sink = new InfluxdbSink()
                .withUrl(fake.baseUrl())
                .withV2("b", "o", null)
                .withMeasurement("instance_m", null);

        DataEnvelope envelope = new DataEnvelope(new java.util.LinkedHashMap<>(Map.of(
                "region", "cn", "value", 3.0)));
        envelope.setPipelineId("p");

        assertTrue(sink.write(envelope, Map.of("measurement", "cfg_m", "tags", "region")));
        String body = fake.lastBody();
        assertTrue(body.startsWith("cfg_m,region=cn "), "config 必须覆盖实例配置，实际 " + body);
    }

    /**
     * SPI 索引可达性。
     */
    @Test
    void spiIndexRegistersInfluxdbSink() throws Exception {
        try (var in = InfluxdbSink.class.getClassLoader()
                .getResourceAsStream("META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink")) {
            assertTrue(in != null, "SPI 索引缺失：influxdb sink 将静默不可发现");
            String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(content.contains("influxdb=com.chua.influxdb.support.sink.InfluxdbSink"),
                    "SPI 索引必须登记 influxdb 别名");
        }
    }
}