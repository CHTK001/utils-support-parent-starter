package com.chua.datasource.support.engine;

import com.chua.common.support.lang.datasource.engine.Engine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileEngine} 标准 SQL 电池测试（门户 {@code Engine.create("file")}，JDK JUnit5）。
 *
 * <p>每条标准 SQL 都在 CSV（内存投影）与 JSONL 分段两种承载上跑一遍，结果必须一致；
 * 预期结果按 SQL 标准语义手填（布尔列 NULL、溢出、AVG 聚合等边界均为标准语义）。
 * 数据集：{@code id,name,age,activated} 五列：</p>
 *
 * <pre>
 * 1,Alice,20,true
 * 2,Bob,17,false
 * 3,Cara,30,null
 * 4,,41,true
 * 5,Dora,,false
 * </pre>
 */
public class FileEngineSqlStandardTest {

    private static final String CSV =
            "id,name,age,activated\n"
            + "1,Alice,20,true\n"
            + "2,Bob,17,false\n"
            + "3,Cara,30,\n"
            + "4,,41,true\n"
            + "5,Dora,,false\n";

    private record Case(String engine, FileEngine fe) implements AutoCloseable {
        @Override
        public void close() {
            fe.close();
        }
    }

    private static FileEngine newEngine() {
        Engine e = com.chua.common.support.spi.ServiceProvider.of(Engine.class).getNewExtension("file");
        assertNotNull(e, "file 引擎必须已注册");
        return (FileEngine) e;
    }

