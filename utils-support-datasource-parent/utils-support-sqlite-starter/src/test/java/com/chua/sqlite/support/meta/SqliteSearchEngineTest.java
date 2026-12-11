package com.chua.sqlite.support.meta;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.meta.SearchEngine;
import com.chua.common.support.lang.datasource.meta.model.SearchFieldDef;
import com.chua.common.support.lang.datasource.meta.model.SearchIndexDef;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.sqlite.support.engine.SqliteEngine;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SearchEngine} 门户测试：SQLite FTS5 实现的真实全文索引生命周期。
 *
 * <p>门户入口 = {@code ServiceProvider.of(SearchEngine.class).getNewExtension("sqlite", engine)}；
 * 断言落在「建出来的 FTS5 表能被列出来、定义能被读回、删掉后不复存在」，
 * 以及非法入参必须被显式拒绝。</p>
 */
class SqliteSearchEngineTest {

    /**
     * 临时库目录与引擎。
     */
    private static Path tempDir;
    private static SqliteEngine engine;
    private static SearchEngine search;

    @BeforeAll
    static void setUp() throws IOException {
        tempDir = Files.createTempDirectory("sqlite-search-engine");
        engine = (SqliteEngine) Engine.create("sqlite");
        assertNotNull(engine, "sqlite 引擎必须已注册");
        engine.addDataSource("default", tempDir.resolve("search.db").toString());
        search = ServiceProvider.of(SearchEngine.class).getNewExtension("sqlite", engine);
        assertNotNull(search, "SPI 门户必须能按 sqlite 构造搜索引擎");
    }

    @AfterAll
    static void tearDown() {
        if (tempDir != null) {
            try (var paths = Files.walk(tempDir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                        // 临时目录清理失败不影响用例结论
                    }
                });
            } catch (IOException ignored) {
                // 同上
            }
        }
    }

    @Test
    void spiDiscoveryExposesSqliteSearchEngine() {
        ServiceProvider<SearchEngine> provider = ServiceProvider.of(SearchEngine.class);
        assertTrue(provider.getExtensions().contains("SQLITE"),
                "SPI 必须暴露 SQLITE 扩展名，实际 " + provider.getExtensions());
        assertEquals(SqliteSearchEngineImpl.class, search.getClass());
        assertEquals("sqlite", search.type());
        assertNotNull(search.getClient(), "getClient 必须给出底层数据源");
    }

    @Test
    void ftsIndexLifecycleRoundTrip() {
        SearchIndexDef def = new SearchIndexDef();
        def.setName("se_book");
        SearchFieldDef field = new SearchFieldDef();
        field.setName("title");
        def.setFields(List.of(field));

        assertTrue(search.createIndex(def), "FTS5 索引必须创建成功");
        assertTrue(search.listIndexes().contains("se_book"),
                "新建的索引必须出现在列表里，实际 " + search.listIndexes());

        SearchIndexDef got = search.getIndex("se_book");
        assertNotNull(got, "索引定义必须能读回");
        assertNotNull(got.getFields());
        assertEquals(1, got.getFields().size(), "定义必须回带一个字段");
        assertEquals("title", got.getFields().get(0).getName());

        assertTrue(search.deleteIndex("se_book"), "索引必须删除成功");
        assertNull(search.getIndex("se_book"), "删除后 getIndex 必须返回 null");
    }

    @Test
    void blankIndexNamesAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> search.createIndex(null), "null 索引定义必须被拒绝");
        SearchIndexDef blank = new SearchIndexDef();
        blank.setName(" ");
        assertThrows(IllegalArgumentException.class,
                () -> search.createIndex(blank), "空白索引名必须被拒绝");
        assertThrows(IllegalArgumentException.class,
                () -> search.deleteIndex(" "), "空白索引名删除必须被拒绝");
    }

    @Test
    void emptyFieldsAreRejected() {
        SearchIndexDef def = new SearchIndexDef();
        def.setName("se_empty");
        // FTS5 至少需要一列，空字段定义必须显式失败而不是建出一张空表
        assertThrows(IllegalArgumentException.class,
                () -> search.createIndex(def), "空字段定义必须被拒绝");
    }
}
