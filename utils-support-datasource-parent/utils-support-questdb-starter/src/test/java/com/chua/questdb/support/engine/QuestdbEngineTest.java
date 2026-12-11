package com.chua.questdb.support.engine;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link QuestdbEngine} 门户测试。
 *
 * <p>本机没有 QuestDB 服务端：用 JDK 内置 {@link HttpServer} 起一个本地桩，
 * 真实走 HTTP 链路（GET {@code /exec} + ILP POST {@code /write}），只替换外部数据库本身；
 * <b>真实 QuestDB 行为属未实测</b>。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class QuestdbEngineTest {

    /**
     * 本地 QuestDB 桩：记录 SQL，按预置返回 JSON。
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
                String sql = raw == null ? "" : URLDecoder.decode(
                        raw.startsWith("query=") ? raw.substring("query=".length()) : raw,
                        StandardCharsets.UTF_8);
                queries.add(sql);
                byte[] body = execBody.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.createContext("/write", exchange -> {
                writeRequests++;
                // 读完请求体，避免连接复用被半包阻塞
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
            });
            server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        List<String> queries() {
            return queries;
        }

        void reply(String json) {
            this.execBody = json;
        }

        int writeRequests() {
            return writeRequests;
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
     * 未配置连接：不可用、无执行器、不支持 SQL，写入显式失败。
     */
    @Test
    void withoutDataSourceDegrades() {
        QuestdbEngine engine = new QuestdbEngine();
        assertFalse(engine.isAvailable());
        assertEquals(null, engine.getExecutor());
        assertFalse(engine.supportsSql());
        // 无执行器时 Engine 接口 default 实现抛 UnsupportedOperationException（能力缺失的语义）
        assertThrows(UnsupportedOperationException.class,
                () -> engine.executeSql("SELECT * FROM t"));
        engine.close();
    }

    /**
     * SPI 索引可达：Engine.create("questdb") 必须拿到本实现（此前返回 null）。
     */
    @Test
    void spiResolvesQuestdbEngine() {
        Engine engine = Engine.create("questdb");
        assertNotNull(engine, "Engine.create(\"questdb\") 必须能解析到 QuestdbEngine");
        assertEquals("QuestdbEngine", engine.getClass().getSimpleName());
        engine.close();
    }

    /**
     * 查询：SQL 下推 + columns/dataset 解析成实体。
     */
    @Test
    void queryMapsColumnsToEntity() throws Exception {
        fake = new FakeQuestdb();
        fake.reply("{\"columns\":[{\"name\":\"host\",\"type\":\"SYMBOL\"},"
                + "{\"name\":\"cpu_util\",\"type\":\"DOUBLE\"}],"
                + "\"dataset\":[[\"node-1\",12.5],[\"node-2\",30.0]]}");

        try (QuestdbEngine engine = new QuestdbEngine()) {
            engine.addDataSource("default", fake.baseUrl(), null, null, null);
            assertTrue(engine.isAvailable());
            assertTrue(engine.supportsSql());

            List<Metric> rows = engine.query(Metric.class).list();
            assertEquals(2, rows.size(), "两行必须都映射出来，实际 " + rows);
            assertEquals("node-1", rows.get(0).getHost());
            assertEquals(12.5, rows.get(0).getCpuUtil(), 0.0001);
            assertEquals("node-2", rows.get(1).getHost());

            String sql = fake.queries().get(fake.queries().size() - 1);
            assertTrue(sql.startsWith("SELECT * FROM metric"), "表名必须由实体推导，实际 " + sql);
        }
    }

    /**
     * 查询条件：驼峰列名归一化为下划线，值以字面量内联并转义单引号。
     */
    @Test
    void queryNormalizesColumnsAndEscapesLiterals() throws Exception {
        fake = new FakeQuestdb();
        try (QuestdbEngine engine = new QuestdbEngine()) {
            engine.addDataSource("default", fake.baseUrl(), null, null, null);
            engine.query(Metric.class).eq(Metric::getCpuUtil, 12.5).list();
            String sql = fake.queries().get(fake.queries().size() - 1);
            assertTrue(sql.contains("cpu_util"), "驼峰列名必须归一化，实际 " + sql);

            engine.querySql("SELECT * FROM metric WHERE host = ?", "it's");
            String quoted = fake.queries().get(fake.queries().size() - 1);
            assertTrue(quoted.contains("'it''s'"), "字符串必须转义单引号，实际 " + quoted);
        }
    }

    /**
     * DELETE 必须带条件；UNDATE 明确不支持。
     */
    @Test
    void deleteRequiresWhereAndUpdateIsRejected() throws Exception {
        fake = new FakeQuestdb();
        try (QuestdbEngine engine = new QuestdbEngine()) {
            engine.addDataSource("default", fake.baseUrl(), null, null, null);

            assertThrows(IllegalStateException.class,
                    () -> engine.delete(Metric.class).remove(), "整表删除必须被拒绝");
            engine.delete(Metric.class).eq(Metric::getHost, "node-1").remove();
            String sql = fake.queries().get(fake.queries().size() - 1);
            assertTrue(sql.startsWith("DELETE FROM metric WHERE"), "删除必须携带 WHERE，实际 " + sql);

            assertThrows(UnsupportedOperationException.class,
                    () -> engine.update(Metric.class).set(Metric::getHost, "x").eq(Metric::getHost, "y").update());
        }
    }

    /**
     * 写入：store 走 ILP，桩必须收到 /write 请求（真实落库，不是内存旁路）。
     */
    @Test
    void storeWritesThroughIlp() throws Exception {
        fake = new FakeQuestdb();
        try (QuestdbEngine engine = new QuestdbEngine()) {
            engine.addDataSource("default", fake.baseUrl(), null, null, null)
                    .setSymbolColumn("host")
                    .setTimestampColumn("ts");

            Metric metric = new Metric();
            metric.setHost("node-1");
            metric.setCpuUtil(42.5);
            metric.setTs(1_767_000_000_000L);
            engine.store("metric", List.of(metric));

            assertEquals(1, fake.writeRequests(), "ILP 写入必须真实发出 HTTP 请求");
        }
    }

    /**
     * 表不存在按空表处理（QuestDB 返回 error 时不得抛异常）。
     */
    @Test
    void missingTableIsTreatedAsEmpty() throws Exception {
        fake = new FakeQuestdb();
        fake.reply("{\"error\":\"table does not exist\",\"query\":\"x\"}");
        try (QuestdbEngine engine = new QuestdbEngine()) {
            engine.addDataSource("default", fake.baseUrl(), null, null, null);
            assertTrue(engine.query(Metric.class).list().isEmpty(),
                    "表不存在必须按空表返回，而不是抛异常");
            assertTrue(engine.querySql("SELECT * FROM metric").isEmpty());
        }
    }

    /**
     * 执行器：queryPage 追加 LIMIT/OFFSET，execute 发出 DML。
     */
    @Test
    void executorPaginatesAndExecutesDml() throws Exception {
        fake = new FakeQuestdb();
        try (QuestdbEngine engine = new QuestdbEngine()) {
            engine.addDataSource("default", fake.baseUrl(), null, null, null);
            engine.queryPage("SELECT * FROM metric", 2, 10);
            String paged = fake.queries().get(fake.queries().size() - 1);
            assertTrue(paged.contains("LIMIT 10") && paged.contains("OFFSET 10"),
                    "分页必须下推 LIMIT/OFFSET，实际 " + paged);

            engine.executeSql("DELETE FROM metric WHERE host = ?", "node-1");
            String dml = fake.queries().get(fake.queries().size() - 1);
            assertTrue(dml.startsWith("DELETE FROM metric WHERE host = 'node-1'"), "实际 " + dml);
        }
    }

    /**
     * 状态与关闭：关闭后不可用、执行器为 null。
     */
    @Test
    void closeReleasesAndDegrades() throws Exception {
        fake = new FakeQuestdb();
        QuestdbEngine engine = new QuestdbEngine();
        engine.addDataSource("default", fake.baseUrl(), null, null, null);
        assertTrue(engine.isAvailable());
        engine.close();
        assertFalse(engine.isAvailable());
        assertEquals(null, engine.getExecutor());
    }

    /**
     * 测试实体（列名 host / cpu_util / ts）。
     */
    public static class Metric {
        private String host;
        private Double cpuUtil;
        private Long ts;

        public Metric() {
        }

        public String getHost() {
            return host;
        }

        public void setHost(String host) {
            this.host = host;
        }

        public Double getCpuUtil() {
            return cpuUtil;
        }

        public void setCpuUtil(Double cpuUtil) {
            this.cpuUtil = cpuUtil;
        }

        public Long getTs() {
            return ts;
        }

        public void setTs(Long ts) {
            this.ts = ts;
        }
    }
}