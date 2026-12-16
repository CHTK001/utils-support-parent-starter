package com.chua.sonnetdb.support.engine;

import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.page.Page;
import com.chua.sonnetdb.support.FakeSonnetdb;
import com.chua.sonnetdb.support.client.SonnetdbSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SonnetdbEngine} 门户测试：真实 HTTP 链路 + 本地 {@link FakeSonnetdb} 桩，
 * 只替换外部数据库本身；真实 SonnetDB 服务端行为属未实测。
 *
 * @author CH
 * @since 4.0.0.51
 */
class SonnetdbEngineTest {

    /**
     * 本地桩
     */
    private FakeSonnetdb server;

    /**
     * 起桩。
     *
     * @throws IOException 端口绑定失败
     */
    @BeforeEach
    void setUp() throws IOException {
        server = new FakeSonnetdb();
    }

    /**
     * 释放桩。
     */
    @AfterEach
    void tearDown() {
        server.close();
    }

    /**
     * 构造以桩为后端的引擎（地址带库路径）。
     *
     * @return 引擎
     */
    private SonnetdbEngine engine() {
        return new SonnetdbEngine(SonnetdbSettings.of(server.baseUrl() + "/metrics"));
    }

    @Test
    void spiIndexResolvesEngine() {
        Engine engine = Engine.create("sonnetdb");

        assertNotNull(engine);
        assertTrue(engine instanceof SonnetdbEngine);
        engine.close();
    }

    @Test
    void queryMapsRowsToEntity() {
        server.onSql(sql -> FakeSonnetdb.Reply.ndjson(FakeSonnetdb.select(
                List.of("id", "item_name"),
                List.of(FakeSonnetdb.row(1, "pump"), FakeSonnetdb.row(2, null)))));
        SonnetdbEngine engine = engine();

        List<Item> items = engine.query(Item.class).list();

        assertEquals(2, items.size());
        assertEquals(1L, items.get(0).getId());
        assertEquals("pump", items.get(0).getItemName());
        assertNull(items.get(1).getItemName());
        assertEquals("SELECT * FROM item", server.statements().get(0));
        engine.close();
    }

    @Test
    void wherePlaceholderIsInlinedAsLiteral() {
        server.onSql(sql -> FakeSonnetdb.Reply.ndjson(FakeSonnetdb.select(List.of("id"), List.of())));
        SonnetdbEngine engine = engine();

        engine.query(Item.class).eq(Item::getId, 7).list();

        assertEquals("SELECT * FROM item WHERE id = 7", server.statements().get(0));
        engine.close();
    }

    @Test
    void pageUsesCountAndLimitOffset() {
        server.onSql(sql -> sql.startsWith("SELECT COUNT(*) AS total")
                ? FakeSonnetdb.Reply.ndjson(FakeSonnetdb.select(List.of("total"),
                List.of(FakeSonnetdb.row(9))))
                : FakeSonnetdb.Reply.ndjson(FakeSonnetdb.select(List.of("id", "item_name"),
                List.of(FakeSonnetdb.row(3, "valve")))));
        SonnetdbEngine engine = engine();

        Page<Item> page = engine.query(Item.class).page(2, 10);

        assertEquals(9L, page.getTotal());
        assertEquals(2, page.getPageNum());
        assertEquals(1, page.getRecords().size());
        assertEquals("SELECT COUNT(*) AS total FROM item", server.statements().get(0));
        assertEquals("SELECT * FROM item LIMIT 10 OFFSET 10", server.statements().get(1));
        engine.close();
    }

    @Test
    void countPushesSelectCount() {
        server.onSql(sql -> FakeSonnetdb.Reply.ndjson(FakeSonnetdb.select(List.of("total"),
                List.of(FakeSonnetdb.row(5)))));
        SonnetdbEngine engine = engine();

        assertEquals(5L, engine.query(Item.class).count());
        assertEquals("SELECT COUNT(*) AS total FROM item", server.statements().get(0));
        engine.close();
    }

    @Test
    void storeWritesRealInsert() {
        server.onSql(sql -> FakeSonnetdb.Reply.ndjson(FakeSonnetdb.affected(1)));
        SonnetdbEngine engine = engine();

        engine.store("items", List.of(new Item(1L, "pump"), new Item(2L, null)));

        assertEquals("INSERT INTO items (id, item_name) VALUES (1, 'pump'), (2, NULL)",
                server.statements().get(0));
        engine.close();
    }

    @Test
    void updateWritesSetAndWhere() {
        server.onSql(sql -> FakeSonnetdb.Reply.ndjson(FakeSonnetdb.affected(1)));
        SonnetdbEngine engine = engine();

        int affected = engine.update(Item.class).set(Item::getItemName, "seal").eq(Item::getId, 3L).update();

        assertEquals(1, affected);
        assertEquals("UPDATE item SET item_name = 'seal' WHERE id = 3", server.statements().get(0));
        engine.close();
    }

