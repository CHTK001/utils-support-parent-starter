package com.chua.h2.support.meta;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.meta.MetaSearch;
import com.chua.common.support.lang.datasource.meta.model.SearchFieldDef;
import com.chua.common.support.lang.datasource.meta.model.SearchIndexDef;
import com.chua.h2.support.engine.H2Engine;
import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code Engine.meta().search()} 门户测试：H2 索引门面（索引名 = 表名）。
 *
 * <p>H2 2.x 无内置全文检索，本实现把 {@code create(索引名)} 落为普通二级索引，
 * 索引名即表名（表必须已存在）；字段类型/设置/分片副本等在普通索引上没有对应物，
 * 只在 {@code execute()} 前一次性告警，不静默丢弃；{@code mappings} 直接拒绝。
 * {@code execute()} 返回物理读回定义（INFORMATION_SCHEMA），不会声称不存在的结构。</p>
 */
class EngineMetaSearchTest {

    private static String norm(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }

    private static H2Engine engine(String dbName) {
        H2Engine engine = (H2Engine) Engine.create("h2");
        assertNotNull(engine, "h2 引擎必须已注册");
        engine.addDataSource("default", "jdbc:h2:mem:" + dbName + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        return engine;
    }

    private static void createTable(H2Engine engine, String table) {
        // 表名与列名统一大写：与 H2 未加引号标识符的原生折叠及 H2SearchEngineImpl 的引用口径一致
        // （JdbcMetaTable 的 quote() 只加引号、不折叠，混用小写列名会在建索引时找不到列）。
        engine.meta().table().create(table)
                .column("ID", "BIGINT").primaryKey()
                .column("TITLE", "VARCHAR(100)")
                .execute();
    }

    @Test
    void createListGetDropRoundTrip() {
        H2Engine engine = engine("meta_search_crud");
        createTable(engine, "META_BOOK");

        MetaSearch search = engine.meta().search();
        assertNotNull(search, "search() 入口应可用");
        SearchIndexDef created = search.create("META_BOOK")
                .field("TITLE", "text")
                .execute();

        // 物理读回的索引名保持建表时的原样（大写引用命中的是同一索引），小写归一后比
        assertEquals("meta_book", norm(created.getName()));
        assertNotNull(created.getFields());
        assertEquals(1, created.getFields().size(), "标题列应被纳入索引");
        assertEquals("title", norm(created.getFields().get(0).getName()));

        // list/get 读回物理索引定义
        assertTrue(search.list().stream().anyMatch(d -> "meta_book".equals(norm(d.getName()))),
                "list() 必须包含刚建的索引");
        SearchIndexDef got = search.get("META_BOOK");
        assertNotNull(got, "get 必须读回索引定义");
        assertEquals(1, got.getFields().size());
        assertEquals("title", norm(got.getFields().get(0).getName()));

        // refresh（存在性校验）与 optimize（ANALYZE）在存在时为 true
        assertTrue(search.refresh("META_BOOK"), "refresh 已存在的索引应为 true");
        assertTrue(search.optimize("META_BOOK"), "optimize 已存在的索引应为 true");

        // drop 后 get 为 null、refresh 为 false
        assertTrue(search.drop("META_BOOK"), "drop 应成功");
        assertNull(search.get("META_BOOK"), "drop 后 get 应为 null");
        assertFalse(search.refresh("META_BOOK"), "drop 后 refresh 应为 false");
        assertFalse(search.optimize("META_BOOK"), "drop 后 optimize 应为 false");
        assertFalse(search.drop("META_BOOK"), "重复 drop 应为 false");
    }

    @Test
    void nonIndexedFieldIsExcludedFromPhysicalColumns() {
        H2Engine engine = engine("meta_search_fields");
        createTable(engine, "META_DOC");

        SearchIndexDef created = engine.meta().search().create("META_DOC")
                .field("TITLE", "text")
                .field("ID", "long", cfg -> cfg.index(false))
                .execute();

        assertEquals(1, created.getFields().size(), "index=false 的列不得进物理索引");
        assertEquals("title", norm(created.getFields().get(0).getName()));
    }

    @Test
    void mappingsAreRejectedExplicitly() {
        H2Engine engine = engine("meta_search_mappings");
        createTable(engine, "META_DOC2");
        assertThrows(UnsupportedOperationException.class,
                () -> engine.meta().search().create("META_DOC2").mappings(Map.of("title", Map.of("type", "text"))),
                "H2 普通索引没有映射层，mappings 必须显式拒绝");
    }

    @Test
    void createWithoutIndexedFieldFails() {
        H2Engine engine = engine("meta_search_nofield");
        createTable(engine, "META_DOC3");
        // 无字段 → 搜索引擎无列可建 → 显式失败（H2SearchEngineImpl 要求至少一列）
        assertThrows(RuntimeException.class,
                () -> engine.meta().search().create("META_DOC3").execute());
    }

    @Test
    void blankAndMissingIndexNames() {
        H2Engine engine = engine("meta_search_blank");
        assertThrows(IllegalArgumentException.class, () -> engine.meta().search().refresh(" "));
        assertFalse(engine.meta().search().drop("no_such_index"), "不存在的索引 drop 应为 false");
        assertNull(engine.meta().search().get("NO_SUCH_INDEX"), "不存在的索引 get 应为 null");
    }
}
