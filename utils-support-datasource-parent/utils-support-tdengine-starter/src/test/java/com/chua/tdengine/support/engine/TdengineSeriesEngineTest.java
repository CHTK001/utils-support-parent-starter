package com.chua.tdengine.support.engine;

import com.chua.common.support.lang.datasource.series.SeriesEngine;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.tdengine.support.FakeTdengine;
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
 * {@link TdengineSeriesEngine} 门户测试：真实 HTTP（本地 {@link FakeTdengine} 桩），
 * 只替换 TDengine taosAdapter；真实实例未实测。
 *
 * @author CH
 * @since 4.0.0.51
 */
class TdengineSeriesEngineTest {

    /**
     * 桩
     */
    private FakeTdengine server;

    /**
     * 被测引擎
     */
    private TdengineSeriesEngine engine;

    /**
     * 起桩与引擎。
     *
     * @throws IOException 端口绑定失败
     */
    @BeforeEach
    void setUp() throws IOException {
        server = new FakeTdengine();
        engine = new TdengineSeriesEngine(server.baseUrl(), "monitor", "root", "taosdata");
    }

    /**
     * 释放。
     */
    @AfterEach
    void tearDown() {
        engine.close();
        server.close();
    }

    @Test
    void spiResolvesSeriesEngine() {
        Properties properties = new Properties();
        properties.setProperty("url", server.baseUrl());
        properties.setProperty("database", "monitor");
        properties.setProperty("username", "root");
        properties.setProperty("password", "taosdata");

        SeriesEngine resolved = ServiceProvider.of(SeriesEngine.class).getNewExtension("tdengine", properties);

        assertNotNull(resolved);
        assertTrue(resolved instanceof TdengineSeriesEngine);
        assertEquals("tdengine", resolved.engine());
        ((TdengineSeriesEngine) resolved).close();
    }

    @Test
    void writePointUsesSchemalessLineProtocol() {
        engine.writePoint("cpu", 7L, "usage", 0.71d, 1713676800000L);

        assertEquals("cpu,monitor_id=7 usage=0.71 1713676800000", server.writeBodies().get(0));
        assertTrue(server.writeQueries().get(0).contains("db=monitor"));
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
    void engineWithoutDatabaseIsUnavailable() {
        TdengineSeriesEngine noDb = new TdengineSeriesEngine(server.baseUrl(), null, "root", "taosdata");

        assertFalse(noDb.isAvailable());
        assertThrows(IllegalStateException.class,
                () -> noDb.writePoint("cpu", 1L, "usage", 1d, 1L));
        noDb.close();
    }

    @Test
    void metricsReturnsNumericFieldsSorted() {
        server.onSql(sql -> FakeTdengine.success(
                List.of("_ts", "monitor_id", "usage", "note"),
                List.of(FakeTdengine.row(1713676800000L, 7, 0.71d, "ok"))));

        List<String> metrics = engine.metrics("cpu", 7L);

        assertEquals(List.of("usage"), metrics);
        assertTrue(server.sqlStatements().get(0).contains("WHERE monitor_id = '7'"));
        assertTrue(server.sqlStatements().get(0).endsWith("LIMIT 1"));
    }

    @Test
    void metricsReturnsEmptyWhenTableMissing() {
        server.onSql(sql -> FakeTdengine.error(8, "Table does not exist"));

        assertTrue(engine.metrics("cpu", 7L).isEmpty());
    }

    @Test
    void seriesDownsamplesIntoWindowBuckets() {
        server.onSql(sql -> FakeTdengine.success(
                List.of("_ts", "usage"),
                List.of(FakeTdengine.row(0L, 1.0d),
                        FakeTdengine.row(1000L, 3.0d),
                        FakeTdengine.row(300000L, 5.0d))));

        List<List<Object>> curve = engine.series("cpu", 7L, "usage", 1, "5m");

        assertEquals(2, curve.size());
        assertEquals(0L, ((Number) curve.get(0).get(0)).longValue());
        assertEquals(2.0d, ((Number) curve.get(0).get(1)).doubleValue(), 1.0e-9);
        String sql = server.sqlStatements().get(0);
        assertTrue(sql.startsWith("SELECT _ts, usage FROM cpu WHERE monitor_id = '7'"), sql);
        assertTrue(sql.contains("ORDER BY _ts"));
    }

    @Test
    void seriesParsesIsoTimestampRows() {
        server.onSql(sql -> FakeTdengine.success(
                List.of("_ts", "usage"),
                List.of(FakeTdengine.row("2026-12-17T06:00:24.028Z", 0.5d))));

        List<List<Object>> curve = engine.series("cpu", 7L, "usage", 1, "5m");

        assertEquals(1, curve.size());
        long expected = java.time.Instant.parse("2026-12-17T06:00:24.028Z").toEpochMilli();
        assertEquals((expected / 300_000L) * 300_000L, ((Number) curve.get(0).get(0)).longValue());
        assertEquals(0.5d, ((Number) curve.get(0).get(1)).doubleValue(), 1.0e-9);
    }

    @Test
    void seriesWithAmbiguousMetricThrows() {
        server.onSql(sql -> FakeTdengine.success(
                List.of("_ts", "monitor_id", "usage", "load"),
                List.of(FakeTdengine.row(1L, 7, 0.5d, 2.0d))));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> engine.series("cpu", 7L, null, 1, "5m"));

        assertTrue(error.getMessage().contains("usage"));
        assertTrue(error.getMessage().contains("load"));
    }

    @Test
    void purgeReturnsAffectedOrUnknown() {
        server.onSql(sql -> FakeTdengine.affected(2));
        assertEquals(2, engine.purge("cpu", 7L, "usage", 1000L));
        assertEquals("DELETE FROM cpu WHERE _ts < 1000 AND monitor_id = '7'", server.sqlStatements().get(0));

        server.onSql(sql -> FakeTdengine.affected(0));
        assertEquals(-1, engine.purge("cpu", null, null, 2000L));
        assertEquals("DELETE FROM cpu WHERE _ts < 2000", server.sqlStatements().get(1));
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

    @Test
    void writeBatchDelegatesEachPoint() {
        engine.writeBatch("cpu", 7L, java.util.Map.of("usage", 0.5d, "load", 1.0d), 1713676800000L);

        assertEquals(2, server.writeBodies().size());
        assertTrue(server.writeBodies().get(0).startsWith("cpu,monitor_id=7 "));
        assertTrue(server.writeBodies().get(1).startsWith("cpu,monitor_id=7 "));
    }

    @Test
    void seriesRejectsNonPositiveHours() {
        assertThrows(IllegalArgumentException.class, () -> engine.series("cpu", 7L, "usage", 0, "5m"));
    }

    @Test
    void purgeReturnsZeroWhenUnavailable() {
        TdengineSeriesEngine noDb = new TdengineSeriesEngine(server.baseUrl(), null, "root", "taosdata");

        assertEquals(0, noDb.purge("cpu", 1L, "usage", 1L));
        noDb.close();
    }

    @Test
    void metricsWithoutMonitorFilterOmitsWhere() {
        server.onSql(sql -> FakeTdengine.success(
                List.of("_ts", "monitor_id", "usage"),
                List.of(FakeTdengine.row(1L, 7, 0.5d))));

        engine.metrics("cpu", null);

        assertEquals("SELECT * FROM cpu LIMIT 1", server.sqlStatements().get(0));
    }
}