    @Test
    void deleteWritesWhereClause() {
        server.onSql(sql -> FakeSonnetdb.Reply.ndjson(FakeSonnetdb.affected(1)));
        SonnetdbEngine engine = engine();

        assertEquals(1, engine.delete(Item.class).eq(Item::getId, 3L).remove());
        assertEquals("DELETE FROM item WHERE id = 3", server.statements().get(0));
        engine.close();
    }

    @Test
    void sqlExecutorUsesSameWire() {
        server.onSql(sql -> sql.startsWith("SELECT")
                ? FakeSonnetdb.Reply.ndjson(FakeSonnetdb.select(List.of("v"), List.of(FakeSonnetdb.row(1))))
                : FakeSonnetdb.Reply.ndjson(FakeSonnetdb.affected(2)));
        SonnetdbEngine engine = engine();

        assertEquals(1, engine.querySql("SELECT 1 AS v").size());
        assertEquals(2, engine.executeSql("INSERT INTO t (v) VALUES (1), (2)"));

        assertEquals("SELECT 1 AS v", server.statements().get(0));
        assertEquals("INSERT INTO t (v) VALUES (1), (2)", server.statements().get(1));
        engine.close();
    }

    @Test
    void dataSourceUrlCarriesDatabaseAndToken() {
        SonnetdbEngine engine = new SonnetdbEngine();
        engine.addDataSource("default", new TestDataSource(server.baseUrl() + "/metrics?token=abc"));
        server.onSql(sql -> FakeSonnetdb.Reply.ndjson(FakeSonnetdb.affected(1)));

        engine.store("items", List.of(new Item(1L, "pump")));

        assertEquals("/v1/db/metrics/sql", server.paths().get(0));
        assertEquals("Bearer abc", server.authHeaders().get(0));
        engine.close();
    }

    @Test
    void unavailableEngineDeclaresNoSql() {
        SonnetdbEngine engine = new SonnetdbEngine();

        assertNull(engine.getExecutor());
        assertFalse(engine.supportsSql());
        assertThrows(UnsupportedOperationException.class, () -> engine.querySql("SELECT 1"));
        engine.close();
    }

    @Test
    void closedEngineReleasesClient() {
        SonnetdbEngine engine = engine();
        assertTrue(engine.isAvailable());

        engine.close();

        assertFalse(engine.isAvailable());
        assertNull(engine.getExecutor());
    }

    @Test
    void pingReflectsHealthEndpoint() {
        SonnetdbEngine engine = engine();

        assertTrue(engine.ping());
        server.healthStatus(503);
        assertFalse(engine.ping());
        engine.close();
    }

    /**
     * 被测实体：表名 {@code item}，列名 {@code id} / {@code item_name}。
     */
    public static class Item {

        /**
         * 主键
         */
        private Long id;

        /**
         * 名称
         */
        private String itemName;

        /**
         * 无参构造（映射与实例化需要）
         */
        public Item() {
        }

        /**
         * 构造实体。
         *
         * @param id       主键
         * @param itemName 名称
         */
        public Item(Long id, String itemName) {
            this.id = id;
            this.itemName = itemName;
        }

        /**
         * 主键。
         *
         * @return 主键
         */
        public Long getId() {
            return id;
        }

        /**
         * 设置主键。
         *
         * @param id 主键
         */
        public void setId(Long id) {
            this.id = id;
        }

        /**
         * 名称。
         *
         * @return 名称
         */
        public String getItemName() {
            return itemName;
        }

        /**
         * 设置名称。
         *
         * @param itemName 名称
         */
        public void setItemName(String itemName) {
            this.itemName = itemName;
        }
    }

    /**
     * 只承载地址字符串的测试数据源。
     */
    private static final class TestDataSource implements EngineDataSource<String> {

        /**
         * 地址
         */
        private final String url;

        /**
         * 构造。
         *
         * @param url 地址
         */
        private TestDataSource(String url) {
            this.url = url;
        }

        @Override
        public String name() {
            return "default";
        }

        @Override
        public String getSource() {
            return url;
        }

        @Override
        public EngineDataSource<String> setSource(Object source) {
            throw new UnsupportedOperationException("测试数据源不支持运行期替换");
        }

        @Override
        public Dialect getDialect() {
            return null;
        }

        @Override
        public EngineDataSource<String> setDialect(Dialect dialect) {
            return this;
        }

        @Override
        public String url() {
            return url;
        }

        @Override
        public String username() {
            return null;
        }

        @Override
        public String password() {
            return null;
        }
    }
}
