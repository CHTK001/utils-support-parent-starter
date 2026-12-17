package com.chua.datasource.support.engine;

import com.chua.common.support.lang.datasource.engine.Engine;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Engine} 门户测试：内存引擎的真实 CRUD 与安全约束。
 *
 * <p>门户口径：调用方只经 {@link Engine#create(String)} 取实现，用
 * {@code insert / query(Class).list() / count / delete(Class).eq(...).remove() / query(sql)}
 * 使用；断言落在「写进去能查到、删掉就没了、危险操作被拒绝」。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class EngineTest {

    /**
     * 注册表：memory / file 可按名取到，未知类型返回 null。
     */
    @Test
    void createResolvesLocalEngines() {
        Engine memory = Engine.create("memory");
        assertNotNull(memory, "memory 引擎必须已注册");
        assertEquals("InMemoryEngine", memory.getClass().getSimpleName());
        assertTrue(memory.supportsSql(), "内存引擎按对象模型也支持 SQL 查询");

        Engine file = Engine.create("file");
        assertNotNull(file, "file 引擎必须已注册");
        assertTrue(file.supportsSql());

        assertNull(Engine.create("no-such-engine"));
    }

    /**
     * 内存引擎 CRUD：插入 → 列表 → 计数 → 条件删除 → 计数。
     */
    @Test
    void memoryEngineCrudRoundTrip() {
        Engine engine = Engine.create("memory");
        assertNotNull(engine);

        assertEquals(1, engine.insert(Sample.class, new Sample(1L, "张三")));
        assertEquals(1, engine.insert(Sample.class, new Sample(2L, "李四")));

        List<Sample> all = engine.query(Sample.class).list();
        assertEquals(2, all.size(), "插入两行后必须查到两行，实际 " + all);
        assertEquals(2L, engine.count(engine.query(Sample.class)));

        Sample one = engine.query(Sample.class).eq(Sample::getId, 2L).one();
        assertNotNull(one, "条件查询必须命中");
        assertEquals("李四", one.getName());
        assertNull(engine.query(Sample.class).eq(Sample::getId, 99L).one(),
                "未命中必须返回 null 而不是空对象");

        assertEquals(1, engine.delete(Sample.class).eq(Sample::getId, 1L).remove(),
                "条件删除必须返回删除行数");
        assertEquals(1L, engine.count(engine.query(Sample.class)));
        List<Sample> left = engine.query(Sample.class).list();
        assertEquals(1, left.size());
        assertEquals("李四", left.get(0).getName());
    }

    /**
     * SQL 查询：内存引擎对对象模型同样提供 SQL 视图，结果字段可读。
     */
    @Test
    void memoryEngineExposesSqlView() {
        Engine engine = Engine.create("memory");
        assertNotNull(engine);
        engine.insert(SqlSample.class, new SqlSample(7L, "王五"));

        List<java.util.Map<String, Object>> rows = engine.query("select * from sql_sample");
        assertEquals(1, rows.size(), "SQL 视图必须能查到刚插入的行，实际 " + rows);
        assertTrue(rows.get(0).containsKey("name") || rows.get(0).containsKey("NAME"),
                "结果必须带列名: " + rows.get(0));
        assertEquals("王五", String.valueOf(rows.get(0).getOrDefault("name",
                rows.get(0).get("NAME"))));
    }

    /**
     * 安全约束：无条件删除必须被拒绝，不能清空整表。
     */
    @Test
    void deleteWithoutWhereIsRefused() {
        Engine engine = Engine.create("memory");
        assertNotNull(engine);
        engine.insert(GuardSample.class, new GuardSample(11L, "保住我"));

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> engine.delete(GuardSample.class).remove(),
                "无条件删除必须被拒绝");
        assertTrue(refused.getMessage().contains("WHERE"), "错误信息必须点明缺少 WHERE: "
                + refused.getMessage());
        assertEquals(1L, engine.count(engine.query(GuardSample.class)), "被拒绝后数据必须还在");
    }

    /**
     * 分页：内存引擎按页截断，页码越界返回空页。
     */
    @Test
    void memoryEnginePagesRows() {
        Engine engine = Engine.create("memory");
        assertNotNull(engine);
        for (int i = 1; i <= 5; i++) {
            engine.insert(PageSample.class, new PageSample((long) i, "n" + i));
        }

        List<PageSample> firstPage = engine.query(PageSample.class).orderByAsc(PageSample::getId)
                .page(1, 2).getRecords();
        assertEquals(2, firstPage.size());
        assertEquals(1L, firstPage.get(0).getId());

        List<PageSample> lastPage = engine.query(PageSample.class).orderByAsc(PageSample::getId)
                .page(3, 2).getRecords();
        assertEquals(1, lastPage.size(), "第 3 页只剩 1 条，实际 " + lastPage);

        com.chua.common.support.lang.datasource.page.Page<PageSample> beyond =
                engine.query(PageSample.class).orderByAsc(PageSample::getId).page(9, 2);
        assertTrue(beyond.isEmpty(), "越界页必须为空，实际 " + beyond.getRecords());
        assertEquals(5L, beyond.getTotal(), "总数必须回传真实行数");
    }

    /**
     * 条件与排序算子：等值走索引、IN 走集合查找、范围走预转换比较、LIKE 走 SQL 语义、排序按方向反号。
     *
     * <p>这几条正好覆盖查询期的取值句柄与排序项预编译，断言落在「查出来的行集合与顺序」上，
     * 不关心内部是否命中索引或是否用了哈希集合。</p>
     */
    @Test
    void memoryEngineOperatorsStayCorrect() {
        Engine engine = Engine.create("memory");
        assertNotNull(engine);
        for (int i = 1; i <= 12; i++) {
            engine.insert(OpSample.class, new OpSample((long) i, "row-" + i));
        }

        List<OpSample> desc = engine.query(OpSample.class).orderByDesc(OpSample::getId).list();
        assertEquals(12, desc.size(), "插入 12 行必须查到 12 行，实际 " + desc.size());
        assertEquals(12L, desc.get(0).getId(), "降序首行必须最大");
        assertEquals(1L, desc.get(desc.size() - 1).getId(), "降序末行必须最小");

        List<Long> inHits = engine.query(OpSample.class)
                .in(OpSample::getId, List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L))
                .list().stream().map(OpSample::getId).sorted().toList();
        assertEquals(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L), inHits, "IN 必须精确命中给定集合");

        List<Long> likeHits = engine.query(OpSample.class).like(OpSample::getName, "row-1%")
                .list().stream().map(OpSample::getId).sorted().toList();
        assertEquals(List.of(1L, 10L, 11L, 12L), likeHits, "LIKE 的 % 必须匹配任意长度字符序列");

        List<Long> rangeHits = engine.query(OpSample.class).between(OpSample::getId, 3L, 5L)
                .list().stream().map(OpSample::getId).sorted().toList();
        assertEquals(List.of(3L, 4L, 5L), rangeHits, "BETWEEN 上下界都必须包含");

        List<Long> greater = engine.query(OpSample.class).gt(OpSample::getId, 9L)
                .orderByAsc(OpSample::getId).list().stream().map(OpSample::getId).toList();
        assertEquals(List.of(10L, 11L, 12L), greater, "范围比较 + 升序必须同时生效");
    }

    /**
     * 计数与无排序分页：计数不得依赖「先建出整张结果表」，无 ORDER BY 的分页按插入顺序切片。
     */
    @Test
    void memoryEngineCountAndUnsortedPage() {
        Engine engine = Engine.create("memory");
        assertNotNull(engine);
        for (int i = 1; i <= 5; i++) {
            engine.insert(SliceSample.class, new SliceSample((long) i, "s" + i));
        }

        assertEquals(3L, engine.query(SliceSample.class).gt(SliceSample::getId, 2L).count(),
                "条件计数必须只算命中行");
        assertEquals(0L, engine.query(SliceSample.class).gt(SliceSample::getId, 99L).count(),
                "无命中必须返回 0");
        assertEquals(5L, engine.query(SliceSample.class).count(), "无条件计数必须等于总行数");

        com.chua.common.support.lang.datasource.page.Page<SliceSample> second =
                engine.query(SliceSample.class).page(2, 2);
        assertEquals(5L, second.getTotal(), "总数必须回传命中行数");
        assertEquals(2, second.getRecords().size());
        assertEquals(3L, second.getRecords().get(0).getId(), "无 ORDER BY 必须按插入顺序切片");
        assertEquals(4L, second.getRecords().get(1).getId());

        com.chua.common.support.lang.datasource.page.Page<SliceSample> beyond =
                engine.query(SliceSample.class).page(9, 2);
        assertTrue(beyond.isEmpty(), "越界页必须为空");
        assertEquals(5L, beyond.getTotal());
    }

    /**
     * 测试用实体：字段名即列名。
     */
    public static final class Sample {

        /**
         * 主键。
         */
        private Long id;

        /**
         * 名称。
         */
        private String name;

        public Sample() {
        }

        public Sample(Long id, String name) {
            this.id = id;
            this.name = name;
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

        @Override
        public String toString() {
            return "Sample(" + id + "," + name + ")";
        }
    }

    /**
     * SQL 视图用例实体（独立表，避免与其它用例共用内存表）。
     */
    public static final class SqlSample {

        private Long id;

        private String name;

        public SqlSample() {
        }

        public SqlSample(Long id, String name) {
            this.id = id;
            this.name = name;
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
    }

    /**
     * 无条件删除用例实体（独立表）。
     */
    public static final class GuardSample {

        private Long id;

        private String name;

        public GuardSample() {
        }

        public GuardSample(Long id, String name) {
            this.id = id;
            this.name = name;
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
    }

    /**
     * 分页用例实体（独立表）。
     */
    public static final class PageSample {

        private Long id;

        private String name;

        public PageSample() {
        }

        public PageSample(Long id, String name) {
            this.id = id;
            this.name = name;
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
    }

    /**
     * 条件与排序算子用例实体（独立表，避免与分页用例共用同一张内存表）。
     */
    public static final class OpSample {

        private Long id;

        private String name;

        public OpSample() {
        }

        public OpSample(Long id, String name) {
            this.id = id;
            this.name = name;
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

        @Override
        public String toString() {
            return "OpSample(" + id + "," + name + ")";
        }
    }

    /**
     * 计数与无排序分页用例实体（独立表，避免与其它用例共用同一张内存表）。
     */
    public static final class SliceSample {

        private Long id;

        private String name;

        public SliceSample() {
        }

        public SliceSample(Long id, String name) {
            this.id = id;
            this.name = name;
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
    }
}
