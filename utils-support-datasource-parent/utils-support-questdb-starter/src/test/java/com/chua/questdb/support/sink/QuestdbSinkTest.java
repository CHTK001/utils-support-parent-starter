package com.chua.questdb.support.sink;

import com.chua.datalake.support.model.DataEnvelope;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link QuestdbSink} 门户测试：用本地 HTTP 桩接收 ILP 写入，断言写入真实发生与失败语义。
 *
 * @author CH
 * @since 4.0.0.51
 */
class QuestdbSinkTest {

    /**
     * QuestDB 写入桩。
     */
    private static final class FakeQuestdb implements AutoCloseable {

        private final HttpServer server;
        private final CopyOnWriteArrayList<String> bodies = new CopyOnWriteArrayList<>();

        FakeQuestdb() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/write", exchange -> {
                bodies.add(new String(exchange.getRequestBody().readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8));
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
            });
            server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        int writes() {
            return bodies.size();
        }

        String lastBody() {
            return bodies.isEmpty() ? "" : bodies.get(bodies.size() - 1);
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
     * 正常写入：measurement 取 pipelineId，tag 与 field 都落到 ILP。
     */
    @Test
    void writeSendsIlpLine() throws Exception {
        fake = new FakeQuestdb();
        QuestdbSink sink = new QuestdbSink()
                .withConnection(fake.baseUrl(), null, null, null)
                .withMeasurement(null, "host");

        Map<String, Object> parsed = new LinkedHashMap<>();
        parsed.put("cpu", 12.5);
        parsed.put("host", "node-1");
        parsed.put("payload", Map.of("k", "v"));
        parsed.put("_cdc_op", "c");
        DataEnvelope envelope = new DataEnvelope(parsed);
        envelope.setPipelineId("metric");
        envelope.setTopics(Set.of("metric"));
        envelope.setTimestamp(1_767_000_000_000L);

        assertTrue(sink.write(envelope, Map.of()));
        assertEquals(1, fake.writes(), "必须真实发出 ILP 写入请求");
        String body = fake.lastBody();
        assertTrue(body.contains("metric"), "measurement 必须是 pipelineId，实际 " + body);
        assertTrue(body.contains("host=node-1"), "tag 必须写入，实际 " + body);
        assertTrue(body.contains("cpu=12.5"), "数值 field 必须写入，实际 " + body);
        assertFalse(body.contains("_cdc_op"), "CDC 元数据列必须跳过，实际 " + body);
        sink.stop();
    }

    /**
     * 未配置连接与空数据：返回 false，不谎报成功。
     */
    @Test
    void missingConnectionAndEmptyDataReturnFalse() {
        QuestdbSink sink = new QuestdbSink();
        assertFalse(sink.write(null, Map.of()), "空信封必须返回 false");
        assertFalse(sink.write(new DataEnvelope(Map.of()), Map.of()), "空业务数据必须返回 false");
        assertFalse(sink.write(new DataEnvelope(Map.of("a", 1)), Map.of()), "未配置连接必须返回 false");

        assertEquals("questdb", sink.type());
        assertNull(sink.getDataSource(), "访问型 Sink 不暴露数据源");
    }

    /**
     * config 覆盖 measurement 与 tags。
     */
    @Test
    void configOverridesInstanceSettings() throws Exception {
        fake = new FakeQuestdb();
        QuestdbSink sink = new QuestdbSink()
                .withConnection(fake.baseUrl(), null, null, null)
                .withMeasurement("instance_m", null);

        DataEnvelope envelope = new DataEnvelope(new LinkedHashMap<>(Map.of(
                "region", "cn", "value", 3.0)));
        envelope.setPipelineId("p");

        assertTrue(sink.write(envelope, Map.of("measurement", "cfg_m", "tags", "region")));
        String body = fake.lastBody();
        assertTrue(body.contains("cfg_m"), "config.measurement 必须优先，实际 " + body);
        assertTrue(body.contains("region=cn"), "config.tags 必须生效，实际 " + body);
        sink.stop();
    }

    /**
     * 只有 tag 没有 field（或全被跳过）时返回 false。
     */
    @Test
    void noFieldColumnsReturnFalse() throws Exception {
        fake = new FakeQuestdb();
        QuestdbSink sink = new QuestdbSink()
                .withConnection(fake.baseUrl(), null, null, null)
                .withMeasurement("m", "host");

        DataEnvelope envelope = new DataEnvelope(new LinkedHashMap<>(Map.of("host", "node-1")));
        envelope.setPipelineId("p");
        assertFalse(sink.write(envelope, Map.of()), "只有 tag 无 field 必须返回 false");
        assertEquals(0, fake.writes());
        sink.stop();
    }

    /**
     * SPI 索引可达性。
     */
    @Test
    void spiIndexRegistersQuestdbSink() throws Exception {
        try (var in = QuestdbSink.class.getClassLoader()
                .getResourceAsStream("META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink")) {
            assertTrue(in != null, "SPI 索引缺失：questdb sink 将静默不可发现");
            String content = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(content.contains("questdb=com.chua.questdb.support.sink.QuestdbSink"),
                    "SPI 索引必须登记 questdb 别名");
        }
    }
}