package com.chua.parquet.support.engine;

import com.chua.common.support.lang.datasource.engine.Engine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ParquetEngine} 原生 SQL 通道（{@link ParquetSqlExecutor}）门户测试：
 * 用真实临时目录的真实 parquet 文件自证「SQL 写进去能查回、改了能生效、删了就没了」。
 *
 * <p>门户口径：调用方只经 {@code Engine.querySql / executeSql / queryPage / batchSql / count / queryValue}
 * 使用（这些入口在接口 default 方法里全部汇聚到 {@code getExecutor()}），不直接 new 执行器。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ParquetEngineSqlTest {

    /**
     * 建一个指向临时目录的引擎。
     */
    private static ParquetEngine engine(Path temp) {
        ParquetEngine engine = new ParquetEngine();
        engine.addDataSource("default", temp.toString());
        return engine;
    }

    /**
     * 能力声明：目录初始化后 supportsSql 必须为 true 且执行器非空；
     * 未初始化目录时两者都为 false/null（能力声明与实际一致，不虚报）。
     */
    @Test
    void supportsSqlReflectsRealCapability(@TempDir Path temp) {
        ParquetEngine uninitialized = new ParquetEngine();
        assertFalse(uninitialized.supportsSql(), "未初始化目录时不得虚报支持 SQL");
        assertNull(uninitialized.getExecutor());

        try (ParquetEngine engine = engine(temp)) {
            assertTrue(engine.supportsSql(), "目录初始化后必须支持原生 SQL");
            assertNotNull(engine.getExecutor());
        }
    }

    /**
     * INSERT → SELECT 全链路：写两行查两行，参数绑定生效。
     */
    @Test
    void insertThenSelectRoundTrip(@TempDir Path temp) {
        try (ParquetEngine engine = engine(temp)) {
            assertEquals(1, engine.executeSql(
                    "INSERT INTO person (id, name, age) VALUES (?, ?, ?)", 1, "张三", 18));
            assertEquals(1, engine.executeSql(
                    "INSERT INTO person (id, name, age) VALUES (?, ?, ?)", 2, "李四", 25));

            List<Map<String, Object>> all = engine.querySql("SELECT * FROM person");
            assertEquals(2, all.size(), "两行必须都能查回，实际 " + all);

            List<Map<String, Object>> adults = engine.querySql(
                    "SELECT * FROM person WHERE age > ?", 20);
            assertEquals(1, adults.size());
            assertEquals("李四", String.valueOf(adults.get(0).get("name")));
        }
    }

    /**
     * 类型化查询：querySql(ql, Class) 映射为实体。
     */
    @Test
    void typedQueryMapsToEntity(@TempDir Path temp) {
        try (ParquetEngine engine = engine(temp)) {
            engine.executeSql("INSERT INTO person (id, name, age) VALUES (?, ?, ?)", 7, "王五", 30);
            List<Person> people = engine.querySql("SELECT * FROM person WHERE id = ?", Person.class, 7);
            assertEquals(1, people.size());
            Person person = people.get(0);
            assertEquals("王五", person.getName());
            assertEquals(30, person.getAge());
        }
    }

    /**
     * 聚合与标量：COUNT(*)、AVG 走统一求值链路。
     */
    @Test
    void aggregatesAndScalarValues(@TempDir Path temp) {
        try (ParquetEngine engine = engine(temp)) {
            engine.executeSql("INSERT INTO person (id, name, age) VALUES (?, ?, ?)", 1, "a", 10);
            engine.executeSql("INSERT INTO person (id, name, age) VALUES (?, ?, ?)", 2, "b", 30);

            assertEquals(2L, engine.count("SELECT COUNT(*) FROM person"));
            Object avg = engine.queryValue("SELECT AVG(age) FROM person");
            assertNotNull(avg, "AVG 聚合必须有值");
            assertEquals(20.0, Double.parseDouble(String.valueOf(avg)), 0.001);
        }
    }

    /**
     * UPDATE：改了能生效、返回真实行数、未命中不重写文件。
     */
    @Test
    void updateChangesRowsAndReturnsCount(@TempDir Path temp) {
        try (ParquetEngine engine = engine(temp)) {
            engine.executeSql("INSERT INTO person (id, name, age) VALUES (?, ?, ?)", 1, "a", 10);
            engine.executeSql("INSERT INTO person (id, name, age) VALUES (?, ?, ?)", 2, "b", 30);

            assertEquals(1, engine.executeSql(
                    "UPDATE person SET name = ? WHERE id = ?", "改后", 2));
            List<Map<String, Object>> rows = engine.querySql("SELECT * FROM person WHERE id = 2");
            assertEquals("改后", String.valueOf(rows.get(0).get("name")));

            assertEquals(0, engine.executeSql(
                    "UPDATE person SET name = ? WHERE id = ?", "无人", 99), "未命中必须返回 0");
        }
    }

    /**
     * DELETE：删了就没了，返回真实删除数。
     */
    @Test
    void deleteRemovesRows(@TempDir Path temp) {
        try (ParquetEngine engine = engine(temp)) {
            engine.executeSql("INSERT INTO person (id, name, age) VALUES (?, ?, ?)", 1, "a", 10);
            engine.executeSql("INSERT INTO person (id, name, age) VALUES (?, ?, ?)", 2, "b", 30);
            engine.executeSql("INSERT INTO person (id, name, age) VALUES (?, ?, ?)", 3, "c", 50);

            assertEquals(2, engine.executeSql("DELETE FROM person WHERE age > ?", 15));
            assertEquals(1L, engine.count("SELECT COUNT(*) FROM person"));
            assertEquals("a", String.valueOf(engine.querySql("SELECT * FROM person").get(0).get("name")));
        }
    }

    /**
     * 分页：queryPage 按 LIMIT/OFFSET 语义截取。
     */
    @Test
    void queryPageSlicesResults(@TempDir Path temp) {
        try (ParquetEngine engine = engine(temp)) {
            for (int i = 1; i <= 5; i++) {
                engine.executeSql("INSERT INTO person (id, name, age) VALUES (?, ?, ?)", i, "n" + i, i * 10);
            }
            List<Map<String, Object>> page2 = engine.queryPage(
                    "SELECT * FROM person ORDER BY id ASC", 2, 2);
            assertEquals(2, page2.size());
            assertEquals("n3", String.valueOf(page2.get(0).get("name")));
            assertEquals("n4", String.valueOf(page2.get(1).get("name")));
        }
    }

    /**
     * 批量：batchSql 逐条执行并返回各自行数。
     */
    @Test
    void batchSqlExecutesEachRow(@TempDir Path temp) {
        try (ParquetEngine engine = engine(temp)) {
            int[] affected = engine.batchSql("INSERT INTO person (id, name, age) VALUES (?, ?, ?)",
                    List.of(new Object[]{1, "a", 10}, new Object[]{2, "b", 20}));
            assertEquals(2, affected.length);
            assertEquals(2L, engine.count("SELECT COUNT(*) FROM person"));
        }
    }

    /**
     * 持久性：SQL 写入关闭引擎后重开，数据仍在文件里。
     */
    @Test
    void sqlWritesSurviveEngineRecreation(@TempDir Path temp) {
        try (ParquetEngine first = engine(temp)) {
            first.executeSql("INSERT INTO person (id, name, age) VALUES (?, ?, ?)", 9, "持久", 42);
        }
        try (ParquetEngine second = engine(temp)) {
            assertEquals(1L, second.count("SELECT COUNT(*) FROM person"));
            assertEquals("持久", String.valueOf(
                    second.querySql("SELECT * FROM person WHERE id = 9").get(0).get("name")));
        }
    }

    /**
     * 非法语句：空语句与不支持的关键字给可定位异常；
     * 参数个数不足时按内存 SQL 语义以 null 绑定（与内存引擎口径一致），不额外收紧。
     */
    @Test
    void invalidStatementsRejected(@TempDir Path temp) {
        try (ParquetEngine engine = engine(temp)) {
            assertThrows(IllegalArgumentException.class, () -> engine.executeSql("  "));
            assertThrows(IllegalArgumentException.class, () -> engine.executeSql("DROP TABLE person"));
            // 参数不足：null 绑定后无命中行，属正常语义（内存引擎同口径）
            assertTrue(engine.querySql("SELECT * FROM person WHERE name = ?").isEmpty());
        }
    }

    /**
     * Lambda 与 SQL 双通道共存：store 实体后 SQL 也能查到（同一文件事实来源）。
     */
    @Test
    void lambdaAndSqlShareTheSameFile(@TempDir Path temp) {
        try (ParquetEngine engine = engine(temp)) {
            Person person = new Person();
            person.setId(100L);
            person.setName("实体路径");
            person.setAge(60);
            engine.store("person", List.of(person));

            // 实体路径写入的行，SQL 通道必须能读到（列名是 snake_case 后的 Avro 名）
            assertEquals(1L, engine.count("SELECT COUNT(*) FROM person"));
            List<Map<String, Object>> rows = engine.querySql("SELECT * FROM person WHERE id = ?", 100);
            assertEquals("实体路径", String.valueOf(rows.get(0).get("name")));
        }
    }

    /**
     * 回归：实体写入的数值列被 SQL 更新后，列类型不得退化成 string
     * （否则 Lambda 查询读回时会类型错位）。
     */
    @Test
    void sqlUpdatePreservesEntityColumnTypes(@TempDir Path temp) {
        try (ParquetEngine engine = engine(temp)) {
            Person person = new Person();
            person.setId(1L);
            person.setName("原名");
            person.setAge(20);
            engine.store("person", List.of(person));

            assertEquals(1, engine.executeSql("UPDATE person SET age = ? WHERE id = ?", 30, 1));

            // Lambda 通道读回：age 必须仍是整型
            List<Person> people = engine.query(Person.class).list();
            assertEquals(1, people.size());
            assertEquals(30, people.get(0).getAge(), "SQL 更新后数值列类型必须保持");
            assertEquals("原名", people.get(0).getName());
        }
    }

    /**
     * 测试实体。
     */
    public static class Person {
        private Long id;
        private String name;
        private Integer age;

        public Person() {
        }

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public Integer getAge() {
            return age;
        }

        public void setAge(Integer age) {
            this.age = age;
        }
    }
}