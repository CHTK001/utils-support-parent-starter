package com.chua.sqlite.support.meta;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.meta.model.ForeignKeyDef;
import com.chua.common.support.lang.datasource.meta.model.SearchIndexDef;
import com.chua.sqlite.support.engine.SqliteEngine;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SQLite 元数据门户测试：外键读 + FTS5 全文索引。
 *
 * <p><b>只用真实 SQLite 文件库</b>，不 mock——这两条能力的行为都依赖真实引擎
 * （外键靠 {@code getImportedKeys}，全文检索靠 FTS5 虚表）。</p>
 *
 * <p><b>这组用例锁住的两个非显然结论</b>：</p>
 * <ul>
 *   <li>SQLite <b>只能</b>在建表时内联声明外键，{@code ALTER TABLE ADD/DROP CONSTRAINT}
 *       都不支持；实现必须在发语句前拒绝，而不是让驱动回一条语法错误。</li>
 *   <li>SQLite 的 {@code search()} 是<b>真 FTS5 全文索引</b>（不是普通索引的代称）；
 *       建/读/删都要真跑。</li>
 * </ul>
 */
class SqliteMetaPortalTest {

    /**
     * 建一个临时文件库引擎。
     *
     * @param name 文件名前缀
     * @return 引擎（调用方负责 close 并删文件）
     */
    private static SqliteEngine engine(String name) {
        // 用 getNewExtension 而不是 Engine.create：后者返回 SPI 缓存的共享单例，
        // 前一个用例 close() 之后，后续用例会拿到已关闭的实例。
        Engine created = com.chua.common.support.spi.ServiceProvider.of(Engine.class)
                .getNewExtension("sqlite");
        assertNotNull(created, "sqlite 引擎必须已注册");
        SqliteEngine engine = (SqliteEngine) created;
        File file = new File("D:/ch/project/temp/" + name + ".db");
        file.delete();
        engine.addDataSource("default", file.getAbsolutePath());
        return engine;
    }

    /**
     * 清理文件库。
     *
     * @param engine 引擎
     * @param name   文件名前缀
     */
    private static void cleanup(SqliteEngine engine, String name) {
        try {
            engine.close();
        } catch (RuntimeException ignored) {
            // 关闭失败不影响断言结论
        }
        new File("D:/ch/project/temp/" + name + ".db").delete();
    }

    /**
     * 外键：内联声明后能读回，增删必须显式拒绝。
     */
    @Test
    void foreignKeyIsReadableButAlterIsRejected() {
        String name = "meta_fk_portal";
        SqliteEngine engine = engine(name);
        try {
            engine.executeSql("CREATE TABLE parent (id INTEGER PRIMARY KEY)");
            engine.executeSql("CREATE TABLE child (id INTEGER PRIMARY KEY, parent_id INTEGER,"
                    + " CONSTRAINT fk_child_parent FOREIGN KEY (parent_id) REFERENCES parent(id) ON DELETE CASCADE)");

            assertTrue(engine.meta().supportsForeignKey(), "SQLite 已接外键读，能力位必须为 true");

            List<ForeignKeyDef> keys = engine.meta().fk().onTable("child").list();
            assertFalse(keys.isEmpty(), "内联声明的外键必须能读回");
            ForeignKeyDef fk = keys.get(0);
            assertEquals("fk_child_parent", fk.getName(), "约束名必须读回（SQLite 保留自定义名）");
            assertEquals("parent", fk.getRefTableName(), "引用表必须正确");
            assertEquals("id", fk.getRefColumnName(), "引用列必须正确");
            assertEquals("CASCADE", fk.getOnDelete(), "ON DELETE 规则必须翻译成 SQL 关键字");

            // 写路径：SQLite 不支持 ALTER ADD/DROP CONSTRAINT，必须显式拒绝
            assertThrows(UnsupportedOperationException.class,
                    () -> engine.meta().fk().onTable("child").add("fk_new").column("parent_id")
                            .references("parent", "id"),
                    "SQLite 不支持 ALTER ADD CONSTRAINT，必须在发语句前拒绝");
            assertThrows(UnsupportedOperationException.class,
                    () -> engine.meta().fk().onTable("child").drop("fk_child_parent"),
                    "SQLite 不支持 ALTER DROP CONSTRAINT，必须显式拒绝");
        } finally {
            cleanup(engine, name);
        }
    }

    /**
     * 全文索引：FTS5 建 → 读 → 删。
     */
    @Test
    void fts5IndexLifecycle() {
        String name = "meta_fts_portal";
        SqliteEngine engine = engine(name);
        try {
            engine.executeSql("CREATE TABLE doc (id INTEGER PRIMARY KEY, body TEXT)");
            assertTrue(engine.meta().supportsSearch(), "SQLite FTS5 已接，能力位必须为 true");

            SearchIndexDef created = engine.meta().search().create("fts_doc_body")
                    .field("body", "text").execute();
            assertNotNull(created, "建 FTS5 索引必须返回定义");
            assertEquals("fts_doc_body", created.getName());

            List<SearchIndexDef> list = engine.meta().search().list();
            assertTrue(list.stream().anyMatch(i -> "fts_doc_body".equals(i.getName())),
                    "新建的 FTS5 索引必须在列表里");
            assertNotNull(engine.meta().search().get("fts_doc_body"), "get 必须命中");

            assertTrue(engine.meta().search().drop("fts_doc_body"), "删 FTS5 索引必须成功");
            assertEquals(null, engine.meta().search().get("fts_doc_body"), "删掉后就该读不到");
        } finally {
            cleanup(engine, name);
        }
    }

    /**
     * 能力位如实：SQLite 无 user/permission/trigger/procedure。
     */
    @Test
    void unsupportedCapabilitiesStayFalse() {
        String name = "meta_caps_portal";
        SqliteEngine engine = engine(name);
        try {
            assertFalse(engine.meta().supportsUser(), "SQLite 无用户模型");
            assertFalse(engine.meta().supportsPermission(), "SQLite 无权限模型");
            assertFalse(engine.meta().supportsTrigger(), "SQLite 触发器未实现");
            assertFalse(engine.meta().supportsProcedure(), "SQLite 无存储过程");
            assertTrue(engine.meta().supportsIndex(), "普通索引支持");
            assertTrue(engine.meta().supportsForeignKey(), "外键读支持");
            assertTrue(engine.meta().supportsSearch(), "FTS5 支持");
        } finally {
            cleanup(engine, name);
        }
    }
}
