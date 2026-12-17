package com.chua.sonnetdb.support.engine;

import com.chua.common.support.lang.datasource.series.SeriesEngine;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.sonnetdb.support.FakeSonnetdb;
import com.chua.sonnetdb.support.client.SonnetdbSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SonnetdbSeriesEngine} 门户测试：真实 HTTP 链路 + 本地 {@link FakeSonnetdb} 桩，
 * 只替换外部数据库本身；真实 SonnetDB 服务端行为属未实测。
 *
 * @author CH
 * @since 4.0.0.51
 */
class SonnetdbSeriesEngineTest {

    /**
     * 本地桩
     */
    private FakeSonnetdb server;

    /**
     * 被测引擎
     */
    private SonnetdbSeriesEngine engine;

    /**
     * 起桩与引擎（地址带库路径）。
     *
     * @throws IOException 端口绑定失败
     */
    @BeforeEach
    void setUp() throws IOException {
        server = new FakeSonnetdb();
        engine = new SonnetdbSeriesEngine(SonnetdbSettings.of(server.baseUrl() + "/metrics"));
    }

    /**
     * 释放引擎与桩。
     */
    @AfterEach
    void tearDown() {
        engine.close();
        server.close();
    }

    @Test
    void spiResolvesSeriesEngine() {
        Properties properties = new Properties();
        properties.setProperty("url", server.baseUrl() + "/metrics");
        SeriesEngine resolved = ServiceProvider.of(SeriesEngine.class).getNewExtension("sonnetdb", properties);

        assertNotNull(resolved);
        assertTrue(resolved instanceof SonnetdbSeriesEngine);
        assertEquals("sonnetdb", resolved.engine());
        ((SonnetdbSeriesEngine) resolved).close();
    }

    @Test
    void propertiesConstructorDerivesDatabaseFromUrl() {
        Properties properties = new Properties();
        properties.setProperty("url", server.baseUrl() + "/metrics");
        SonnetdbSeriesEngine fromSpi = new SonnetdbSeriesEngine(properties);

        assertTrue(fromSpi.isAvailable());
        assertEquals("sonnetdb", fromSpi.engine());
        fromSpi.close();
    }

    @Test
    void writePointUsesLineProtocol() {
        engine.writePoint("cpu", 7L, "usage", 0.71d, 1713676800000L);

        assertEquals("cpu,monitor_id=7 usage=0.71 1713676800000", server.writeBodies().get(0));
        assertTrue(server.writeQueries().get(0).contains("db=metrics"));
        assertTrue(server.writeQueries().get(0).contains("precision=ms"));
    }

    @Test
    void writePointRejectsIllegalInput() {
        assertThrows(IllegalArgumentException.class,
                () -> engine.writePoint("bad name", 1L, "usage", 1d, 1L));
        assertThrows(IllegalArgumentException.class,
                () -> engine.writePoint("cpu", 1L, "bad-name", 1d, 1L));
        assertThrows(IllegalArgumentException.class,
                () -> engine.writePoint("cpu", 1L, "usage", Double.NaN, 1L));
    }

    @Test
    void writePointThrowsWhenNotConfigured() {
        SonnetdbSeriesEngine noDatabase = new SonnetdbSeriesEngine(SonnetdbSettings.of(server.baseUrl()));

        assertFalse(noDatabase.isAvailable());
        assertThrows(IllegalStateException.class,
                () -> noDatabase.writePoint("cpu", 1L, "usage", 1d, 1L));
        noDatabase.close();
    }

    @Test
    void metricsReturnsNumericFieldsSorted() {
        server.onSql(sql -> FakeSonnetdb.Reply.ndjson(FakeSonnetdb.select(
                List.of("time", "monitor_id", "usage", "note"),
                List.of(FakeSonnetdb.row(1713676800000L, "7", 0.71d, "ok")))));

        List<String> metrics = engine.metrics("cpu", 7L);

        assertEquals(List.of("usage"), metrics);
        assertTrue(server.statements().get(0).contains("WHERE monitor_id = '7'"));
        assertTrue(server.statements().get(0).endsWith("LIMIT 1"));
    }

    @Test
    void metricsReturnsEmptyWhenMeasurementMissing() {
        server.onSql(sql -> FakeSonnetdb.Reply.error(400, "sql_error", "Unknown table 'cpu'"));

        assertTrue(engine.metrics("cpu", 7L).isEmpty());
    }

    @Test
    void seriesDownsamplesIntoWindowBuckets() {
        server.onSql(sql -> FakeSonnetdb.Reply.ndjson(FakeSonnetdb.select(
                List.of("time", "usage"),
                List.of(FakeSonnetdb.row(0L, 1.0d),
                        FakeSonnetdb.row(1000L, 3.0d),
                        FakeSonnetdb.row(300000L, 5.0d)))));

        List<List<Object>> curve = engine.series("cpu", 7L, "usage", 1, "5m");

        assertEquals(2, curve.size());
        assertEquals(0L, ((Number) curve.get(0).get(0)).longValue());
        assertEquals(2.0d, ((Number) curve.get(0).get(1)).doubleValue(), 1.0e-9);
        assertEquals(300000L, ((Number) curve.get(1).get(0)).longValue());
        String sql = server.statements().get(0);
        assertTrue(sql.startsWith("SELECT time, usage FROM cpu WHERE monitor_id = '7'"));
        assertTrue(sql.contains("ORDER BY time"));
    }

    @Test
    void seriesWithAmbiguousMetricThrows() {
        server.onSql(sql -> FakeSonnetdb.Reply.ndjson(FakeSonnetdb.select(
                List.of("time", "monitor_id", "usage", "load"),
                List.of(FakeSonnetdb.row(1L, "7", 0.5d, 2.0d)))));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> engine.series("cpu", 7L, null, 1, "5m"));

        assertTrue(error.getMessage().contains("usage"));
        assertTrue(error.getMessage().contains("load"));
    }

    @Test
    void seriesRejectsNonPositiveHours() {
        assertThrows(IllegalArgumentException.class, () -> engine.series("cpu", 7L, "usage", 0, "5m"));
    }

    @Test
    void purgeDeletesRowsBeforeTimestamp() {
        server.onSql(sql -> FakeSonnetdb.Reply.ndjson(FakeSonnetdb.affected(3)));
        assertEquals(3, engine.purge("cpu", 7L, "usage", 1000L));
        assertEquals("DELETE FROM cpu WHERE time < 1000 AND monitor_id = '7'", server.statements().get(0));

        server.onSql(sql -> FakeSonnetdb.Reply.ndjson(FakeSonnetdb.affected(0)));
        assertEquals(-1, engine.purge("cpu", null, null, 2000L));
        assertEquals("DELETE FROM cpu WHERE time < 2000", server.statements().get(1));
    }

    @Test
    void closedEngineDeclaresUnavailable() {
        engine.close();

        assertFalse(engine.isAvailable());
        assertTrue(engine.metrics("cpu", 1L).isEmpty());
        assertTrue(engine.series("cpu", 1L, "usage", 1, "5m").isEmpty());
        assertEquals(0, engine.purge("cpu", 1L, "usage", 1L));
        assertThrows(IllegalStateException.class,
                () -> engine.writePoint("cpu", 1L, "usage", 1d, 1L));
    }
}
