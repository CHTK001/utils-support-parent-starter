package com.chua.datalake.support.history;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.model.DeltaEvent;
import com.chua.datalake.support.model.DeltaPage;
import com.chua.datalake.support.model.DeltaShardStat;
import com.chua.datalake.support.model.DeltaTimeRange;
import com.chua.datalake.support.sink.HistorySink;
import com.chua.datalake.support.spi.history.DeltaHistoryStore;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DeltaHistoryStore} 门户测试：经 SPI 取实例、真实 H2 落盘、时间旅行回读。
 *
 * <p>门户口径：调用方只经 {@code ServiceProvider.of(DeltaHistoryStore.class)} 取实例，
 * 用 {@code append / asOfSeq / asOfTime / configVersions} 使用（数据源经门户实现
 * 的 {@code withDataSource} 注入，属实现接线不属门户断言对象）。
 * 断言落在「写进去能按位点/时刻读回、配置版本递增不覆盖」。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
class DeltaHistoryStoreTest {

    /** 真实 H2 内存库（MODE=MySQL 口径与生产一致）。 */
    private DataSource dataSource(String name) {
        HikariDataSource ds = new HikariDataSource();
        ds.setJdbcUrl("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        ds.setUsername("sa");
        ds.setPassword("");
        ds.setMaximumPoolSize(2);
        return ds;
    }

    /** 经 SPI 门户取 jdbc 实现并注入数据源（接线动作，不在断言范围）。 */
    private DeltaHistoryStore store(String name) {
        DeltaHistoryStore found = ServiceProvider.of(DeltaHistoryStore.class).getExtension("jdbc");
        assertNotNull(found, "jdbc 历史存储必须经 SPI 注册");
        assertTrue(found instanceof JdbcDeltaHistoryStore, "jdbc 名必须解析到 JDBC 实现");
        ((JdbcDeltaHistoryStore) found).withDataSource(dataSource(name));
        return found;
    }

    private DeltaEvent event(String trace, String pipeline, Map<String, Object> payload) {
        return event(trace, pipeline, payload, LocalDateTime.of(2026, 12, 12, 10, 0));
    }

    private DeltaEvent event(String trace, String pipeline, Map<String, Object> payload, LocalDateTime at) {
        return DeltaEvent.builder()
                .traceId(trace)
                .pipelineId(pipeline)
                .source("test")
                .topics(Set.of("topic-a"))
                .eventTime(at)
                .ingestTime(at)
                .payload(payload)
                .build();
    }

    @Test
    void appendAssignsMonotonicSeqAndTimeTravelReadsBack() {
        DeltaHistoryStore store = store("delta_append");
        long first = store.append(event("t-1", "p-1", Map.of("id", 1, "name", "甲")));
        long second = store.append(event("t-2", "p-1", Map.of("id", 2, "name", "乙")));

        assertEquals(1L, first, "第一条 seq 必须从 1 起");
        assertEquals(2L, second, "seq 必须全局单调递增");

        List<DeltaEvent> asOfFirst = store.asOfSeq(1);
        assertEquals(1, asOfFirst.size(), "位点 1 只能读到第一条");
        assertEquals("t-1", asOfFirst.get(0).getTraceId());
        assertEquals("甲", String.valueOf(asOfFirst.get(0).getPayload().get("name")));

        assertEquals(2, store.asOfTime(LocalDateTime.of(2026, 12, 12, 10, 0)).size(),
                "按过去时刻旅行必须读到两条（开放起点不能只扫当前片）");
        assertEquals(0, store.asOfTime(LocalDateTime.of(2026, 12, 12, 9, 59)).size(),
                "时刻早于全部事件时必须读空");
        assertEquals(2L, store.countRange(DeltaTimeRange.all()));
        assertEquals(2L, store.maxSeq());
    }

    @Test
    void openRangeReadsAcrossDayShardsAfterRollover() {
        DeltaHistoryStore store = store("delta_rollover");
        store.append(event("day-1", "p-roll", Map.of("id", 1), LocalDateTime.of(2026, 12, 12, 23, 59)));
        store.append(event("day-2", "p-roll", Map.of("id", 2), LocalDateTime.of(2026, 12, 13, 0, 1)));

        List<DeltaEvent> all = store.readRange(DeltaTimeRange.all());
        assertEquals(2, all.size(), "开放区间必须扫两天的已存在分片，不能只读当前片");
        assertEquals("day-1", all.get(0).getTraceId());
        assertEquals("day-2", all.get(1).getTraceId());
        assertEquals(2, store.asOfSeq(2).size(), "按位点回读也不能被当天分片挡住");
        assertTrue(store.shardTables().contains("dl_history_event_20261212"), "首日分片表必须在清单中: " + store.shardTables());
        assertTrue(store.shardTables().contains("dl_history_event_20261213"), "次日分片表必须在清单中: " + store.shardTables());
        // 模拟重启：新实例的进程内登记为空，也必须从库里枚举到真实分片表
        DeltaHistoryStore restarted = store("delta_rollover");
        assertTrue(restarted.shardTables().contains("dl_history_event_20261212"), "重启后首日分片仍须可见: " + restarted.shardTables());
        assertEquals(2, restarted.readRange(DeltaTimeRange.all()).size(), "重启后开放区间仍须读回两天事件");
    }

    @Test
    void rangePageAndShardStats() {
        DeltaHistoryStore store = store("delta_page");
        for (int i = 1; i <= 5; i += 1) {
            store.append(event("pg-" + i, "p-page", Map.of("id", i),
                    LocalDateTime.of(2026, 12, 12, 10, i)));
        }
        DeltaPage page1 = store.readRangePage(DeltaTimeRange.all(), 1, 2);
        assertEquals(5L, page1.total(), "分页总数必须与区间总数一致");
        assertEquals(3, page1.totalPages(), "5 条每页 2 条共 3 页");
        assertEquals(2, page1.rows().size(), "第一页 2 条");
        assertEquals("pg-1", page1.rows().get(0).getTraceId());
        assertTrue(page1.hasNext(), "第一页后还有下一页");
        DeltaPage page3 = store.readRangePage(DeltaTimeRange.all(), 3, 2);
        assertEquals(1, page3.rows().size(), "末页只剩 1 条");
        assertEquals("pg-5", page3.rows().get(0).getTraceId());
        DeltaPage beyond = store.readRangePage(DeltaTimeRange.all(), 9, 2);
        assertEquals(0, beyond.rows().size(), "越界页为空但总数不变");
        assertEquals(5L, beyond.total());

        List<DeltaShardStat> stats = store.shardStats();
        DeltaShardStat day = stats.stream()
                .filter(row -> "dl_history_event_20261212".equals(row.tableName()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("分片统计必须包含当日分片: " + stats));
        assertEquals(5L, day.rowCount(), "分片行数等于写入条数");
        assertEquals(LocalDateTime.of(2026, 12, 12, 10, 1), day.earliest());
        assertEquals(LocalDateTime.of(2026, 12, 12, 10, 5), day.latest());
    }

    @Test
    void configVersionsAppendWithoutOverwrite() {
        DeltaHistoryStore store = store("delta_config");
        long v1 = store.saveConfigVersion("pipe-1", "{\"id\":\"pipe-1\",\"v\":1}", "tester");
        long v2 = store.saveConfigVersion("pipe-1", "{\"id\":\"pipe-1\",\"v\":2}", "tester");

        assertEquals(1L, v1);
        assertEquals(2L, v2, "版本必须在业务键内递增");
        assertEquals(2, store.configVersions("pipe-1").size(), "旧版本不得被覆盖");
        assertNotNull(store.latestConfigVersion("pipe-1"));
        assertTrue(store.latestConfigVersion("pipe-1").content().contains("\"v\":2"),
                "最新版本必须是第二版: " + store.latestConfigVersion("pipe-1").content());
    }

    @Test
    void historySinkAppendsEnvelopeThroughPortal() {
        DeltaHistoryStore store = store("delta_sink");
        HistorySink sink = new HistorySink();
        sink.withStore(store);

        DataEnvelope envelope = new DataEnvelope();
        envelope.setTraceId("sink-1");
        envelope.setPipelineId("pipe-9");
        envelope.setTimestamp(System.currentTimeMillis());
        envelope.setParsed(Map.of("id", 9, "name", "丙"));

        assertTrue(sink.write(envelope, Map.of()), "已注入存储的 HistorySink 必须写入成功");
        List<DeltaEvent> all = store.readRange(DeltaTimeRange.all());
        assertEquals(1, all.size(), "Sink 写入后必须能在历史日志读回");
        assertEquals("sink-1", all.get(0).getTraceId());
        assertEquals("丙", String.valueOf(all.get(0).getPayload().get("name")));
    }
}
