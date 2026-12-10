package com.chua.greptimedb.support.engine;

import com.chua.common.support.lang.datasource.series.SeriesEngine;
import com.chua.greptimedb.support.client.GreptimeJdbcClient;
import com.chua.greptimedb.support.client.GreptimeJdbcClient.JdbcResult;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link GreptimeDbSeriesEngine} 门户测试。
 *
 * <p>本机没有 GreptimeDB 实例：用 {@link GreptimeJdbcClient} 的替身（只替换外部数据库）
 * 验证 SQL 拼装、结果映射、建表去重与错误分支；<b>真实链路属未实测</b>。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class GreptimeDbSeriesEngineTest {

    /**
     * 记录 SQL 与参数的 JDBC 客户端替身（不建连）。
     */
    private static final class RecordingClient extends GreptimeJdbcClient {

        private final List<String> sqls = new ArrayList<>();
        private final List<List<Object>> params = new ArrayList<>();
        private JdbcResult queryResult = new JdbcResult(List.of(), List.of());
        private RuntimeException queryFailure;
        private int updateResult = 1;

        RecordingClient() {
            super("jdbc:mysql://127.0.0.1:4002/public", null, null);
        }

        @Override
        public synchronized JdbcResult query(String sql, List<Object> values) {
            sqls.add(sql);
            params.add(values == null ? List.of() : List.copyOf(values));
            if (queryFailure != null) {
                throw queryFailure;
            }
            return queryResult;
        }

        @Override
        public synchronized int update(String sql, List<Object> values) {
            sqls.add(sql);
            params.add(values == null ? List.of() : List.copyOf(values));
            if (queryFailure != null) {
                throw queryFailure;
            }
            return updateResult;
        }
    }

    /**
     * 未配置 url：不可用但不抛异常；写路径显式拒绝。
     */
    @Test
    void withoutUrlDegradesToUnavailable() {
        GreptimeDbSeriesEngine engine = new GreptimeDbSeriesEngine(new Properties());
        assertEquals("greptimedb", engine.engine());
        assertFalse(engine.isAvailable());
        assertTrue(engine.metrics("metric_cpu", 1L).isEmpty());
        assertTrue(engine.series("metric_cpu", 1L, "cpu", 1, "5m").isEmpty());
        assertEquals(0, engine.purge("metric_cpu", null, null, 0L));
        assertThrows(IllegalStateException.class,
                () -> engine.writePoint("metric_cpu", 1L, "cpu", 1.0, System.currentTimeMillis()));
        engine.close();
    }

    /**
     * 写入：首次建表 + INSERT，重复写入不再执行 DDL。
     */
    @Test
    void writePointCreatesTableOnceAndInserts() {
        RecordingClient client = new RecordingClient();
        GreptimeDbSeriesEngine engine = new GreptimeDbSeriesEngine(client);
        long ts = 1_767_000_000_000L;

        engine.writePoint("metric_cpu", 1L, "cpu", 25.5, ts);
        assertEquals(2, client.sqls.size(), "首次写入应包含建表与插入，实际 " + client.sqls);
        assertTrue(client.sqls.get(0).startsWith("CREATE TABLE IF NOT EXISTS metric_cpu"),
                "建表语句必须带 IF NOT EXISTS，实际 " + client.sqls.get(0));
        assertTrue(client.sqls.get(0).contains("TIME INDEX"), "GreptimeDB 建表必须声明 TIME INDEX");
        assertEquals(List.of(new Timestamp(ts), 1L, "cpu", 25.5), client.params.get(1),
                "INSERT 参数顺序必须是 ts/monitor_id/metric/value");

        engine.writePoint("metric_cpu", 1L, "cpu", 26.5, ts + 1000);
        assertEquals(3, client.sqls.size(), "同一表第二次写入不得重复建表，实际 " + client.sqls);
    }

    /**
     * 曲线：SQL 用 date_bin + AVG 下推，结果按时间升序映射为 [[ts, avg]]。
     */
    @Test
    void seriesAggregatesInDatabaseAndMapsRows() {
        RecordingClient client = new RecordingClient();
        client.queryResult = new JdbcResult(
                List.of("bucket", "avg_value"),
                List.of(new Object[]{Timestamp.from(java.time.Instant.ofEpochMilli(1_000L)), 10.0},
                        new Object[]{Timestamp.from(java.time.Instant.ofEpochMilli(2_000L)), 30.0}));
        GreptimeDbSeriesEngine engine = new GreptimeDbSeriesEngine(client);

        List<List<Object>> curve = engine.series("metric_cpu", 1L, "cpu", 1, "5m");
        assertEquals(2, curve.size());
        assertEquals(1_000L, curve.get(0).get(0));
        assertEquals(10.0, curve.get(0).get(1));
        assertEquals(30.0, curve.get(1).get(1));

        String sql = client.sqls.get(0);
        assertTrue(sql.contains("date_bin(INTERVAL '300 SECOND'"), "5m 必须换算成 300 秒窗口，实际 " + sql);
        assertTrue(sql.contains("AVG(value)"), "均值必须在库侧聚合，实际 " + sql);
        assertTrue(sql.contains("GROUP BY bucket"), "必须按窗口分组，实际 " + sql);
        assertEquals(4, client.params.get(0).size(), "参数应为 monitorId/metric/起止时间");
    }

    /**
     * 指标发现：结果去重排序；表不存在按空数据返回。
     */
    @Test
    void metricsSortedAndMissingTableReturnsEmpty() {
        RecordingClient client = new RecordingClient();
        client.queryResult = new JdbcResult(List.of("metric"),
                List.of(new Object[]{"mem"}, new Object[]{"cpu"}));
        GreptimeDbSeriesEngine engine = new GreptimeDbSeriesEngine(client);
        assertEquals(List.of("cpu", "mem"), engine.metrics("metric_cpu", 1L));

        client.queryFailure = new RuntimeException("Table 'metric_cpu' doesn't exist");
        assertTrue(engine.metrics("metric_cpu", 1L).isEmpty(), "表不存在属首次访问，必须按空数据返回");
        assertTrue(engine.series("metric_cpu", 1L, "cpu", 1, "5m").isEmpty());
        assertEquals(0, engine.purge("metric_cpu", null, null, 0L));
    }

    /**
     * 清理：返回服务端真实删除行数，SQL 携带时间与可选维度条件。
     */
    @Test
    void purgeDeletesByTimeRangeAndReturnsCount() {
        RecordingClient client = new RecordingClient();
        client.updateResult = 7;
        GreptimeDbSeriesEngine engine = new GreptimeDbSeriesEngine(client);

        assertEquals(7, engine.purge("metric_cpu", 1L, "cpu", 1_000L));
        String sql = client.sqls.get(0);
        assertTrue(sql.startsWith("DELETE FROM metric_cpu WHERE ts < ?"), "必须按时间列删除，实际 " + sql);
        assertTrue(sql.contains("monitor_id = ?") && sql.contains("metric = ?"),
                "给了维度就必须带上条件，实际 " + sql);
        assertEquals(3, client.params.get(0).size());
    }

    /**
     * 多指标且未指定 metricName：必须抛异常并列出候选。
     */
    @Test
    void ambiguousMetricThrowsWithCandidates() {
        RecordingClient client = new RecordingClient();
        client.queryResult = new JdbcResult(List.of("metric"),
                List.of(new Object[]{"cpu"}, new Object[]{"mem"}));
        GreptimeDbSeriesEngine engine = new GreptimeDbSeriesEngine(client);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> engine.series("metric_cpu", 1L, null, 1, "5m"));
        assertTrue(error.getMessage().contains("cpu") && error.getMessage().contains("mem"),
                "异常必须列出候选指标，实际 " + error.getMessage());
    }

    /**
     * 非法标识符在触库前拒绝。
     */
    @Test
    void invalidIdentifiersRejectedBeforeBackend() {
        RecordingClient client = new RecordingClient();
        GreptimeDbSeriesEngine engine = new GreptimeDbSeriesEngine(client);
        assertThrows(IllegalArgumentException.class,
                () -> engine.writePoint("cpu;drop", 1L, "cpu", 1.0, 0L));
        assertThrows(IllegalArgumentException.class,
                () -> engine.series("metric_cpu", 1L, "cpu", 0, "5m"));
        assertTrue(client.sqls.isEmpty(), "入参非法时不得触库，实际 " + client.sqls);
    }

    /**
     * 关闭后写路径拒绝、读路径返回空。
     */
    @Test
    void closedEngineRejectsWrites() {
        GreptimeDbSeriesEngine engine = new GreptimeDbSeriesEngine(new RecordingClient());
        engine.close();
        engine.close();
        assertFalse(engine.isAvailable());
        assertThrows(IllegalStateException.class,
                () -> engine.writePoint("metric_cpu", 1L, "cpu", 1.0, 0L));
        assertTrue(engine.series("metric_cpu", 1L, "cpu", 1, "5m").isEmpty());
    }

    /**
     * SPI 索引可达性。
     */
    @Test
    void spiIndexRegistersGreptimedb() throws Exception {
        try (var in = GreptimeDbSeriesEngine.class.getClassLoader()
                .getResourceAsStream("META-INF/extensions/com.chua.common.support.lang.datasource.series.SeriesEngine")) {
            assertNotNull(in, "SPI 索引缺失：greptimedb 时序引擎将静默不可发现");
            String content = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(content.contains("greptimedb=com.chua.greptimedb.support.engine.GreptimeDbSeriesEngine"),
                    "SPI 索引必须登记 greptimedb 别名");
        }
    }

    /**
     * 状态快照：不含敏感信息，只有引擎名/可用性/已建表数。
     */
    @Test
    void statusIsSafeSnapshot() {
        RecordingClient client = new RecordingClient();
        GreptimeDbSeriesEngine engine = new GreptimeDbSeriesEngine(client);
        engine.writePoint("metric_cpu", 1L, "cpu", 1.0, 1_000L);
        Map<String, Object> status = engine.status();
        assertEquals("greptimedb", status.get("engine"));
        assertEquals(true, status.get("available"));
        assertEquals(1, status.get("tables"));
    }

    /**
     * 未使用 SQLException 的兼容性占位：确保引擎对 SQLException 也有统一包装。
     */
    @Test
    void sqlExceptionIsWrapped() {
        RecordingClient client = new RecordingClient();
        client.queryFailure = new RuntimeException(new SQLException("通信失败"));
        GreptimeDbSeriesEngine engine = new GreptimeDbSeriesEngine(client);
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> engine.series("metric_cpu", 1L, "cpu", 1, "5m"));
        assertTrue(error.getMessage().contains("GreptimeDB 曲线查询失败"));
    }

    /**
     * 窗口换算契约（全实现共享）。
     */
    @Test
    void windowMillisSharedContract() {
        assertEquals(300_000L, SeriesEngine.windowMillis("5m"));
        assertEquals(30_000L, SeriesEngine.windowMillis("30s"));
        assertEquals(300_000L, SeriesEngine.windowMillis("bogus"));
    }
}