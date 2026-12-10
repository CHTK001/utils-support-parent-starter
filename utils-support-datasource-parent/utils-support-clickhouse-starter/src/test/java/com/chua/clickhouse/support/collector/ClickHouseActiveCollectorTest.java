package com.chua.clickhouse.support.collector;

import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.engine.executor.SqlExecutor;
import com.chua.datasource.support.engine.JdbcEngine;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.collection.DataHandler;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ClickHouseActiveCollector} 门户测试：用真实 H2 内存库自证轮询链路。
 *
 * <p>门户口径：调用方经 {@link com.chua.datalake.support.spi.collection.ActiveCollector}
 * 的契约方法使用（registerMapping / setHandler / pollOnce / start / stop / getStatus），
 * 断言落在「新行被交付、游标推进后不重投、交付失败不推进游标（至少一次）」这些业务结论上。</p>
 *
 * <p><b>只替换数据源</b>：本机没有 ClickHouse，用 H2 承载同一套游标 SQL（{@code WHERE cursor > ?
 * ORDER BY cursor ASC LIMIT n} 为标准 SQL）；ClickHouse 真实链路属「未实测」。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ClickHouseActiveCollectorTest {

    /**
     * 建一个 H2 内存引擎（每用例独立库，避免相互污染）。
     */
    private static Engine h2Engine() {
        HikariDataSource ds = new HikariDataSource();
        ds.setJdbcUrl("jdbc:h2:mem:chcollector_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        ds.setUsername("sa");
        ds.setPassword("");
        ds.setMaximumPoolSize(2);
        JdbcEngine engine = new JdbcEngine() {
        };
        engine.addDataSource("default", new H2Source(ds));
        return engine;
    }

    /**
     * 建表并插入指定 ts 的行。
     */
    private static void seed(Engine engine, String table, String... names) {
        SqlExecutor executor = engine.getExecutor();
        executor.execute("create table " + table + " (ts bigint, name varchar(32))");
        long ts = 1;
        for (String name : names) {
            executor.execute("insert into " + table + " (ts, name) values (?, ?)", ts++, name);
        }
    }

    /**
     * 记录交付内容的处理器。
     */
    private static final class RecordingHandler implements DataHandler {
        private final List<DataEnvelope> received = new ArrayList<>();
        private final List<String> pipelineIds = new ArrayList<>();

        @Override
        public void handle(String pipelineId, DataEnvelope envelope) {
            pipelineIds.add(pipelineId);
            received.add(envelope);
        }
    }

    /**
     * 从信封里按列名取值（忽略 H2/ClickHouse 的列名大小写差异）。
     */
    private static String value(DataEnvelope envelope, String column) {
        Object value = envelope.getParsed().get(column);
        if (value == null) {
            value = envelope.getParsed().entrySet().stream()
                    .filter(e -> e.getKey().equalsIgnoreCase(column))
                    .map(Map.Entry::getValue)
                    .findFirst()
                    .orElse(null);
        }
        return value == null ? null : value.toString();
    }

    /**
     * 映射登记：空白忽略、非法 topic 拒绝、注销同时清游标。
     */
    @Test
    void registerAndUnregisterMappings() {
        ClickHouseActiveCollector collector = new ClickHouseActiveCollector(h2Engine());
        collector.registerMapping("metric_events", "pipe-1");
        collector.registerMapping("db.metric_events2", "pipe-2");
        collector.registerMapping("", "pipe-3");
        collector.registerMapping("metric_events3", null);
        assertEquals(Map.of("metric_events", "pipe-1", "db.metric_events2", "pipe-2"), collector.getMappings());
        assertEquals(2, collector.subscribedTopics().size());

        assertThrows(IllegalArgumentException.class, () -> collector.registerMapping("bad table", "pipe"));
        assertThrows(IllegalArgumentException.class, () -> collector.registerMapping("a.b.c", "pipe"));

        collector.unregisterMapping("metric_events");
        assertFalse(collector.getMappings().containsKey("metric_events"));
        collector.stop();
    }

    /**
     * 轮询链路：首批全量交付、游标推进后不重投、追加数据后只交付增量。
     */
    @Test
    void pollDeliversNewRowsOnceAndAdvancesCursor() {
        Engine engine = h2Engine();
        seed(engine, "metric_events", "a", "b", "c");
        try (ClickHouseActiveCollector collector = new ClickHouseActiveCollector(engine)) {
            RecordingHandler handler = new RecordingHandler();
            collector.setHandler(handler);
            collector.registerMapping("metric_events", "pipe-1");

            assertEquals(3, collector.pollOnce(), "首批必须交付全部 3 行");
            assertEquals(0, collector.pollOnce(), "游标已到边界，第二轮不得重投");
            List<String> names = handler.received.stream().map(e -> value(e, "name")).toList();
            assertEquals(List.of("a", "b", "c"), names, "交付顺序必须按游标升序");
            assertEquals("pipe-1", handler.pipelineIds.get(0));
            assertTrue(handler.received.get(0).getTopics().contains("metric_events"));

            engine.getExecutor().execute("insert into metric_events (ts, name) values (4, 'd')");
            assertEquals(1, collector.pollOnce(), "追加的行必须被交付");
            assertEquals("d", value(handler.received.get(3), "name"));
        }
        engine.close();
    }

    /**
     * 至少一次语义：交付抛异常时游标不推进，换回正常处理器后整批重投。
     */
    @Test
    void handlerFailureKeepsCursorSoBatchIsRedelivered() {
        Engine engine = h2Engine();
        seed(engine, "metric_events", "a", "b");
        try (ClickHouseActiveCollector collector = new ClickHouseActiveCollector(engine)) {
            collector.registerMapping("metric_events", "pipe-1");
            collector.setHandler((pipelineId, envelope) -> {
                throw new IllegalStateException("管线拒绝");
            });
            assertEquals(0, collector.pollOnce(), "交付抛异常时该批不计入交付数");
            assertEquals(1L, collector.getStatus().get("failed"), "失败轮次必须计数");
            assertTrue(String.valueOf(collector.getStatus().get("lastError")).contains("管线拒绝"),
                    "失败原因必须留痕，实际 " + collector.getStatus().get("lastError"));

            RecordingHandler handler = new RecordingHandler();
            collector.setHandler(handler);
            assertEquals(2, collector.pollOnce(), "游标未推进，整批必须重投");
            assertEquals(2, handler.received.size());
            assertEquals(2L, collector.getStatus().get("collected"));
        }
        engine.close();
    }

    /**
     * 批量上限：batchSize 限制单轮条数，游标停在批内最后一条。
     */
    @Test
    void batchSizeLimitsRowsPerRound() {
        Engine engine = h2Engine();
        seed(engine, "metric_events", "a", "b", "c");
        try (ClickHouseActiveCollector collector = new ClickHouseActiveCollector(engine, "ts", 50L, 2)) {
            RecordingHandler handler = new RecordingHandler();
            collector.setHandler(handler);
            collector.registerMapping("metric_events", "pipe-1");

            assertEquals(2, collector.pollOnce(), "单轮最多 batchSize 条");
            assertEquals(1, collector.pollOnce(), "剩余 1 条在下一轮交付");
            assertEquals(0, collector.pollOnce());
        }
        engine.close();
    }

    /**
     * 生命周期：未配置连接启动必须显式失败；正常启动/停止幂等，状态可见。
     */
    @Test
    void lifecycleIsIdempotentAndReportsStatus() throws Exception {
        ClickHouseActiveCollector unavailable = new ClickHouseActiveCollector(new Properties());
        assertFalse(unavailable.isRunning());
        assertThrows(IllegalStateException.class, () -> unavailable.start(8123),
                "未配置连接时启动必须失败，不能假装在跑");
        assertEquals("CLICKHOUSE", unavailable.protocol());
        assertEquals(8123, unavailable.defaultPort());
        assertEquals(Boolean.FALSE, unavailable.getStatus().get("available"));

        Engine engine = h2Engine();
        seed(engine, "metric_events", "a");
        ClickHouseActiveCollector collector = new ClickHouseActiveCollector(engine);
        RecordingHandler handler = new RecordingHandler();
        collector.setHandler(handler);
        collector.registerMapping("metric_events", "pipe-1");
        collector.start(8123);
        collector.start(8123);
        assertTrue(collector.isRunning());
        assertEquals("CLICKHOUSE", collector.getStatus().get("protocol"));
        assertEquals(1, collector.getStatus().get("mappings"));
        collector.stop();
        collector.stop();
        assertFalse(collector.isRunning());
        engine.close();
    }

    /**
     * SPI 索引可达性：注册文件必须登记 clickhouse 别名，否则运行期静默不可发现。
     */
    @Test
    void spiIndexRegistersClickhouse() throws Exception {
        try (var in = ClickHouseActiveCollector.class.getClassLoader()
                .getResourceAsStream("META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector")) {
            assertNotNull(in, "SPI 索引缺失：ClickHouse 主动采集器将静默不可发现");
            String content = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(content.contains("clickhouse=com.chua.clickhouse.support.collector.ClickHouseActiveCollector"),
                    "SPI 索引必须登记 clickhouse 别名");
        }
    }

    /**
     * H2 数据源适配器（测试专用）。
     */
    private static final class H2Source implements EngineDataSource<DataSource> {

        private final DataSource dataSource;

        H2Source(DataSource dataSource) {
            this.dataSource = dataSource;
        }

        @Override
        public String name() {
            return "default";
        }

        @Override
        public DataSource getSource() {
            return dataSource;
        }

        @Override
        public EngineDataSource<DataSource> setSource(Object source) {
            throw new UnsupportedOperationException("测试数据源不支持替换");
        }

        @Override
        public Dialect getDialect() {
            return Dialect.require("h2");
        }

        @Override
        public EngineDataSource<DataSource> setDialect(Dialect dialect) {
            return this;
        }

        @Override
        public String url() {
            return null;
        }

        @Override
        public String username() {
            return null;
        }

        @Override
        public String password() {
            return null;
        }
    }
}