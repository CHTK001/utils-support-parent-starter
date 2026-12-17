package com.chua.travel;

import com.chua.common.support.task.clean.CleanPolicy;
import com.chua.travel.diff.RowDiffer;
import com.chua.travel.engine.JdbcTimeRawEngine;
import com.chua.travel.model.TimeRawPage;
import com.chua.travel.model.TimeRawQuery;
import com.chua.travel.model.TimeRawRecord;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JDBC 时间回溯门户测试：真实 H2 内存库，自证分片建表、写入、回溯与策略清理。
 *
 * <p>断言落在业务结论（行像/差异/分片/清理条数），不使用 mock。H2 在 MySQL 模式下
 * 与生产同走 JDBC 代码路径。</p>
 */
class JdbcTimeRawEnginePortalTest {

    /**
     * 连接池。
     */
    private static HikariDataSource dataSource;

    /**
     * 被测引擎。
     */
    private static JdbcTimeRawEngine engine;

    /**
     * 初始化真实 H2 数据源与引擎。
     */
    @BeforeAll
    static void setUp() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:travel_test;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE");
        config.setUsername("sa");
        config.setPassword("");
        config.setMaximumPoolSize(4);
        dataSource = new HikariDataSource(config);
        engine = new JdbcTimeRawEngine().withDataSource(dataSource);
    }

    /**
     * 关闭连接池。
     */
    @AfterAll
    static void tearDown() {
        if (dataSource != null) {
            dataSource.close();
        }
    }

    /**
     * 写入多列更新与删除，验证按表回溯、行版本链、按位点取单条与分片建表。
     */
    @Test
    void writesReadsAndShardsInRealDatabase() {
        Map<String, Object> before = Map.of("id", 1, "name", "old", "amount", 120000);
        Map<String, Object> after = Map.of("id", 1, "name", "new", "amount", 90000);
        String pk = RowDiffer.pkHash(after, Set.of("id"));
        long seq = engine.append(new TimeRawRecord(0L, "db-change", "ds-1", "demo", "orders", "UPDATE",
                pk, before, after, RowDiffer.changedMap(before, after), "", 1_700_000_000_000L,
                System.currentTimeMillis(), 0L, 0L, "", "t-1", "pos-1", Map.of()));
        assertTrue(seq > 0, "写入必须分配全局序号");

        TimeRawPage page = engine.read(TimeRawQuery.ofTable("demo", "orders"));
        assertEquals(1, page.total(), "按表回溯应命中刚写入的记录");
        assertEquals(2, page.rows().get(0).changed().size(), "多列修改应保留两条字段差异");
        assertEquals(pk, engine.get(seq).pkHash(), "按位点取回同一条记录");

        List<TimeRawRecord> versions = engine.read(TimeRawQuery.ofRow("demo", "orders", pk)).rows();
        assertEquals(1, versions.size(), "行版本链应能按主键指纹命中");

        assertFalse(engine.shardTables().isEmpty(), "首次写入必须创建分片表");
        assertTrue(engine.shardStats().stream().anyMatch(stat -> stat.count() >= 1),
                "分片盘点应至少有一行");
    }

    /**
     * 策略清理：保留天数边界只删超出窗口的数据。
     */
    @Test
    void purgeHonoursRetentionInRealDatabase() {
        long now = System.currentTimeMillis();
        long old = now - 10L * 86_400_000L;
        engine.append(new TimeRawRecord(0L, "db-change", "ds-1", "demo", "products", "INSERT",
                "", null, Map.of("id", 100), null, "", old, old, 0L, 0L, "", "", "", Map.of()));
        engine.append(new TimeRawRecord(0L, "db-change", "ds-1", "demo", "products", "INSERT",
                "", null, Map.of("id", 101), null, "", now, now, 0L, 0L, "", "", "", Map.of()));

        long cleanable = engine.cleanable(CleanPolicy.ofDays(1));
        assertTrue(cleanable >= 1, "10 天前的记录必须可清理");
        int purged = engine.purge(CleanPolicy.ofDays(1), 0);
        assertTrue(purged >= 1, "清理必须删除过期记录");
        assertEquals(1, engine.count(TimeRawQuery.ofTable("demo", "products")),
                "清理后只保留窗口内的一条");
        assertEquals(1, remaining(now), "窗口内记录必须保留");
    }

    /**
     * 统计保留窗口内的记录数（清理断言用）。
     *
     * @param now 当前时刻
     * @return 保留记录数
     */
    private long remaining(long now) {
        return engine.read(TimeRawQuery.ofTable("demo", "products")).rows().stream()
                .filter(record -> record.ingestTime() >= now - 86_400_000L)
                .count();
    }

    /**
     * 引擎装配状态与能力位。
     */
    @Test
    void exposesCapabilities() {
        assertTrue(engine.available(), "注入数据源后必须可用");
        assertTrue(engine.supportsSharding(), "JDBC 实现必须声明分片能力");
        assertNotNull(engine.shardKey(), "分片键不能为空");
        assertTrue(engine.maxSeq() > 0, "已写入数据后最大位点必须为正");
    }
}