    private static Case memoryEngine(Path dir) throws Exception {
        Path csv = dir.resolve("memory.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);
        FileEngine engine = newEngine();
        engine.segmentStore(false).autoSegmentThreshold(0).load("t", csv.toString());
        return new Case("memory", engine);
    }

    private static Case segmentEngine(Path dir) throws Exception {
        Path csv = dir.resolve("seg.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);
        FileEngine engine = newEngine();
        engine.segmentStore(true).rowsPerSegment(2).flushInterval(0).syncOnWrite(true).load("t", csv.toString());
        return new Case("segment", engine);
    }

    private interface Battery {
        void run(FileEngine engine, String label) throws Exception;
    }

    private void both(Path dir, Battery battery) throws Exception {
        try (Case m = memoryEngine(dir); Case s = segmentEngine(dir)) {
            battery.run(m.fe(), "memory");
            battery.run(s.fe(), "segment#" + System.identityHashCode(s.fe()));
        }
    }

    private static void assertIds(String label, List<Map<String, Object>> rows, List<String> expected) {
        List<String> actual = rows.stream().map(r -> String.valueOf(r.get("id"))).toList();
        assertEquals(expected, actual, label + " 实际 " + rows);
    }

    private static Object only(FileEngine engine, String sql, String key) {
        List<Map<String, Object>> rows = engine.querySql(sql);
        assertEquals(1, rows.size(), sql + " 必须返回单行，实际 " + rows);
        return rows.get(0).get(key);
    }

    private static double num(Object value, String sql) {
        assertTrue(value instanceof Number, sql + " 必须返回数值，实际 "
                + (value == null ? "null" : value.getClass().getSimpleName() + "=" + value));
        return ((Number) value).doubleValue();
    }

    private static void assertNum(String label, Object actual, double expected) {
        double got = num(actual, label);
        assertTrue(Math.abs(got - expected) < 1e-9, label + " 期望 " + expected + "，实际 " + actual);
    }

    // ==================== SELECT 投影 ====================

    @Test
    void selectStarAndProjection(@TempDir Path dir) throws Exception {
        both(dir, (engine, label) -> {
            List<Map<String, Object>> all = engine.querySql("select * from t");
            assertEquals(5, all.size(), label + " select * 必须 5 行，实际 " + all);
            assertEquals("Alice", all.get(0).get("name"), label + " 首行 name");

            List<Map<String, Object>> projected = engine.querySql("select id, name from t where id = 3");
            assertEquals(1, projected.size(), label);
            assertEquals("3", String.valueOf(projected.get(0).get("id")), label);
            assertEquals("Cara", projected.get(0).get("name"), label);
            assertEquals(2, projected.get(0).size(), label + " 投影只能有两列，实际 " + projected);

            List<Map<String, Object>> aliased = engine.querySql("select id as uid, name as n from t where id = 1");
            assertTrue(aliased.get(0).containsKey("uid"), label + " 别名 uid 必须生效，实际 " + aliased);
            assertTrue(aliased.get(0).containsKey("n"), label + " 别名 n 必须生效，实际 " + aliased);
            assertEquals("Alice", aliased.get(0).get("n"), label);
        });
    }

    @Test
    void selectDistinct(@TempDir Path dir) throws Exception {
        both(dir, (engine, label) -> {
            List<Map<String, Object>> rows = engine.querySql("select distinct activated from t");
            List<String> actual = rows.stream().map(r -> String.valueOf(r.get("activated"))).sorted().toList();
            assertEquals(List.of("false", "null", "true"), actual,
                    label + " DISTINCT 必须去重（仅 true/false/null 三值），实际 " + rows);
        });
    }

    // ==================== WHERE = 逻辑组合 ====================

    @Test
    void whereAndOrNotPrecedence(@TempDir Path dir) throws Exception {
        both(dir, (engine, label) -> {
            // AND 高于 OR：age>18 OR name='Bob' AND id=2 → {1,3,4} ∪ {2} = 全部 5 行
            // 若误作 (age>18 OR name='Bob') AND id=2 只会剩 2
            assertIds(label, engine.querySql(
                    "select id from t where age > 18 or name = 'Bob' and id = 2"),
                    List.of("1", "2", "3", "4"));
            // 反过来 AND 在前：(name='Bob' AND id=2) OR age>18 同上
            assertIds(label, engine.querySql(
                    "select id from t where name = 'Bob' and id = 2 or age > 18"),
                    List.of("1", "2", "3", "4"));
            assertIds(label, engine.querySql(
                    "select id from t where not (age > 18)"),
                    List.of("2"));
            assertIds(label, engine.querySql(
                    "select id from t where not age > 18"),
                    List.of("2"));
            assertIds(label, engine.querySql(
                    "select id from t where (id = 1 or id = 2) and age > 18"),
                    List.of("1"));
            assertIds(label, engine.querySql(
                    "select id from t where id = 1 or id = 2 and age > 18"),
                    List.of("1"));
        });
    }

    // ==================== WHERE = 比较 / 布尔 / NULL ====================

    @Test
    void whereComparisonOperators(@TempDir Path dir) throws Exception {
        both(dir, (engine, label) -> {
            assertIds(label, engine.querySql("select id from t where age = 20"), List.of("1"));
            assertIds(label, engine.querySql("select id from t where age != 20"), List.of("2", "3", "4"));
            assertIds(label, engine.querySql("select id from t where age <> 20"), List.of("2", "3", "4"));
            assertIds(label, engine.querySql("select id from t where age > 20"), List.of("3", "4"));
            assertIds(label, engine.querySql("select id from t where age >= 20"), List.of("1", "3", "4"));
            assertIds(label, engine.querySql("select id from t where age < 20"), List.of("2"));
            assertIds(label, engine.querySql("select id from t where age <= 20"), List.of("1", "2"));
            // NULL 语义：!= / = / > 涉及 NULL 一律 unknown（不命中）
            assertIds(label, engine.querySql("select id from t where age != 17"), List.of("1", "3", "4"));
            assertIds(label, engine.querySql("select id from t where activated = true"), List.of("1", "4"));
            assertIds(label, engine.querySql("select id from t where activated != true"), List.of("2", "5"));
            assertIds(label, engine.querySql("select id from t where activated = false"), List.of("2", "5"));
            assertIds(label, engine.querySql("select id from t where activated is null"), List.of("3"));
            assertIds(label, engine.querySql("select id from t where activated is not null"),
                    List.of("1", "2", "4", "5"));
            assertIds(label, engine.querySql("select id from t where name is null"), List.of("4"));
            assertIds(label, engine.querySql("select id from t where age is not null"),
                    List.of("1", "2", "3", "4"));
        });
    }

    // ==================== WHERE = BETWEEN / IN / LIKE ====================

    @Test
    void whereBetweenInLike(@TempDir Path dir) throws Exception {
        both(dir, (engine, label) -> {
            assertIds(label, engine.querySql("select id from t where age between 20 and 30"),
                    List.of("1", "3"));
            assertIds(label, engine.querySql("select id from t where age between 17 and 20"),
                    List.of("1", "2"));
            assertIds(label, engine.querySql("select id from t where id in (1, 3, 5)"), List.of("1", "3", "5"));
            assertIds(label, engine.querySql("select id from t where name in ('Alice', 'Cara')"),
                    List.of("1", "3"));
            assertIds(label, engine.querySql("select id from t where name not in ('Alice', 'Cara')"),
                    List.of("2", "5"));
            // LIKE 的 % 与 _（小写不敏感；未匹配的 NULL 行不进来）
            assertIds(label, engine.querySql("select id from t where name like '%a%'"), List.of("1", "3", "5"));
            assertIds(label, engine.querySql("select id from t where name like 'A%'"), List.of("1"));
            assertIds(label, engine.querySql("select id from t where name like '%e'"), List.of("1"));
            assertIds(label, engine.querySql("select id from t where name like 'B_b'"), List.of("2"));
            assertIds(label, engine.querySql("select id from t where name like '____'"), List.of("3", "5"));
            // 参数绑定
            assertIds(label, engine.querySql("select id from t where age > ? and name like ?",
                    18, "%a%"), List.of("1", "3"));
            // BETWEEN 边界（含端点）
            assertIds(label, engine.querySql("select id from t where age between 17 and 17"), List.of("2"));
            assertIds(label, engine.querySql("select id from t where age not between 18 and 40"),
                    List.of("2", "4"));
            // NOT LIKE：只命中非 NULL 且不匹配的行（name 为 NULL 的 id=4 不进来）
            assertIds(label, engine.querySql("select id from t where name not like '%a%'"),
                    List.of("2"));
            // NOT IN 含 NULL 列表时未命中为 unknown（标准语义）：仅命中者返回
            assertIds(label, engine.querySql("select id from t where activated in (true, ?)"), List.of("1", "4"));
        });
    }

    // ==================== ORDER BY ====================

    @Test
    void orderByForms(@TempDir Path dir) throws Exception {
        both(dir, (engine, label) -> {
            assertIds(label, engine.querySql("select id from t order by id"),
                    List.of("1", "2", "3", "4", "5"));
            assertIds(label, engine.querySql("select id from t order by age"),
                    List.of("5", "2", "1", "3", "4"));
            assertIds(label, engine.querySql("select id from t order by age asc"),
                    List.of("5", "2", "1", "3", "4"));
            assertIds(label, engine.querySql("select id from t order by age desc"),
                    List.of("4", "3", "1", "2", "5"));
            assertIds(label, engine.querySql("select id from t order by activated, age"),
                    List.of("3", "5", "2", "1", "4"));
            assertIds(label, engine.querySql("select id from t order by activated desc, age"),
                    List.of("1", "4", "5", "2", "3"));
            assertEquals(List.of("Cara", "Alice", "Bob"),
                    engine.querySql("select name from t where age is not null and name is not null order by age desc limit 3")
                            .stream().map(r -> String.valueOf(r.get("name"))).toList(),
                    label + " ORDER BY age DESC 取前三");
        });
    }

    // ==================== LIMIT / OFFSET ====================

    @Test
    void limitOffsetForms(@TempDir Path dir) throws Exception {
        both(dir, (engine, label) -> {
            assertIds(label, engine.querySql("select id from t order by id limit 2"), List.of("1", "2"));
            assertIds(label, engine.querySql("select id from t order by id limit 2 offset 1"),
                    List.of("2", "3"));
            assertIds(label, engine.querySql("select id from t order by id limit 0"), List.of());
            assertIds(label, engine.querySql("select id from t order by id limit 100"),
                    List.of("1", "2", "3", "4", "5"));
            assertIds(label, engine.querySql("select id from t order by id limit 2 offset 10"), List.of());
            assertThrows(IllegalArgumentException.class,
                    () -> engine.querySql("select id from t order by id limit -1"),
                    label + " 负 LIMIT 必须拒绝");
            assertIds(label, engine.querySql("select id from t order by id limit ? offset ?", 2, 1),
                    List.of("2", "3"));
            assertIds(label, engine.querySql("select id from t order by id limit ? offset 1", 2),
                    List.of("2", "3"));
            assertThrows(IllegalArgumentException.class,
                    () -> engine.querySql("select id from t order by id limit ? offset 1", -1),
                    label + " 负 LIMIT 参数必须拒绝");
            assertThrows(IllegalArgumentException.class,
                    () -> engine.querySql("select id from t order by id limit ?"),
                    label + " 缺 LIMIT 参数必须拒绝");
            assertThrows(IllegalStateException.class,
                    () -> engine.querySql("select id from ghost"),
                    label + " 未加载表查询必须拒绝（与 DML 同口径）");
        });
    }

    // ==================== 聚合（scalar）====================

    @Test
    void aggregatesStandardSemantics(@TempDir Path dir) throws Exception {
        both(dir, (engine, label) -> {
            assertNum(label + " count(*)", only(engine, "select count(*) as c from t", "c"), 5);
            assertNum(label + " count(age)", only(engine, "select count(age) as c from t", "c"), 4);
            assertNum(label + " count(name)", only(engine, "select count(name) as c from t", "c"), 4);
            assertNum(label + " count(activated)", only(engine, "select count(activated) as c from t", "c"), 4);
            assertNum(label + " count(*) where", only(engine,
                    "select count(*) as c from t where age > 18", "c"), 3);
            assertNum(label + " sum(age)", only(engine, "select sum(age) as s from t", "s"), 108);
            assertNum(label + " sum 文本数字", only(engine, "select sum(age) as s from t where id <= 2", "s"), 37);
            assertNum(label + " avg(age)", only(engine, "select avg(age) as a from t", "a"), 27.0);
            assertNum(label + " max(age)", only(engine, "select max(age) as m from t", "m"), 41);
            assertNum(label + " min(age)", only(engine, "select min(age) as n from t", "n"), 17);
            assertEquals("Dora", only(engine, "select max(name) as m from t", "m"),
                    label + " 文本 MAX 取字典序最大");
            assertEquals("Alice", only(engine, "select min(name) as n from t", "n"),
                    label + " 文本 MIN 取字典序最小");
            // SUM 返回 Double（asDouble 强制数值），不能按整数断言
            assertTrue(only(engine, "select sum(age) as s from t", "s") instanceof Double,
                    label + " SUM 必须返回 Double，实际 " + only(engine, "select sum(age) as s from t", "s"));
            // 空集：COUNT=0，其余 null（SQL 标准）
            assertNum(label + " count 空集", only(engine,
                    "select count(*) as c from t where id > 100", "c"), 0);
            assertNum(label + " count(age) 空集", only(engine,
                    "select count(age) as c from t where id > 100", "c"), 0);
            assertNull(only(engine, "select sum(age) as s from t where id > 100", "s"),
                    label + " SUM 空集为 null");
            assertNull(only(engine, "select avg(age) as a from t where id > 100", "a"),
                    label + " AVG 空集为 null");
            assertNull(only(engine, "select max(age) as m from t where id > 100", "m"),
                    label + " MAX 空集为 null");
            assertNull(only(engine, "select min(age) as n from t where id > 100", "n"),
                    label + " MIN 空集为 null");
            assertThrows(IllegalArgumentException.class,
                    () -> engine.querySql("select sum(*) as s from t"),
                    label + " 非 COUNT 聚合不接受 *");
            // GROUP BY / HAVING 不在单标量聚合子集内：尾随垃圾必须被拒绝，不能静默忽略
            assertThrows(IllegalArgumentException.class,
                    () -> engine.querySql("select activated, count(*) from t group by activated"),
                    label + " GROUP BY 不在支持子集内，必须拒绝");
            assertThrows(IllegalArgumentException.class,
                    () -> engine.querySql("select count(*) as c from t having count(*) > 1"),
                    label + " HAVING 不在支持子集内，必须拒绝");
        });
    }

    @Test
    void aggregatePolarity(@TempDir Path dir) throws Exception {
        both(dir, (engine, label) -> {
            // 聚合无 WHERE 时返回一行
            List<Map<String, Object>> rows = engine.querySql("select count(*) as c from t");
            assertEquals(1, rows.size(), label + " 聚合无 WHERE 仍返回一行");
            assertThrows(IllegalArgumentException.class,
                    () -> engine.querySql("select count(*) as c, sum(age) from t"),
                    label + " 多投影聚合不在标准标量子集内，必须拒绝");
        });
    }

    // ==================== DML ====================

    @Test
    void dmlInsertForms(@TempDir Path dir) throws Exception {
        both(dir, (engine, label) -> {
            assertEquals(1, engine.executeSql(
                    "insert into t (id,name,age,activated) values (6,'Eve',22,true)"), label);
            assertIds(label, engine.querySql("select id from t where id = 6"), List.of("6"));
            assertEquals("Eve", engine.querySql("select name from t where id = 6").get(0).get("name"), label);
            assertEquals(2, engine.executeSql(
                    "insert into t (id,name,age,activated) values (7,'Fay',33,false),(8,'Gus',44,true)"), label);
            assertEquals(1, engine.executeSql(
                    "insert into t values (9,'Hal',55,true)"), label + " 无列清单插入跟随表头顺序");
            assertEquals(1, engine.executeSql(
                    "insert into t (id,name,age,activated) values (?, ?, ?, ?)", "10", "Ida", 66, true), label + " 参数绑定插入");
            // 无列清单但值数与表头不符
            assertThrows(IllegalArgumentException.class,
                    () -> engine.executeSql("insert into t values (1,2)"),
                    label + " 列数不符必须拒绝");
            // 未加载表
            assertThrows(IllegalStateException.class,
                    () -> engine.executeSql("insert into ghost (id) values (1)"), label + " 未加载表必须拒绝");
        });
    }

    @Test
    void dmlUpdateForms(@TempDir Path dir) throws Exception {
        both(dir, (engine, label) -> {
            assertEquals(1, engine.executeSql("update t set age = 21 where id = 1"), label);
            assertNum(label + " update 后 age", ((Number) engine.querySql("select age from t where id = 1").get(0).get("age")).intValue(), 21);
            assertEquals(2, engine.executeSql("update t set activated = true where age > 25"), label);
            assertEquals(5, engine.executeSql("update t set age = 99"), label + " 无 WHERE 更新全表");
            assertEquals(1, engine.executeSql("update t set name = ?, age = ? where id = ?", "Zoe", 50, "2"), label);
            assertEquals(0, engine.executeSql("update t set age = 1 where id = 404"), label + " 无命中返回 0");
            assertEquals(0, engine.executeSql("update t set nope = 1 where id = 1"),
                    label + " 不存在列不新增、不影响行（影响行数 0）");
            assertTrue(engine.querySql("select * from t where id = 1").get(0).keySet().stream()
                            .noneMatch(k -> k.equalsIgnoreCase("nope")),
                    label + " 不存在的列不能被新增，实际 " + engine.querySql("select * from t where id = 1"));
        });
    }

    @Test
    void dmlDeleteForms(@TempDir Path dir) throws Exception {
        both(dir, (engine, label) -> {
            assertEquals(1, engine.executeSql("delete from t where id = 2"), label);
            assertEquals(1, engine.executeSql("delete from t where name like '%a%' and id = 3"), label);
            assertEquals(0, engine.executeSql("delete from t where id = 404"), label);
            assertEquals(3, engine.executeSql("delete from t"), label + " 无 WHERE 删除全表");
            assertEquals(0, num(only(engine, "select count(*) as c from t", "c"), "count"), label);
        });
    }

    // ==================== 语法拒绝 ====================

    @Test
    void syntaxRejected(@TempDir Path dir) throws Exception {
        both(dir, (engine, label) -> {
            assertThrows(IllegalArgumentException.class,
                    () -> engine.querySql("select id from"), label + " 缺表名");
            assertThrows(IllegalArgumentException.class,
                    () -> engine.querySql("select from t"), label + " 缺投影列");
            assertThrows(IllegalArgumentException.class,
                    () -> engine.querySql("select id form t"), label + " FROM 拼错");
            assertThrows(IllegalArgumentException.class,
                    () -> engine.querySql("delete from t"), label + " querySql 只接受 SELECT");
            assertThrows(IllegalArgumentException.class,
                    () -> engine.executeSql("select id from t"), label + " executeSql 只接受 DML");
            assertThrows(IllegalArgumentException.class,
                    () -> engine.querySql("select id from t where age >"), label + " WHERE 不完整");
            assertThrows(IllegalArgumentException.class,
                    () -> engine.querySql("select id from t where name = 'Alice"), label + " 未闭合字符串");
            assertThrows(IllegalArgumentException.class,
                    () -> engine.querySql("select sum(age), count(*) from t"),
                    label + " 多聚合投影不在标量子集内");
        });
    }

    // ==================== 类型化查询 ====================

    @Test
    void typedQueryMapsColumns(@TempDir Path dir) throws Exception {
        both(dir, (engine, label) -> {
            List<Row> rows = engine.querySql(
                    "select id,name,age,activated from t where id = 3", Row.class);
            assertEquals(1, rows.size(), label);
            assertEquals("3", rows.get(0).getId(), label);
            assertEquals("Cara", rows.get(0).getName(), label);
            assertEquals("30", rows.get(0).getAge(), label);
            assertNull(rows.get(0).getActivated(), label + " 空 activated 必须是 null 而不是空串");
        });
    }

    /**
     * 与 CSV 表头一致的最小实体（含布尔列）。
     */
    public static class Row {
        private String id;
        private String name;
        private String age;
        private Object activated;

        public Row() {
        }

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getAge() {
            return age;
        }

        public void setAge(String age) {
            this.age = age;
        }

        public Object getActivated() {
            return activated;
        }

        public void setActivated(Object activated) {
            this.activated = activated;
        }
    }

}
