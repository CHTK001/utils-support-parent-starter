package com.chua.lucene.support.meta;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.meta.SearchEngine;
import com.chua.common.support.lang.datasource.meta.model.SearchFieldDef;
import com.chua.common.support.lang.datasource.meta.model.SearchIndexDef;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.lucene.support.engine.LuceneEngine;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SearchEngine} 门户测试：Lucene 实现的真实索引目录生命周期。
 *
 * <p>门户入口 = {@code ServiceProvider.of(SearchEngine.class).getNewExtension("lucene", engine)}；
 * 断言落在「建出来的索引能被列出、字段定义能读回、删掉后不复存在」，以及非法入参显式拒绝。</p>
 */
class LuceneSearchEngineTest {

    private static Path tempDir;
    private static LuceneEngine engine;
    private static SearchEngine search;
    private static LuceneSearchEngineImpl portal;

    @BeforeAll
    static void setUp() throws IOException {
        tempDir = Files.createTempDirectory("lucene-search-engine");
        engine = (LuceneEngine) Engine.create("lucene");
        assertNotNull(engine, "lucene 引擎必须已注册");
        // 文件目录形态：可验证磁盘子目录的创建与删除
        engine = new LuceneEngine(tempDir);
        search = ServiceProvider.of(SearchEngine.class).getNewExtension("lucene", engine);
        assertNotNull(search, "SPI 门户必须能按 lucene 构造搜索引擎");
        portal = (LuceneSearchEngineImpl) search;
    }

    @AfterAll
    static void tearDown() {
        if (engine != null) {
            engine.close();
        }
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
    void spiRegistersLucene() {
        assertTrue(ServiceProvider.of(SearchEngine.class).getExtensions().contains("LUCENE"),
                "注册表必须含 LUCENE");
        assertEquals("lucene", search.type());
    }

    @Test
    void createListGetDeleteRoundTrip() {
        SearchFieldDef title = new SearchFieldDef();
        title.setName("title");
        title.setType("text");
        SearchFieldDef price = new SearchFieldDef();
        price.setName("price");
        price.setType("double");
        SearchIndexDef def = new SearchIndexDef();
        def.setName("product");
        def.setFields(List.of(title, price));

        assertTrue(search.createIndex(def));
        assertTrue(portal.indexExists("product"), "建完后索引必须存在");
        assertTrue(search.listIndexes().contains("product"), "listIndexes 必须列出该索引");
        assertTrue(Files.isDirectory(tempDir.resolve("product")), "文件形态必须真正建出目录");

        SearchIndexDef readBack = search.getIndex("product");
        assertNotNull(readBack);
        assertEquals("product", readBack.getName());
        List<String> fields = readBack.getFields().stream().map(SearchFieldDef::getName).toList();
        assertEquals(List.of("title", "price"), fields, "字段必须先按声明顺序回读");
        assertEquals("double", readBack.getFields().get(1).getType(), "声明类型必须精确保留");

        assertTrue(search.deleteIndex("product"), "删除已有索引必须返回 true");
        assertFalse(portal.indexExists("product"), "删除后索引必须不存在");
        assertFalse(listIndexesContains("product"), "删除后 listIndexes 不得再列出");
        assertFalse(Files.exists(tempDir.resolve("product")), "文件形态必须物理删除目录");
        assertNull(search.getIndex("product"), "删除后读定义必须为空");
        assertFalse(search.deleteIndex("product"), "重复删除必须返回 false");
    }

    @Test
    void invalidArgumentsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> search.createIndex(null));
        SearchIndexDef blankName = new SearchIndexDef();
        blankName.setName(" ");
        assertThrows(IllegalArgumentException.class, () -> search.createIndex(blankName));
        SearchIndexDef badName = new SearchIndexDef();
        badName.setName("bad/name");
        assertThrows(IllegalArgumentException.class, () -> search.createIndex(badName));
        SearchFieldDef a1 = new SearchFieldDef();
        a1.setName("a");
        SearchFieldDef a2 = new SearchFieldDef();
        a2.setName("a");
        SearchIndexDef dup = new SearchIndexDef();
        dup.setName("dup");
        dup.setFields(List.of(a1, a2));
        assertThrows(IllegalArgumentException.class, () -> search.createIndex(dup));
        assertThrows(IllegalArgumentException.class, () -> search.getIndex(null));
        assertThrows(IllegalArgumentException.class, () -> search.deleteIndex(" "));
    }

    @Test
    void emptyIndexIsCreatable() {
        SearchIndexDef empty = new SearchIndexDef();
        empty.setName("empty-idx");
        assertTrue(search.createIndex(empty), "不声明字段的空索引必须可创建");
        assertTrue(portal.indexExists("empty-idx"));
        SearchIndexDef readBack = search.getIndex("empty-idx");
        assertNotNull(readBack);
        assertTrue(readBack.getFields() == null || readBack.getFields().isEmpty(),
                "空索引不应凭空造出字段");
        assertTrue(search.deleteIndex("empty-idx"));
    }

    private static boolean listIndexesContains(String name) {
        return search.listIndexes().contains(name);
    }
}
