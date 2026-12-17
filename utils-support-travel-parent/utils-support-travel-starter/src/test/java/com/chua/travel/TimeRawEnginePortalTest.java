package com.chua.travel;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.task.clean.CleanPolicy;
import com.chua.travel.diff.RowDiffer;
import com.chua.travel.model.TimeRawPage;
import com.chua.travel.model.TimeRawQuery;
import com.chua.travel.model.TimeRawRecord;
import com.chua.travel.spi.TimeRawEngine;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 时间回溯门户测试（唯一入口 {@link TimeRawEngine}）。
 *
 * <p>断言落在业务结论：多列更新的逐列差异、删除记录保留整行前像、按行取版本链、
 * 策略清理只清符合边界的数据。不 mock 产品逻辑。</p>
 */
class TimeRawEnginePortalTest {

    /**
     * 每条用例取独立实例：{@code getExtension} 会复用有状态实例，测试间会互相污染。
     *
     * @return 全新的内存引擎
     */
    private TimeRawEngine engine() {
        TimeRawEngine engine = ServiceProvider.of(TimeRawEngine.class).getNewExtension("memory");
        assertNotNull(engine, "memory 实现必须可从 SPI 取到");
        return engine;
    }

    /**
     * 追加、按表回溯、按行版本链、按位点取单条。
     */
    @Test
    void appendsAndReadsByTableAndRow() {
        TimeRawEngine engine = engine();

        Map<String, Object> before = Map.of("id", 1, "name", "old", "amount", 120000);
        Map<String, Object> after = Map.of("id", 1, "name", "new", "amount", 90000);
        String pk = RowDiffer.pkHash(after, Set.of("id"));
        TimeRawRecord update = new TimeRawRecord(0L, "db-change", "ds-1", "demo", "orders", "UPDATE",
                pk, before, after, RowDiffer.changedMap(before, after), "",
                1_700_000_000_000L, System.currentTimeMillis(), 0L, 0L, "", "t-1", "pos-1", Map.of());
        long seq = engine.append(update);
        assertTrue(seq > 0, "追加必须分配全局序号");

        TimeRawPage page = engine.read(TimeRawQuery.ofTable("demo", "orders"));
        assertEquals(1, page.total(), "按表回溯应命中刚写入的这条");
        assertEquals(2, page.rows().get(0).changed().size(), "多列修改应记录两条字段差异（name/amount）");
        assertTrue(page.rows().get(0).changed().containsKey("name"), "name 列必须出现在差异里");

        List<TimeRawRecord> versions = engine.read(TimeRawQuery.ofRow("demo", "orders", pk)).rows();
        assertEquals(1, versions.size(), "同一主键指纹应能取到行版本链");

        assertEquals(pk, engine.get(seq).pkHash(), "按位点取单条必须命中同一条记录");
        assertNull(engine.get(seq + 999), "不存在的位点返回 null，不伪造记录");
    }

    /**
     * 删除记录保留整行前像，且差异覆盖所有列。
     */
    @Test
    void deleteRecordKeepsWholeBeforeImage() {
        TimeRawEngine engine = engine();
        Map<String, Object> before = Map.of("id", 7, "name", "gone");
        TimeRawRecord delete = new TimeRawRecord(0L, "db-change", "ds-1", "demo", "orders", "DELETE",
                RowDiffer.pkHash(before, Set.of("id")), before, null,
                RowDiffer.changedMap(before, null), "", 1_700_000_000_100L, System.currentTimeMillis(),
                0L, 0L, "", "", "pos-2", Map.of());
        engine.append(delete);

        TimeRawRecord stored = engine.read(TimeRawQuery.ofTable("demo", "orders")).rows().get(0);
        assertEquals(2, stored.before().size(), "删除必须保留整行前像");
        assertTrue(stored.changed().containsKey("id"), "删除的逐列差异应覆盖原行全部列");
        assertTrue(stored.isDelete(), "操作类型保持 DELETE");
    }

    /**
     * 策略清理：保留天数与最大条数。
     */
    @Test
    void purgeHonoursPolicyBoundaries() {
        TimeRawEngine engine = engine();
        long now = System.currentTimeMillis();
        engine.append(new TimeRawRecord(0L, "db-change", "ds-1", "demo", "orders", "INSERT",
                "", null, Map.of("id", 1), null, "", now - 10L * 86_400_000L, now - 10L * 86_400_000L,
                0L, 0L, "", "", "", Map.of()));
        engine.append(new TimeRawRecord(0L, "db-change", "ds-1", "demo", "orders", "INSERT",
                "", null, Map.of("id", 2), null, "", now, now, 0L, 0L, "", "", "", Map.of()));

        assertEquals(2, engine.count(TimeRawQuery.all()), "清理前应有两条");
        assertEquals(0, engine.cleanable(CleanPolicy.none()), "不限策略不得清任何数据");
        assertEquals(1, engine.cleanable(CleanPolicy.ofDays(1)), "只有 10 天前那条超保留期");

        int purged = engine.purge(CleanPolicy.ofDays(1), 0);
        assertEquals(1, purged, "按天清理应只删过期的那条");
        assertEquals(1, engine.count(TimeRawQuery.all()), "剩余一条仍在");

        engine.append(new TimeRawRecord(0L, "db-change", "ds-1", "demo", "orders", "INSERT",
                "", null, Map.of("id", 3), null, "", now, now, 0L, 0L, "", "", "", Map.of()));
        assertEquals(1, engine.purge(CleanPolicy.ofCount(1), 0), "按最大条数应清掉最旧的 1 条");
        assertEquals(1, engine.count(TimeRawQuery.all()), "最大条数策略保留 1 条");
    }
}
