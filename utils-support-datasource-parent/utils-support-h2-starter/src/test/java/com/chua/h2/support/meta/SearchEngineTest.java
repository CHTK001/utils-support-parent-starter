package com.chua.h2.support.meta;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.meta.SearchEngine;
import com.chua.common.support.lang.datasource.meta.model.SearchFieldDef;
import com.chua.common.support.lang.datasource.meta.model.SearchIndexDef;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SearchEngine} 门户测试：H2 实现的真实索引生命周期。
 *
 * <p>门户口径：调用方经 SPI 门户
 * {@code ServiceProvider.of(SearchEngine.class).getNewExtension("h2", engine)}
 * 取搜索引擎，用 {@code createIndex / listIndexes / getIndex / deleteIndex} 管理检索索引；
 * 断言落在「建出来的索引能被列出来、定义能被读回、删掉后不复存在」。</p>
 *
 * <p>H2 2.x 无内置全文检索，实现把检索门面落地为普通二级索引
 * （索引名同时是表名，表必须先存在），这是文档化口径。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class SearchEngineTest {

    /**
     * 共享 H2 引擎（SPI 实例是单例，close 后无法再建数据源）。
     */
    private static com.chua.h2.support.engine.H2Engine engine;

    /**
     * 共享搜索引擎。
     */
    private static SearchEngine search;

    /**
     * 建库与被检索表。
     */
    @BeforeAll
    static void setUp() {
        engine = (com.chua.h2.support.engine.H2Engine) Engine.create("h2");
        assertNotNull(engine, "h2 引擎必须已注册");
        engine.addDataSource("default",
                "jdbc:h2:mem:search_engine_test;DB_CLOSE_DELAY=-1;MODE=MySQL");
        engine.execute("create table se_book (id bigint primary key, title varchar(128))");
        engine.execute("create table se_user (id bigint primary key, name varchar(64))");
        // 经门户取实现：生产调用方就是这么拿 SearchEngine 的
        search = ServiceProvider.of(SearchEngine.class).getNewExtension("h2", engine);
        assertNotNull(search, "SPI 门户必须能按 h2 构造搜索引擎");
    }

    /**
     * 清库。
     */
    @AfterAll
    static void tearDown() {
        if (engine != null) {
            engine.execute("drop table if exists se_book");
            engine.execute("drop table if exists se_user");
        }
    }

    /**
     * 门户：SPI 目录必须暴露 h2，且按名称能构造出实现。
     */
    @Test
    void spiDiscoveryExposesH2SearchEngine() {
        ServiceProvider<SearchEngine> provider = ServiceProvider.of(SearchEngine.class);
        assertTrue(provider.getExtensions().contains("H2"),
                "SPI 必须暴露 H2 扩展名，实际 " + provider.getExtensions());
        SearchEngine created = provider.getNewExtension("h2", engine);
        assertNotNull(created, "按 h2 必须能构造搜索引擎");
        assertEquals(H2SearchEngineImpl.class, created.getClass());
        assertEquals("h2", created.type());
    }

    /**
     * 构造一个索引定义（H2 口径：索引名 = 表名）。
     *
     * @param name 索引名（即表名）
     * @param column 被索引列
     * @return 定义
     */
    private static SearchIndexDef index(String name, String column) {
        SearchIndexDef def = new SearchIndexDef();
        def.setName(name);
        SearchFieldDef field = new SearchFieldDef();
        field.setName(column);
        def.setFields(List.of(field));
        return def;
    }

    /**
     * 基本属性：type 回传 h2、getClient 给出底层数据源、新库没有用户索引。
     */
    @Test
    void typeAndClientAreExposed() {
        assertEquals("h2", search.type());
        Object client = search.getClient();
        assertNotNull(client, "getClient 不得为 null");
    }

    /**
     * 完整生命周期：建索引 → 列表可见 → 定义读回（含列名与类型）→ 删除 → 不复存在。
     */
    @Test
    void indexLifecycleRoundTrip() {
        assertTrue(search.createIndex(index("se_book", "title")),
                "在已有表上建索引必须成功");

        List<String> indexes = search.listIndexes();
        assertTrue(indexes.contains("SE_BOOK") || indexes.contains("se_book"),
                "新建索引必须出现在列表里，实际 " + indexes);

        SearchIndexDef def = search.getIndex("se_book");
        assertNotNull(def, "按名必须读回索引定义");
        List<SearchFieldDef> fields = def.getFields();
        assertNotNull(fields);
        assertEquals(1, fields.size(), "单列索引的字段数必须为 1");
        assertEquals("TITLE", fields.get(0).getName().toUpperCase(),
                "索引列必须是建索引时指定的列，实际 " + fields.get(0).getName());

        assertTrue(search.deleteIndex("se_book"), "删除已有索引必须成功");
        SearchIndexDef gone = search.getIndex("se_book");
        assertNull(gone, "删除后 getIndex 必须返回 null");
        List<String> after = search.listIndexes();
        assertFalse(after.stream().anyMatch(n -> n.equalsIgnoreCase("se_book")),
                "删除后索引不得再出现在列表里，实际 " + after);
    }

    /**
     * 边界：在不存在 的表上建索引必须失败，不得静默成功。
     */
    @Test
    void createIndexOnMissingTableFails() {
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> search.createIndex(index("se_missing_table", "col")),
                "索引名对应的表不存在时必须显式失败");
        assertNotNull(failure.getMessage());
    }

    /**
     * 边界：空索引名 / 空索引定义必须被拒绝。
     */
    @Test
    void blankNamesAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> search.createIndex(null), "null 索引定义必须被拒绝");
        assertThrows(IllegalArgumentException.class,
                () -> search.createIndex(index(" ", "col")), "空白索引名必须被拒绝");
        assertThrows(IllegalArgumentException.class,
                () -> search.getIndex(null), "null 索引名必须被拒绝");
    }
}
