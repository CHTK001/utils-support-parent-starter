package com.chua.questdb.support.engine;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link QuestdbSeriesEngine} 门户测试：重构为复用 {@code QuestdbHttpClient} /
 * {@code QuestdbWriter} 后，用本地 HTTP 桩回归时序写入、曲线、指标发现与清理。
 *
 * <p>本机无 QuestDB 服务端，桩只替代外部数据库；真实链路属未实测。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class QuestdbSeriesEngineTest {

    /**
     * QuestDB HTTP 桩。
     */
    private static final class FakeQuestdb implements AutoCloseable {

        private final HttpServer server;
        private final List<String> queries = new CopyOnWriteArrayList<>();
        private volatile String execBody = "{\"columns\":[],\"dataset\":[]}";
        private volatile int writeRequests;

        FakeQuestdb() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/exec", exchange -> {
                String raw = exchange.getRequestURI().getQuery();
                queries.add(URLDecoder.decode(
                        raw == null ? "" : raw.replaceFirst("^query=", ""), StandardCharsets.UTF_8));
                byte[] body = execBody.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.createContext("/write", exchange -> {
                writeRequests++;
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
            });
            server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void reply(String json) {
            execBody = json;
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    private FakeQuestdb fake;

    @AfterEach
    void tearDown() {
        if (fake != null) {
            fake.close();
            fake = null;
        }
    }

    /**
     * SPI 构造降级：url 缺失时不可用，读返回空、写抛异常。
     */
    @Test
    void withoutUrlDegrades() {
        QuestdbSeriesEngine engine = new QuestdbSeriesEngine(new Properties());
        assertEquals("questdb", engine.engine());
        assertFalse(engine.isAvailable());
        assertTrue(engine.metrics("metric", 1L).isEmpty());
        assertTrue(engine.series("metric", 1L, "cpu", 1, "5m").isEmpty());
        assertEquals(0, engine.purge("metric", null, null, 0L));
        assertThrows(IllegalStateException.class,
                () -> engine.writePoint("metric", 1L, "cpu", 1.0, 0L));
        engine.close();
    }

    /**
     * 曲线：按 time/value 两列解析并做窗口均值。
     */
    @Test
    void seriesParsesPointsAndDownsamples() throws Exception {
        fake = new FakeQuestdb();
        String ts = "2026-12-11T00:00:01Z";
        fake.reply("{\"columns\":[{\"name\":\"timestamp\",\"type\":\"TIMESTAMP\"},"
                + "{\"name\":\"cpu\",\"type\":\"DOUBLE\"}],"
                + "\"dataset\":[[\"" + ts + "\",10.0],[\"" + ts + "\",30.0]]}");
        try (QuestdbSeriesEngine engine = new QuestdbSeriesEngine(fake.baseUrl(), null, null, null)) {
            assertTrue(engine.isAvailable());
            List<List<Object>> curve = engine.series("metric", 1L, "cpu", 1, "1m");
            assertEquals(1, curve.size(), "同一窗口两点必须合成一段，实际 " + curve);
            assertEquals(20.0, curve.get(0).get(1), "均值必须为 (10+30)/2");
        }
    }

    /**
     * 指标发现：只认数值列；表不存在按空返回。
     */
    @Test
    void metricsReadsNumericColumnsAndToleratesMissingTable() throws Exception {
        fake = new FakeQuestdb();
        fake.reply("{\"columns\":[{\"name\":\"monitor_id\",\"type\":\"SYMBOL\"},"
                + "{\"name\":\"cpu\",\"type\":\"DOUBLE\"},{\"name\":\"mem\",\"type\":\"LONG\"}],"
                + "\"dataset\":[[\"1\",1.0,2]]}");
        try (QuestdbSeriesEngine engine = new QuestdbSeriesEngine(fake.baseUrl(), null, null, null)) {
            assertEquals(List.of("cpu", "mem"), engine.metrics("metric", 1L));
        }

        fake.reply("{\"error\":\"table does not exist\"}");
        try (QuestdbSeriesEngine engine = new QuestdbSeriesEngine(fake.baseUrl(), null, null, null)) {
            assertTrue(engine.metrics("missing", 1L).isEmpty(), "表不存在必须按空返回");
            assertTrue(engine.series("missing", 1L, "cpu", 1, "5m").isEmpty());
            assertEquals(0, engine.purge("missing", null, null, 0L));
        }
    }

    /**
     * 写入走 ILP：桩必须收到 /write。
     */
    @Test
    void writePointGoesThroughIlp() throws Exception {
        fake = new FakeQuestdb();
        try (QuestdbSeriesEngine engine = new QuestdbSeriesEngine(fake.baseUrl(), null, null, null)) {
            engine.writePoint("metric", 1L, "cpu", 25.5, System.currentTimeMillis());
            assertEquals(1, fake.writeRequests, "writePoint 必须真实发出 ILP 请求");
        }
    }

    /**
     * 多指标且未指定 metricName：抛异常并列出候选。
     */
    @Test
    void ambiguousMetricThrows() throws Exception {
        fake = new FakeQuestdb();
        fake.reply("{\"columns\":[{\"name\":\"cpu\",\"type\":\"DOUBLE\"},"
                + "{\"name\":\"mem\",\"type\":\"DOUBLE\"}],\"dataset\":[[1.0,2.0]]}");
        try (QuestdbSeriesEngine engine = new QuestdbSeriesEngine(fake.baseUrl(), null, null, null)) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> engine.series("metric", 1L, null, 1, "5m"));
            assertTrue(error.getMessage().contains("cpu") && error.getMessage().contains("mem"),
                    "异常必须列出候选，实际 " + error.getMessage());
        }
    }

    /**
     * 关闭后不可用且拒绝写入。
     */
    @Test
    void closeDegrades() throws Exception {
        fake = new FakeQuestdb();
        QuestdbSeriesEngine engine = new QuestdbSeriesEngine(fake.baseUrl(), null, null, null);
        engine.close();
        assertFalse(engine.isAvailable());
        assertThrows(IllegalStateException.class,
                () -> engine.writePoint("metric", 1L, "cpu", 1.0, 0L));
    }

    /**
     * SPI 索引可达性。
     */
    @Test
    void spiIndexRegistersSeriesEngine() throws Exception {
        try (var in = QuestdbSeriesEngine.class.getClassLoader()
                .getResourceAsStream("META-INF/extensions/com.chua.common.support.lang.datasource.series.SeriesEngine")) {
            assertNotNull(in, "SPI 索引缺失");
            String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(content.contains("questdb=com.chua.questdb.support.engine.QuestdbSeriesEngine"));
        }
    }
}