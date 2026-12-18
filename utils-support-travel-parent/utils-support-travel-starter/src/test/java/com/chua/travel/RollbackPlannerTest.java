package com.chua.travel;

import com.chua.travel.model.TimeRawRecord;
import com.chua.travel.rollback.RollbackOperation;
import com.chua.travel.rollback.RollbackPlanner;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回滚计划生成测试（纯逻辑）：新增/修改/删除的倒序反向操作与参数化 SQL。
 */
class RollbackPlannerTest {

    /**
     * 构造记录。
     *
     * @param seq    位点
     * @param op     操作
     * @param before 前像
     * @param after  后像
     * @return 记录
     */
    private TimeRawRecord record(long seq, String op, Map<String, Object> before, Map<String, Object> after) {
        return new TimeRawRecord(seq, "db-change", "ds-1", "demo", "orders", op,
                "", before, after, Map.of(), "", 1_700_000_000_000L + seq,
                1_700_000_000_000L + seq, 0L, 0L, "", "", "", Map.of());
    }

    /**
     * 倒序反做：删除→插入、修改→反向修改、插入→删除。
     */
    @Test
    void invertsInsertUpdateAndDeleteInReverseOrder() {
        TimeRawRecord insert = record(1, TimeRawRecord.OP_INSERT, null, Map.of("id", 1, "name", "a"));
        TimeRawRecord update = record(2, TimeRawRecord.OP_UPDATE,
                Map.of("id", 1, "name", "a"), Map.of("id", 1, "name", "b"));
        TimeRawRecord delete = record(3, TimeRawRecord.OP_DELETE, Map.of("id", 1, "name", "b"), null);

        List<RollbackOperation> plan = RollbackPlanner.plan(List.of(insert, update, delete));
        assertEquals(3, plan.size(), "三条记录应生成三条反做操作");

        RollbackOperation first = plan.get(0);
        assertEquals(3L, first.seq(), "必须从最新位点开始倒推");
        assertEquals(TimeRawRecord.OP_INSERT, first.op(), "删除的反做是插入");
        assertEquals("INSERT INTO demo.orders (id, name) VALUES (?, ?)", first.sql());
        assertEquals(List.of(1, "b"), first.params(), "插入参数取删除前整行");

        RollbackOperation second = plan.get(1);
        assertEquals(TimeRawRecord.OP_UPDATE, second.op(), "修改的反做仍是修改");
        assertTrue(second.sql().startsWith("UPDATE demo.orders SET name = ? WHERE id = ? AND name = ?"),
                "SET 用恢复值，WHERE 用当前值定位: " + second.sql());
        assertEquals(List.of("a", 1, "b"), second.params(), "参数先 SET 后 WHERE");
        assertEquals("a", second.after().get("name"), "反做后像必须是修改前的值");

        RollbackOperation third = plan.get(2);
        assertEquals(TimeRawRecord.OP_DELETE, third.op(), "插入的反做是删除");
        assertEquals("DELETE FROM demo.orders WHERE id = ? AND name = ?", third.sql());
        assertEquals(List.of(1, "a"), third.params());
    }

    /**
     * 空值定位用 IS NULL，且参数不包含 null。
     */
    @Test
    void nullColumnsUseIsNullInWhereClause() {
        Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("id", 9);
        row.put("note", null);
        TimeRawRecord insert = record(1, TimeRawRecord.OP_INSERT, null, row);

        List<RollbackOperation> plan = RollbackPlanner.plan(List.of(insert));
        assertEquals(1, plan.size());
        assertEquals(TimeRawRecord.OP_DELETE, plan.get(0).op(), "插入的反做是删除");
        assertTrue(plan.get(0).sql().contains("note IS NULL"), "空值必须用 IS NULL 定位");
        assertEquals(List.of(9), plan.get(0).params(), "参数只含非空值");
    }

    /**
     * 非法标识符不生成可执行 SQL（防止把列名当 SQL 注入）。
     */
    @Test
    void rejectsIllegalIdentifiers() {
        TimeRawRecord insert = record(1, TimeRawRecord.OP_INSERT, null,
                Map.of("id; DROP TABLE x", 1));
        List<RollbackOperation> plan = RollbackPlanner.plan(List.of(insert));
        assertEquals(1, plan.size());
        assertFalse(plan.get(0).executable(), "非法列名必须不生成 SQL");
        assertTrue(plan.get(0).sql() == null, "非法标识符时 sql 为 null");
    }
}
