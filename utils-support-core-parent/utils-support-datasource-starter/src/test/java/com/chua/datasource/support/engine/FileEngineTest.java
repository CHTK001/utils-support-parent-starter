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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileEngine} 门户测试：CSV / JSON 数据源的真实查询链路。
 *
 * <p>门户入口 = {@code Engine.create("file")}；链路 = 本地文件 → {@code load} 到内存 →
 * SQL 查询/写入 → 自动回写文件 → 重新 load 复核。断言落在「查出来的行与值」上，
 * 不 mock 产品逻辑。</p>
 */
public class FileEngineTest {

    private static final String CSV = "id,name,age\n1,Alice,20\n2,Bob,17\n3,Cara,30\n";

    /**
     * 取一个**全新的** file 引擎实例。
     *
     * <p>{@code Engine.create} 走 SPI 缓存、返回同一实例，测试里 close 之后会污染后续用例；
     * 需要独立生命周期的场景用 {@code getNewExtension}（仍是 SPI 主入口）。</p>
     */
    private static FileEngine newFileEngine() {
        Engine engine = com.chua.common.support.spi.ServiceProvider.of(Engine.class).getNewExtension("file");
        assertNotNull(engine, "file 引擎必须已注册");
        return (FileEngine) engine;
    }

    private static FileEngine csvEngine(Path dir) throws Exception {        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);
        FileEngine engine = (FileEngine) Engine.create("file");
        assertNotNull(engine, "file 引擎必须已注册");
        engine.load("users", csv.toString());
        return engine;
    }

    /**
     * CSV/JSON 是无类型文件，同一值可能以 String 或 Number 出现；比较时统一转文本。
     */
    private static List<Map<String, String>> asText(List<Map<String, Object>> rows) {
        return rows.stream().map(row -> {
            Map<String, String> text = new LinkedHashMap<>();
            row.forEach((key, value) -> text.put(key, value == null ? null : String.valueOf(value)));
            return text;
        }).toList();
    }

    @Test
    void csvSelectCountAliasAndWhere(@TempDir Path dir) throws Exception {
        FileEngine engine = csvEngine(dir);

        List<Map<String, Object>> all = engine.querySql("select * from users");
        assertEquals(3, all.size(), "CSV 三行必须全部读出");
        assertEquals("Alice", all.get(0).get("name"));

        List<Map<String, Object>> counted = engine.querySql("select count(*) as c from users");
        assertEquals(1, counted.size());
        assertEquals(3, ((Number) counted.get(0).get("c")).intValue(),
                "COUNT(*) 必须支持 AS 别名并以别名回传，实际 " + counted);

        List<Map<String, Object>> filtered = engine.querySql("select id,name from users where age > 18");
        assertEquals(2, filtered.size(), "age > 18 应命中 Alice 与 Cara，实际 " + filtered);
        assertEquals(List.of("1", "3"), filtered.stream().map(r -> String.valueOf(r.get("id"))).toList());

        List<Map<String, Object>> aliased =
                engine.querySql("select id as uid, name as n from users where id = 1");
        assertEquals(1, aliased.size());
        assertTrue(aliased.get(0).containsKey("uid"), "列别名必须生效，实际 " + aliased);
        assertTrue(aliased.get(0).containsKey("n"), "列别名必须生效，实际 " + aliased);
        assertFalse(aliased.get(0).containsKey("id"), "有别名时不应再输出原列名");
        assertEquals("Alice", aliased.get(0).get("n"));
    }

    @Test
    void mutationsPersistToCsvAndSurviveReload(@TempDir Path dir) throws Exception {
        FileEngine engine = csvEngine(dir);

        assertEquals(1, engine.executeSql("update users set age = 21 where id = 1"));
        assertEquals(1, engine.executeSql("insert into users (id,name,age) values (4,'Dora',22)"));
        assertEquals(1, engine.executeSql("delete from users where id = 2"));

        List<Map<String, Object>> current = engine.querySql("select id,name,age from users");
        assertEquals(3, current.size());
        assertEquals(List.of("1", "3", "4"), current.stream()
                .map(r -> String.valueOf(r.get("id"))).toList());
        assertEquals("21", String.valueOf(current.get(0).get("age")), "更新必须落在内存视图");

        engine.save("users");

        FileEngine reloaded = (FileEngine) Engine.create("file");
        reloaded.load("users", dir.resolve("users.csv").toString());
        List<Map<String, Object>> persisted = reloaded.querySql("select id,name,age from users");
        assertEquals(asText(current), asText(persisted), "写入必须回写 CSV 并在 reload 后保持一致");
    }

    @Test
    void jsonArrayLoadsAndQueries(@TempDir Path dir) throws Exception {
        Path json = dir.resolve("people.json");
        Files.writeString(json,
                "[{\"id\":1,\"name\":\"Ann\"},{\"id\":2,\"name\":\"Ben\"}]", StandardCharsets.UTF_8);

        FileEngine engine = (FileEngine) Engine.create("file");
        engine.load("people", json.toString());

        assertEquals(2, engine.querySql("select * from people").size());
        List<Map<String, Object>> filtered = engine.querySql("select name from people where id = 2");
        assertEquals(1, filtered.size());
        assertEquals("Ben", filtered.get(0).get("name"));
    }

    @Test
    void unsupportedExtensionIsRejected(@TempDir Path dir) throws Exception {
        Path txt = dir.resolve("data.txt");
        Files.writeString(txt, "x", StandardCharsets.UTF_8);
        FileEngine engine = (FileEngine) Engine.create("file");
        assertThrows(UnsupportedOperationException.class,
                () -> engine.load("data", txt.toString()),
                "非表格类扩展名必须显式拒绝，不能静默当空表");
    }

    // ==================== 分段模式（冷热分离） ====================

    /**
     * 分段模式：数据落在 {@code <源文件>.d/part-*.csv}，查询走流式扫描。
     *
     * <p>关键断言：**删掉源文件后重新加载仍能读到全部行** ——
     * 证明数据既不在内存（引擎已 close），也不在原文件（已被删）。</p>
     */
    @Test
    void segmentedStoreSurvivesSourceRemoval(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        engine.segmentStore(true).rowsPerSegment(2).flushInterval(0).load("users", csv.toString());

        Path parts = dir.resolve("users.csv.d");
        assertTrue(Files.isDirectory(parts), "分段模式必须建立分片目录: " + parts);
        try (var stream = Files.list(parts)) {
            assertTrue(stream.anyMatch(p -> p.getFileName().toString().startsWith("part-")),
                    "分片目录里必须有段文件");
        }

        assertEquals(3, engine.querySql("select * from users").size(), "分段表必须能全量读出");
        List<Map<String, Object>> filtered =
                engine.querySql("select id,name from users where age > 18");
        assertEquals(List.of("1", "3"),
                filtered.stream().map(r -> String.valueOf(r.get("id"))).toList(),
                "分段扫描的 WHERE 必须生效，实际 " + filtered);
        engine.close();

        Files.delete(csv);

        FileEngine reloaded = newFileEngine();
        reloaded.load("users", csv.toString());
        List<Map<String, Object>> rows = reloaded.querySql("select id,name,age from users");
        assertEquals(3, rows.size(), "源文件删除后仍必须从分片段读出全部行，实际 " + rows);
        assertEquals("Alice", rows.get(0).get("name"));
        assertEquals("Cara", rows.get(2).get("name"));
        reloaded.close();
    }

    /**
     * 分段模式追加写：插入只追加到热行/新段，不整表重写源文件。
     */
    @Test
    void segmentedInsertAppendsAndPersists(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        engine.segmentStore(true).rowsPerSegment(2).flushInterval(0)
                .syncOnWrite(true).load("users", csv.toString());

        assertEquals(1, engine.insert(Row.class, row("4", "Dora", "22")), "单条插入必须成功");
        assertEquals(1, engine.insertBatch(Row.class, List.of(row("5", "Evan", "28"))),
                "批量插入必须成功");

        int counted = ((Number) engine.querySql("select count(*) as c from users")
                .get(0).get("c")).intValue();
        assertEquals(5, counted, "追加插入必须反映在查询结果里，实际 " + counted);
        engine.close();

        FileEngine reloaded = newFileEngine();
        reloaded.load("users", csv.toString());
        List<Map<String, Object>> rows = reloaded.querySql("select id from users");
        assertEquals(5, rows.size(), "关闭后重新加载仍必须有 5 行，实际 " + rows);
        reloaded.close();
    }

    /**
     * 分段模式更新/删除：只改命中行所在的段，结果必须落盘（重新加载仍在）。
     */
    @Test
    void segmentedUpdateAndDeletePersist(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        engine.segmentStore(true).rowsPerSegment(2).flushInterval(0).load("users", csv.toString());

        assertEquals(1, engine.update(Row.class).set(Row::getAge, "21").eq(Row::getId, "1").update(),
                "Lambda 更新必须命中 1 行");
        assertEquals(1, engine.delete(Row.class).eq(Row::getId, "2").remove(),
                "Lambda 删除必须命中 1 行");
        assertEquals(1, engine.executeSql("update users set name = 'Cara2' where id = 3"),
                "原生 UPDATE 必须命中 1 行");
        assertEquals(1, engine.executeSql("insert into users (id,name,age) values (4,'Dora',22)"),
                "原生 INSERT 必须命中 1 行");

        List<Map<String, Object>> current = engine.querySql("select id,name,age from users");
        assertEquals(3, current.size(), "更新/删除/插入后必须剩 3 行，实际 " + current);
        assertEquals(List.of("1", "3", "4"),
                current.stream().map(r -> String.valueOf(r.get("id"))).toList());
        assertEquals("21", String.valueOf(current.get(0).get("age")), "更新后的值必须可查");
        assertEquals("Cara2", String.valueOf(current.get(1).get("name")), "原生 UPDATE 后的值必须可查");
        engine.close();

        FileEngine reloaded = newFileEngine();
        reloaded.load("users", csv.toString());
        assertEquals(asText(current),
                asText(reloaded.querySql("select id,name,age from users")),
                "分段模式下改动必须已落盘，重新加载后保持一致");
        reloaded.close();
    }

    /**
     * 分段模式必须保留值类型：CSV 读到的 {@code age} 是数值，
     * 落段再读回若退化成字符串，{@code age > 18} 会静默恒不命中。
     */
    @Test
    void segmentedStorePreservesValueTypesAcrossFlush(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        engine.segmentStore(true).rowsPerSegment(2).flushInterval(0)
                .syncOnWrite(true).load("users", csv.toString());

        assertEquals(2, engine.querySql("select id from users where age > 18").size(),
                "落段后数字比较必须仍然有效（值不能退化成字符串）");
        engine.close();

        FileEngine reloaded = newFileEngine();
        reloaded.load("users", csv.toString());
        assertEquals(2, reloaded.querySql("select id from users where age > 18").size(),
                "从分片段重新加载后数字比较必须仍然有效");
        reloaded.close();
    }

    /**
     * 实体类表名（{@code Row → row}）与加载名（{@code users}）不一致时，
     * 实体插入必须写回同一张表：源文件不能被截断成「只剩新插入的行」。
     */
    @Test
    void entityInsertKeepsWholeTableInSourceFile(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        engine.autoSegmentThreshold(0).load("users", csv.toString());
        assertEquals(2, engine.insertBatch(Row.class,
                List.of(row("4", "Dora", "22"), row("5", "Evan", "28"))));
        assertEquals(5, count(engine), "插入后内存视图必须是 5 行，实际 " + count(engine));
        engine.close();

        FileEngine reloaded = newFileEngine();
        reloaded.autoSegmentThreshold(0).load("users", csv.toString());
        assertEquals(5, count(reloaded),
                "插入后源文件必须保留全表（历史上会被截断成只剩新插入的行）");
        reloaded.close();
    }

    /**
     * 卸载数据源必须先把热行刷盘并释放分片存储：
     * 未 {@code close()} 就卸载，新插入的行也不能丢。
     */
    @Test
    void removeDataSourceFlushesSegments(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        // flushInterval(0) = 不定时刷盘，只有显式 flush / close 才落盘
        engine.segmentStore(true).rowsPerSegment(10).flushInterval(0)
                .load("users", csv.toString());
        assertEquals(2, engine.insertBatch(Row.class,
                List.of(row("4", "Dora", "22"), row("5", "Evan", "28"))));
        // 不调用 close()，直接卸载
        engine.removeDataSource("users");

        FileEngine reloaded = newFileEngine();
        reloaded.load("users", csv.toString());
        assertEquals(5, count(reloaded),
                "卸载时必须把热行刷盘，否则新插入的 2 行会丢");
        reloaded.close();
    }

    /**
     * 分段模式下的原生 SQL 全形态：投影 / WHERE / ORDER BY / LIMIT OFFSET / 聚合 /
     * 类型化查询 / INSERT UPDATE DELETE，并验证 DML 落盘。
     */
    @Test
    void segmentedSqlCoversSelectAndDmlForms(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        engine.segmentStore(true).rowsPerSegment(2).flushInterval(0).load("users", csv.toString());

        // 投影 + WHERE + ORDER BY
        List<Map<String, Object>> ordered =
                engine.querySql("select name from users where age > 18 order by age desc");
        assertEquals(List.of("Cara", "Alice"),
                ordered.stream().map(r -> String.valueOf(r.get("name"))).toList(),
                "ORDER BY 必须生效，实际 " + ordered);

        // LIMIT / OFFSET
        assertEquals(List.of("1", "2"),
                ids(engine.querySql("select id from users order by id limit 2")));
        assertEquals(List.of("2", "3"),
                ids(engine.querySql("select id from users order by id limit 2 offset 1")));

        // 聚合（全数值列统一返回 Number）
        assertEquals(3, num(engine.querySql("select count(*) as c from users"), "c"));
        assertEquals(67, num(engine.querySql("select sum(age) as s from users"), "s"));
        assertEquals(30, num(engine.querySql("select max(age) as m from users"), "m"));
        assertEquals(17, num(engine.querySql("select min(age) as mn from users"), "mn"));

        // 类型化查询
        List<Row> typed = engine.querySql("select id,name from users where id = 2", Row.class);
        assertEquals(1, typed.size(), "类型化查询必须命中 1 行");
        assertEquals("Bob", typed.get(0).getName());

        // DML
        assertEquals(1, engine.executeSql("update users set age = 21 where id = 1"));
        assertEquals(1, engine.executeSql("delete from users where id = 2"));
        assertEquals(1, engine.executeSql("insert into users (id,name,age) values (4,'Dora',22)"));

        assertEquals(3, num(engine.querySql("select count(*) as c from users"), "c"),
                "DML 后行数必须为 3");
        assertEquals(List.of("1", "3", "4"),
                ids(engine.querySql("select id from users order by id")));
        engine.close();

        // DML 必须落盘
        FileEngine reloaded = newFileEngine();
        reloaded.load("users", csv.toString());
        assertEquals(List.of("1", "3", "4"),
                ids(reloaded.querySql("select id from users order by id")),
                "分段表上的原生 DML 必须已落盘");
        assertEquals(21,
                num(reloaded.querySql("select age from users where id = 1"), "age"),
                "UPDATE 写入的值必须落盘");
        reloaded.close();
    }

    /**
     * 数字以字符串形式存放时（CSV / JSONL 载入），ORDER BY 与 MAX/MIN 必须按**数值**比较，
     * 不能退化成字典序（字典序下 {@code "9" > "10"}）。
     */
    @Test
    void sqlOrdersAndAggregatesNumbersNotLexicographically(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("nums.csv");
        Files.writeString(csv, "id,amount\n2,9\n10,100\n9,20\n", StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        engine.segmentStore(true).rowsPerSegment(2).flushInterval(0)
                .load("nums", csv.toString());

        assertEquals(List.of("2", "9", "10"),
                ids(engine.querySql("select id from nums order by id")),
                "ORDER BY 必须按数值排序；字典序会把 10 排到 2 前面");
        assertEquals(List.of("10", "9", "2"),
                ids(engine.querySql("select id from nums order by id desc")));
        assertEquals(100, num(engine.querySql("select max(amount) as m from nums"), "m"),
                "MAX 必须取数值最大的 100；字典序会取到 9");
        assertEquals(9, num(engine.querySql("select min(amount) as mn from nums"), "mn"));
        engine.close();
    }

    /**
     * 取结果集的 id 列。
     */
    private static List<String> ids(List<Map<String, Object>> rows) {
        return rows.stream().map(r -> String.valueOf(r.get("id"))).toList();
    }

    /**
     * 取单行单列的数值。
     */
    private static int num(List<Map<String, Object>> rows, String key) {
        return ((Number) rows.get(0).get(key)).intValue();
    }

    /**
     * 统计总行数。
     */
    private static int count(FileEngine engine) {
        return ((Number) engine.querySql("select count(*) as c from users").get(0).get("c")).intValue();
    }

    /**
     * 上传/写入用的最小实体：列名与 CSV 表头一致。
     *
     * <p>必须是 public + public 无参构造：{@code ReflectUtils.instantiate} 走
     * {@code MethodHandles.lookup().findConstructor(...)}，包级私有类型不可见。</p>
     */
    public static class Row {
        private String id;
        private String name;
        private String age;

        /**
         * 反射实例化需要显式无参构造。
         */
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
    }

    private static Row row(String id, String name, String age) {
        Row row = new Row();
        row.setId(id);
        row.setName(name);
        row.setAge(age);
        return row;
    }

    // ==================== 全范围回归（格式 / 包装器 / 开关 / 边界 / 并发） ====================

    /**
     * TSV 必须按制表符切分（白名单里写了 tsv，就不能当成一列逗号文本读）。
     */
    @Test
    void tsvLoadsWithTabDelimiter(@TempDir Path dir) throws Exception {
        Path tsv = dir.resolve("people.tsv");
        Files.writeString(tsv, "id\tname\tage\n1\tAlice\t20\n2\tBob\t17\n", StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        engine.load("people", tsv.toString());
        List<Map<String, Object>> rows = engine.querySql("select id,name,age from people order by id");
        assertEquals(2, rows.size(), "TSV 两行必须读出，实际 " + rows);
        assertEquals("Alice", rows.get(0).get("name"), "第二列必须切出 name，实际 " + rows.get(0));
        assertEquals("20", String.valueOf(rows.get(0).get("age")));
        engine.close();
    }

    /**
     * 显式 type 为空串时按扩展名识别；扩展名大小写不敏感。
     */
    @Test
    void loadAcceptsUppercaseExtension(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("UPPER.CSV");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        engine.load("users", csv.toString());
        assertEquals(3, engine.querySql("select * from users").size());
        engine.close();
    }

    /**
     * 查询包装器：比较族 + 文本族 + 集合族 + 区间/空值 + 排序分组 + 逻辑组合，
     * 以及布尔回读、分页、单条查询。每条断言落业务结论。
     */
    @Test
    void lambdaWrapperCoversConditionsAndTerminals(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, "id,name,age\n1,Alice,20\n2,Bob,17\n3,Cara,30\n4,,41\n", StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        engine.load("users", csv.toString());

        assertEquals(List.of("1"),
                idsOf(engine.query(Row.class).eq(Row::getName, "Alice").list()));
        assertEquals(2, engine.query(Row.class).ne(Row::getName, "Alice").count(),
                "ne 只计非空且不等于 Alice 的行（name='' 的行按 SQL NULL 语义排除）");
        assertEquals(List.of("3", "4"),
                idsOf(engine.query(Row.class).gt(Row::getAge, "20").list()));
        assertEquals(List.of("2"),
                idsOf(engine.query(Row.class).lt(Row::getAge, "18").list()));
        assertEquals(List.of("1", "3"),
                idsOf(engine.query(Row.class).ge(Row::getAge, "20").lt(Row::getAge, "35").list()));
        assertEquals(List.of("1"),
                idsOf(engine.query(Row.class).le(Row::getAge, "20").gt(Row::getAge, "19").list()));
        assertEquals(1, engine.query(Row.class).like(Row::getName, "%li%").count());
        assertEquals(1, engine.query(Row.class).likeLeft(Row::getName, "%ce").count());
        assertEquals(1, engine.query(Row.class).likeRight(Row::getName, "Al%").count());
        assertEquals(List.of("1", "3"),
                idsOf(engine.query(Row.class).in(Row::getId, List.of("1", "3")).list()));
        assertEquals(2, engine.query(Row.class).notIn(Row::getId, List.of("1", "3")).count());
        assertEquals(1, engine.query(Row.class).isNull(Row::getName).count(),
                "空 name 行（id=4）必须能被 isNull 命中");
        assertEquals(4, engine.query(Row.class).isNotNull(Row::getId).count());
        assertEquals(List.of("1", "3"),
                idsOf(engine.query(Row.class).between(Row::getAge, "20", "30").list()));
        assertEquals(List.of("4", "3", "1", "2"),
                idsOf(engine.query(Row.class).orderByDesc(Row::getAge).list()));
        assertEquals(List.of("2", "1", "3", "4"),
                idsOf(engine.query(Row.class).orderByAsc(Row::getAge).list()));
        assertEquals(List.of("1", "3"),
                idsOf(engine.query(Row.class)
                        .and(w -> w.eq(Row::getAge, "20")).or(w -> w.eq(Row::getAge, "30")).list()));
        assertEquals(1, engine.query(Row.class).eq(Row::getName, "Bob").one().getAge().length() == 0 ? 0 : 1,
                "one() 必须返回唯一匹配实体");
        var page = engine.query(Row.class).orderByAsc(Row::getAge).page(2, 2);
        // age 升序为 2(17)、1(20)、3(30)、4(41)；第二页每页 2 条是 3、4
        assertEquals(List.of("3", "4"), idsOf(page.records()), "第二页记录必须按排序截取");
        assertEquals(4, page.total(), "分页总数必须是全部行数");
        engine.close();
    }

    /**
     * 自动持久化关闭后，变更只留在内存；显式 save 之后才落盘。
     */
    @Test
    void autoPersistOffKeepsChangesInMemoryOnly(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        engine.autoPersist(false).load("users", csv.toString());
        assertEquals(1, engine.executeSql("update users set age = 21 where id = 1"));

        FileEngine probe = newFileEngine();
        probe.autoSegmentThreshold(0).load("users", csv.toString());
        assertEquals("20", String.valueOf(probe.querySql("select age from users where id = 1").get(0).get("age")),
                "autoPersist 关闭时源文件必须保持旧值");
        probe.close();

        engine.save("users");
        FileEngine after = newFileEngine();
        after.autoSegmentThreshold(0).load("users", csv.toString());
        assertEquals("21", String.valueOf(after.querySql("select age from users where id = 1").get(0).get("age")),
                "显式 save 之后源文件必须变为新值");
        after.close();
        engine.close();
    }

    /**
     * 空文件（只有表头）加载后写回必须保留表头，下次 load 仍知道列名。
     */
    @Test
    void headerOnlyFileKeepsHeaderOnRewrite(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("empty.csv");
        Files.writeString(csv, "id,name,age\n", StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        engine.autoSegmentThreshold(0).load("empty", csv.toString());
        assertEquals(0, engine.querySql("select * from empty").size());
        engine.insert(Row.class, row("1", "Alice", "20"));
        engine.save("empty");

        FileEngine reloaded = newFileEngine();
        reloaded.autoSegmentThreshold(0).load("empty", csv.toString());
        List<Map<String, Object>> rows = reloaded.querySql("select id,name,age from empty");
        assertEquals(1, rows.size());
        assertEquals("Alice", rows.get(0).get("name"), "表头必须在写回后保留，实际 " + rows);
        reloaded.close();
        engine.close();
    }

    /**
     * 分段边界：每行一段（rowsPerSegment=1）时全流程仍正确，且删除全部行后段被清干净、重新加载为空表。
     */
    @Test
    void segmentedRowPerSegmentBoundary(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        engine.segmentStore(true).rowsPerSegment(1).flushInterval(0).syncOnWrite(true)
                .load("users", csv.toString());

        assertEquals(List.of("1", "2", "3"),
                ids(engine.querySql("select id from users order by id")));
        // 跨段 LIMIT/OFFSET
        assertEquals(List.of("2", "3"),
                ids(engine.querySql("select id from users order by id limit 2 offset 1")));

        assertEquals(3, engine.executeSql("delete from users"));
        assertEquals(0, engine.querySql("select * from users").size(), "删光后必须为空");
        engine.close();

        FileEngine reloaded = newFileEngine();
        reloaded.load("users", csv.toString());
        assertEquals(0, reloaded.querySql("select * from users").size(),
                "删光后重新加载必须仍为空（段已清干净，不是旧数据复活）");
        reloaded.close();
    }

    /**
     * 自动阈值：达到阈值自动走分段（不显式 segmentStore），阈值压小验证自动切换生效。
     */
    @Test
    void autoSegmentThresholdSwitchesLargeTables(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        engine.autoSegmentThreshold(2).rowsPerSegment(2).flushInterval(0).load("users", csv.toString());
        assertTrue(Files.isDirectory(dir.resolve("users.csv.d")),
                "行数达到自动阈值时必须自动建分片目录（3 行 >= 阈值 2）");
        assertEquals(3, engine.querySql("select * from users").size());
        engine.close();
    }

    /**
     * 未加载的表执行原生 DML 必须明确拒绝，不能静默返回 0 影响。
     */
    @Test
    void dmlOnUnloadedTableIsRejected(@TempDir Path dir) throws Exception {
        FileEngine engine = newFileEngine();
        assertThrows(IllegalStateException.class,
                () -> engine.executeSql("insert into ghost (id) values (1)"),
                "未加载表禁止写入");
        engine.close();
    }

    /**
     * 关闭后的引擎拒绝一切操作（insert / querySql）。
     */
    @Test
    void closedEngineRejectsOperations(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        engine.load("users", csv.toString());
        engine.close();

        assertThrows(IllegalStateException.class,
                () -> engine.insert(Row.class, row("9", "Zed", "9")),
                "关闭后 insert 必须拒绝");
        assertThrows(IllegalStateException.class,
                () -> engine.querySql("select * from users"),
                "关闭后 querySql 必须拒绝");
    }

    /**
     * 分段表 export 后源文件是最新数据，且能被经典模式（内存）重新读到。
     */
    @Test
    void segmentedExportWritesBackToSourceFile(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        engine.segmentStore(true).rowsPerSegment(2).flushInterval(0).load("users", csv.toString());
        engine.insertBatch(Row.class, List.of(row("4", "Dora", "22")));
        engine.export("users");
        engine.close();

        FileEngine classic = newFileEngine();
        classic.autoSegmentThreshold(0).segmentStore(false).load("users", csv.toString());
        assertEquals(List.of("1", "2", "3", "4"),
                ids(classic.querySql("select id from users order by id")),
                "export 后源文件必须包含新增行，实际 "
                        + classic.querySql("select id from users order by id"));
        classic.close();
    }

    /**
     * 段加密：配了密钥时段文件内容逐行加密、文件名不透明化（不含明文序号），
     * 源文件删掉后仍能用同一密钥读回；错密钥必须抛错而不是返回空表。
     */
    @Test
    void encryptedSegmentsHideContentAndNames(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        engine.segmentStore(true).rowsPerSegment(2).flushInterval(0)
                .segmentKey("probe-secret-1").load("users", csv.toString());
        assertEquals(3, engine.querySql("select * from users").size());
        engine.close();

        Path segDir = dir.resolve("users.csv.d");
        List<String> names;
        try (var stream = Files.list(segDir)) {
            names = stream.map(p -> p.getFileName().toString()).toList();
        }
        assertTrue(names.stream().anyMatch(n -> n.endsWith(".seg")),
                "加密模式段文件必须是 .seg 后缀，实际 " + names);
        assertFalse(names.stream().anyMatch(n -> n.startsWith("part-")),
                "加密模式不得再出现明文 part- 文件名，实际 " + names);
        for (String name : names) {
            if (name.endsWith(".seg")) {
                String body = Files.readString(segDir.resolve(name), StandardCharsets.UTF_8);
                assertFalse(body.contains("Alice"), "密文段不得包含明文值，文件 " + name);
                assertFalse(body.contains("\"name\""), "密文段不得包含明文字段名，文件 " + name);
                assertTrue(body.lines().allMatch(l -> l.isBlank() || l.startsWith("enc1~")),
                        "密文段每行必须带 enc1~ 前缀，实际首行=" + body.lines().findFirst().orElse(""));
            }
        }

        Files.delete(csv);
        FileEngine reloaded = newFileEngine();
        reloaded.segmentKey("probe-secret-1").autoSegmentThreshold(0).load("users", csv.toString());
        assertEquals(List.of("1", "2", "3"),
                reloaded.querySql("select id from users order by id").stream()
                        .map(r -> String.valueOf(r.get("id"))).toList(),
                "同密钥重开必须能解密读回全部行");
        reloaded.close();

        // 错密钥在 load 期（解密文件名建序号表时）就必须 fail-fast，
        // 不得先当空表挂载、查询时再静默返回 0 行冒充「已删光」。
        FileEngine wrong = newFileEngine();
        wrong.segmentKey("probe-wrong").autoSegmentThreshold(0);
        assertThrows(RuntimeException.class,
                () -> wrong.load("users", csv.toString()),
                "错密钥打开密文目录必须抛错，不得静默当空表");
    }

    /**
     * 旧明文分段目录兼容：未配密钥写出的目录，配上密钥打开仍能直读旧段，
     * 新追加的段为密文；整表重写后全部转密。
     */
    @Test
    void encryptedOpenReadsLegacyPlainSegments(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);

        FileEngine plain = newFileEngine();
        plain.segmentStore(true).rowsPerSegment(2).flushInterval(0).load("users", csv.toString());
        plain.close();

        Path segDir = dir.resolve("users.csv.d");
        try (var stream = Files.list(segDir)) {
            assertTrue(stream.anyMatch(p -> p.getFileName().toString().startsWith("part-")),
                    "无密钥时必须仍写明文段");
        }

        FileEngine enc = newFileEngine();
        enc.segmentStore(true).rowsPerSegment(2).flushInterval(0)
                .segmentKey("probe-secret-2").load("users", csv.toString());
        assertEquals(3, enc.querySql("select * from users").size(),
                "配密钥打开旧明文目录必须能读到旧段");
        enc.insert(Row.class, row("4", "Dora", "22"));
        enc.flushAll();
        assertEquals(4, enc.querySql("select * from users").size());
        enc.close();

        FileEngine again = newFileEngine();
        again.segmentKey("probe-secret-2").autoSegmentThreshold(0).load("users", csv.toString());
        assertEquals(List.of("1", "2", "3", "4"),
                again.querySql("select id from users order by id").stream()
                        .map(r -> String.valueOf(r.get("id"))).toList(),
                "混写目录重开后旧明文段 + 新密文段必须按序读全");
        again.close();
    }

    /**
     * 可选自增主键：插入时为空自动回填并写回实体；重启后从存量最大值续号，不重号。
     */
    @Test
    void autoIncrementFillsAndResumes(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        engine.segmentStore(true).rowsPerSegment(2).flushInterval(0)
                .autoIncrement("id").load("users", csv.toString());
        Row fresh = new Row();
        fresh.setName("Dora");
        fresh.setAge("22");
        assertEquals(1, engine.insert(Row.class, fresh));
        assertEquals("4", fresh.getId(), "id 为空必须回填下一个水位并写回实体，实际 " + fresh.getId());
        Row explicit = row("100", "Evan", "28");
        engine.insert(Row.class, explicit);
        assertEquals("100", explicit.getId(), "显式 id 必须保留");
        engine.close();

        FileEngine reloaded = newFileEngine();
        reloaded.segmentStore(true).rowsPerSegment(2).flushInterval(0)
                .autoIncrement("id").load("users", csv.toString());
        Row next = new Row();
        next.setName("Fred");
        next.setAge("30");
        reloaded.insert(Row.class, next);
        assertEquals("101", next.getId(),
                "重启续号必须超过存量最大值 100，实际 " + next.getId());
        assertEquals(List.of("1", "2", "3", "4", "100", "101"),
                reloaded.querySql("select id from users order by id").stream()
                        .map(r -> String.valueOf(r.get("id"))).toList());
        reloaded.close();
    }

    /**
     * 单写者：同一分片目录第二个引擎实例打开必须直接拒绝，不得静默双写。
     */
    @Test
    void secondWriterIsRejected(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);

        FileEngine first = newFileEngine();
        first.segmentStore(true).rowsPerSegment(2).flushInterval(0).load("users", csv.toString());

        FileEngine second = newFileEngine();
        second.segmentStore(true).rowsPerSegment(2).flushInterval(0);
        assertThrows(RuntimeException.class,
                () -> second.load("users", csv.toString()),
                "第二个写者打开同一分片目录必须被文件锁拒绝");
        first.close();

        // 释放后可重新打开
        FileEngine again = newFileEngine();
        again.segmentStore(true).rowsPerSegment(2).flushInterval(0).load("users", csv.toString());
        assertEquals(3, again.querySql("select * from users").size());
        again.close();
    }

    /**
     * 行转换（TransferConnector 同步桥）：落盘前 rename/drop/defaults 生效，
     * 读回即转换后形状；未配连接器时行直通（既有行为不变）。
     */
    @Test
    void rowTransferConnectorTransformsOnWrite(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);

        // 按名取用 file-row（SPI 主入口）；上下文规则独立于引擎构造
        com.chua.common.support.network.server.transfer.TransferConnector connector =
                com.chua.common.support.spi.ServiceProvider.of(
                        com.chua.common.support.network.server.transfer.TransferConnector.class)
                        .getExtension("file-row");
        assertNotNull(connector, "file-row 连接器必须已注册");

        FileEngine engine = newFileEngine();
        engine.segmentStore(true).rowsPerSegment(100).flushInterval(0)
                .rowConnector(connector).load("users", csv.toString());
        Map<String, Object> converted = engine.transferRow(
                Map.of("id", "9", "name", " Zed ", "age", "", "secret", "x"), "write");
        // 连接器本身（无 config 时直通结构）与引擎桥接各断一遍：
        assertEquals("9", String.valueOf(converted.get("id")));
        engine.close();

        // 带规则的连接器实例：改名 + 丢列 + 补默认，落盘后读回即转换形状
        com.chua.common.support.network.server.transfer.TransferConnector ruled =
                new com.chua.datasource.support.engine.transfer.FileRowTransferConnector() {
                    @Override
                    public reactor.core.publisher.Flux<com.chua.common.support.network.server.transfer.TransferFrame> transfer(
                            com.chua.common.support.network.server.transfer.TransferContext context,
                            reactor.core.publisher.Flux<com.chua.common.support.network.server.transfer.TransferFrame> frames) {
                        com.chua.common.support.network.server.transfer.TransferContext withRules =
                                new com.chua.common.support.network.server.transfer.TransferContext(
                                        context.source(), context.target(),
                                        Map.of("rename", "name=display_name",
                                                "drop", "secret",
                                                "defaults", "age=0"));
                        return super.transfer(withRules, frames);
                    }
                };
        FileEngine e2 = newFileEngine();
        e2.segmentStore(true).rowsPerSegment(2).flushInterval(0)
                .rowConnector(ruled).load("users", csv.toString());
        e2.insert(Row.class, row("9", "Zed", ""));
        e2.flushAll();
        List<Map<String, Object>> rows = e2.querySql(
                "select id, display_name from users where id = '9'");
        assertEquals(1, rows.size());
        assertEquals("Zed", String.valueOf(rows.get(0).get("display_name")),
                "rename 后列名必须为 display_name，实际 " + rows.get(0));
        e2.close();
    }

    /**
     * 边写边读：分段表在持续追加的同时反复扫描，结果行数只增不减且不出现丢行/重复。
     */
    @Test
    void concurrentAppendAndScanStaysConsistent(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("users.csv");
        Files.writeString(csv, CSV, StandardCharsets.UTF_8);

        FileEngine engine = newFileEngine();
        engine.segmentStore(true).rowsPerSegment(10).flushInterval(1).load("users", csv.toString());

        int total = 300;
        Thread writer = new Thread(() -> {
            for (int i = 0; i < total; i++) {
                engine.insert(Row.class, row(String.valueOf(1000 + i), "n" + i, "30"));
            }
        }, "fe-writer");
        writer.start();

        int previous = 3;
        long deadline = System.currentTimeMillis() + 60_000L;
        while (writer.isAlive() && System.currentTimeMillis() < deadline) {
            long now = engine.query(Row.class).count();
            assertTrue(now >= previous,
                    "扫描读到的行数只能增长（previous=" + previous + ", now=" + now + "）");
            previous = (int) now;
        }
        writer.join();
        assertEquals(3 + total, engine.query(Row.class).count(),
                "并发追加完成后行数必须等于初始 + 追加");
        engine.close();
    }

    /**
     * 取结果集 id 列（对象版）。
     */
    private static List<String> idsOf(List<Row> rows) {
        return rows.stream().map(Row::getId).toList();
    }
}
