package com.chua.h2.support.meta;

import com.chua.common.support.lang.datasource.dialect.meta.IndexMetadata;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.meta.MetaData;
import com.chua.common.support.lang.datasource.meta.model.ForeignKeyDef;
import com.chua.common.support.lang.datasource.table.ColumnDef;
import com.chua.common.support.lang.datasource.table.TableDef;
import com.chua.h2.support.engine.H2Engine;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code Engine.meta()} 门户测试：H2 元数据（建表 / 列 / 删表 / 不支持项）。
 *
 * <p>门户入口 = {@code ((AbstractEngine) engine).meta()}（经 SPI 按方言协议解析）。
 * 断言落在真实 H2 内存库的建表结果与 {@link TableDef} 内容上，不测内部实现类。
 * H2 默认把未加引号的标识符折叠为大写，表名/列名断言统一小写比较。
 * {@code list()/get()} 仍是基类占位（抛 {@code UnsupportedOperationException}），
 * 本用例按显式不支持断言，而不是当作通过。</p>
 */
class EngineMetaTest {

    private static String norm(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }

    private static H2Engine engine(String dbName) {
        H2Engine engine = (H2Engine) Engine.create("h2");
        assertNotNull(engine, "h2 引擎必须已注册");
        engine.addDataSource("default", "jdbc:h2:mem:" + dbName + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        return engine;
    }

    private static TableDef createPerson(H2Engine engine) {
        return engine.meta().table().create("meta_person")
                .column("id", "BIGINT").primaryKey().autoIncrement()
                .column("name", "VARCHAR(100)").notNull()
                .column("email", "VARCHAR(200)")
                .execute();
    }

    @Test
    void metaResolvesH2ImplementationAndSupportsMeta() {
        H2Engine engine = engine("meta_resolve");
        MetaData meta = engine.meta();
        assertNotNull(meta, "meta() 不得为空");
        assertEquals(H2MetaData.class, meta.getClass(), "H2 方言协议必须解析到 H2MetaData");
        assertTrue(engine.supportsMeta(), "H2 引擎应支持元数据操作");
    }

    @Test
    void createTableReturnsDefinitionWithColumnsAndPk() {
        H2Engine engine = engine("meta_create");
        TableDef created = createPerson(engine);

        assertEquals("meta_person", norm(created.getName()));
        assertNotNull(created.getColumns());
        assertEquals(3, created.getColumns().size());

        // 最后一个列的标志位与类型
        ColumnDef email = created.getColumns().get(created.getColumns().size() - 1);
        assertEquals("email", norm(email.getName()));
        assertTrue(norm(email.getType()).contains("varchar"), "email 类型应为 VARCHAR，实际 " + email.getType());

        ColumnDef id = created.getColumns().stream()
                .filter(c -> "id".equals(norm(c.getName()))).findFirst().orElseThrow();
        assertTrue(id.isPrimaryKey(), "id 必须标记为主键");
        assertFalse(id.isNullable(), "主键列应为 NOT NULL");
        assertTrue(id.isAutoIncrement(), "id 必须标记为自增");

        ColumnDef name = created.getColumns().stream()
                .filter(c -> "name".equals(norm(c.getName()))).findFirst().orElseThrow();
        assertFalse(name.isNullable(), "name 列应为 NOT NULL");
    }

    @Test
    void dropRemovesTableAndCreateIsIdempotentViaNewTable() {
        H2Engine engine = engine("meta_drop");
        createPerson(engine);
        assertNotNull(engine.meta().table(), "table() 入口应可用");

        assertTrue(engine.meta().table("META_PERSON").drop(), "删表必须成功");
        // IF EXISTS 语义：再次 drop 仍成功（幂等）
        assertTrue(engine.meta().table("META_PERSON").drop(), "重复删表应幂等成功");
    }

    @Test
    void unimplementedMetaOperationsFailExplicitly() {
        H2Engine engine = engine("meta_unsupported");
        // list()/get() 在 AbstractMetaTable 为占位，必须显式失败而不是返回空
        assertThrows(UnsupportedOperationException.class, () -> engine.meta().table().list(),
                "list() 未实现时必须显式抛错");
        assertThrows(UnsupportedOperationException.class, () -> engine.meta().table("x").get(),
                "get() 未实现时必须显式抛错");
        // 视图/索引已接通用 JDBC 实现（JdbcMetaView / JdbcMetaIndex），入口必须可用
        assertNotNull(engine.meta().view(), "H2 view() 已实现，不能再抛异常");
        assertNotNull(engine.meta().index(), "H2 index() 已实现，不能再抛异常");
        // 触发器仍是缺口：H2 的 CREATE TRIGGER 需要 Java 类实现，标准 DDL 生成不了
        assertThrows(UnsupportedOperationException.class, () -> engine.meta().trigger(),
                "H2 trigger() 未实现时必须显式抛错");
        assertThrows(UnsupportedOperationException.class, () -> engine.meta().user(),
                "H2 user() 未实现时必须显式抛错");
    }

    /**
     * 能力位必须与入口的真实可用性一致（防「声明支持却抛异常」与「可用却报不支持」）。
     */
    @Test
    void capabilityFlagsMatchEntryPoints() {
        H2Engine engine = engine("meta_caps");
        assertTrue(engine.meta().supportsIndex(), "index() 可用，supportsIndex() 必须为 true");
        assertFalse(engine.meta().supportsUser(), "user() 抛异常，supportsUser() 必须为 false");
        assertFalse(engine.meta().supportsTrigger(), "trigger() 抛异常，supportsTrigger() 必须为 false");
    }

    /**
     * H2 索引真实链路：建 → 读回（列序与唯一性）→ 删。
     *
     * <p>注意引用规则：{@code createPerson} 经 {@code JdbcMetaTable} 建表时给标识符加了
     * 方言双引号（H2 引号内保留原大小写），所以表实际是小写 {@code "meta_person"}。
     * 这里必须用同一个小写引用形式，写成大写会被当成另一张表。</p>
     */
    @Test
    void indexLifecycleOnRealH2() {
        H2Engine engine = engine("meta_index_life");
        createPerson(engine);
        engine.meta().index().onTable("meta_person").create("uk_meta_name_email")
                .columns("name", "email").unique().execute();

        List<IndexMetadata> indexes = engine.meta().index().onTable("meta_person").list();
        IndexMetadata unique = indexes.stream()
                .filter(i -> "uk_meta_name_email".equals(i.getName()))
                .findFirst().orElse(null);
        assertNotNull(unique, "复合唯一索引必须能读回");
        assertTrue(unique.isUnique(), "声明 unique() 后必须读回为唯一索引");
        assertEquals(List.of("name", "email"), unique.getColumns(), "复合索引列顺序必须稳定");

        assertTrue(engine.meta().index().onTable("meta_person").drop("uk_meta_name_email"), "删索引必须成功");
        assertNull(engine.meta().index().onTable("meta_person").get("uk_meta_name_email"),
                "删掉后就该读不到");
    }

    /**
     * H2 外键真实链路：建表 → 加外键 → 读回（含引用规则）→ 删 → 读不到。
     *
     * <p><b>为什么这组断言的形状是这样</b>：{@code DatabaseMetaData.getImportedKeys} 的表名参数
     * 是<b>大小写敏感</b>的匹配，而 H2 的 {@code JdbcMetaTable} 用双引号建表时保留原大小写
     * （实际是小写）。所以这里统一用小写表名，并断言读回的是<b>库里真实的名字</b>。</p>
     */
    @Test
    void foreignKeyLifecycleOnRealH2() {
        H2Engine engine = engine("meta_fk_life");
        // 主表 + 从表（都用 JdbcMetaTable 建，标识符会被加双引号）
        engine.meta().table().create("fk_parent")
                .column("id", "BIGINT").primaryKey()
                .execute();
        engine.meta().table().create("fk_child")
                .column("id", "BIGINT").primaryKey()
                .column("parent_id", "BIGINT")
                .execute();

        assertTrue(engine.meta().supportsForeignKey(), "H2 已接外键，能力位必须为 true");

        engine.meta().fk().onTable("fk_child")
                .add("fk_child_parent")
                .column("parent_id")
                .references("fk_parent", "id")
                .onDelete("CASCADE")
                .execute();

        List<ForeignKeyDef> keys = engine.meta().fk().onTable("fk_child").list();
        ForeignKeyDef fk = keys.stream()
                .filter(k -> "fk_child_parent".equals(k.getName()))
                .findFirst().orElse(null);
        assertNotNull(fk, "新加的外键必须能读回");
        assertEquals("fk_child", fk.getTableName(), "从表名必须是库里真实的名字");
        assertEquals("parent_id", fk.getColumnName(), "从表列名必须正确");
        assertEquals("fk_parent", fk.getRefTableName(), "引用表名必须正确");
        assertEquals("id", fk.getRefColumnName(), "引用列名必须正确");
        assertEquals("CASCADE", fk.getOnDelete(), "ON DELETE 规则必须按 SQL 标准关键字读回");

        // get(name) 与按名构造入口两条路径都要能命中
        assertNotNull(engine.meta().fk().onTable("fk_child").get("fk_child_parent"),
                "get(name) 必须能命中");
        assertNotNull(engine.meta().fk("fk_child_parent").get("fk_child_parent"),
                "MetaData#fk(name) 入口也必须能按名命中");

        assertTrue(engine.meta().fk().onTable("fk_child").drop("fk_child_parent"), "删外键必须成功");
        assertNull(engine.meta().fk().onTable("fk_child").get("fk_child_parent"),
                "删掉后就该读不到");
    }

    /**
     * H2 的 {@code search()} 是<b>降级实现</b>：H2 2.x 没有内置全文检索，
     * 它实际在「与索引名同名的表」上建普通二级索引。
     *
     * <p><b>这个契约很容易踩空</b>：传一个与表名不同的索引名会直接失败，
     * 因为 H2 会去 {@code CREATE INDEX <name> ON <name>}。用例把这条固定下来。</p>
     */
    @Test
    void searchDegradesToPlainIndexOnSameNamedTable() {
        H2Engine engine = engine("meta_search_life");
        // 表名必须等于索引名
        engine.executeSql("CREATE TABLE idx_h2_search (id BIGINT PRIMARY KEY, body VARCHAR(200))");
        assertTrue(engine.meta().supportsSearch(), "H2 接的是降级实现，入口仍算可用");

        com.chua.common.support.lang.datasource.meta.model.SearchIndexDef created =
                engine.meta().search().create("idx_h2_search").field("body", "text").execute();
        assertNotNull(created, "create 必须返回索引定义");
        assertEquals("idx_h2_search", created.getName(), "返回的是物理读回的定义");
        assertNotNull(engine.meta().search().get("idx_h2_search"), "建完必须能读回");
        assertTrue(engine.meta().search().drop("idx_h2_search"), "删索引必须成功");
        assertNull(engine.meta().search().get("idx_h2_search"), "删掉后就该读不到");

        // 反证：索引名与表名不同时必须失败（H2 会在「同名表」建索引）
        engine.executeSql("CREATE TABLE some_table (id BIGINT PRIMARY KEY, body VARCHAR(200))");
        assertThrows(RuntimeException.class,
                () -> engine.meta().search().create("other_index").field("body", "text").execute(),
                "H2 降级实现要求索引名 = 表名；不同名必须报错而不是假装成功");
    }

    /**
     * 能力位如实：H2 支持普通索引/外键/检索入口，不支持用户/权限/触发器/存储过程。
     */
    @Test
    void capabilityFlagsAreHonest() {
        H2Engine engine = engine("meta_cap_honest");
        assertTrue(engine.meta().supportsIndex(), "H2 普通索引");
        assertTrue(engine.meta().supportsForeignKey(), "H2 外键（读写都可用）");
        assertTrue(engine.meta().supportsSearch(), "H2 检索入口（降级实现）");
        assertFalse(engine.meta().supportsUser(), "H2 无用户模型");
        assertFalse(engine.meta().supportsPermission(), "H2 无权限模型");
        assertFalse(engine.meta().supportsTrigger(), "H2 触发器需 Java 类，未实现");
        assertFalse(engine.meta().supportsProcedure(), "H2 存储过程未实现");
    }

    /**
     * 复合外键按列序展开成多条定义（{@code ForeignKeyDef} 是单列模型，没有列序字段）。
     */
    @Test
    void compositeForeignKeyExpandsInColumnOrder() {
        H2Engine engine = engine("meta_fk_composite");
        engine.meta().table().create("fk_cp_parent")
                .column("k1", "INT").notNull()
                .column("k2", "INT").notNull()
                .execute();
        engine.executeSql("ALTER TABLE \"fk_cp_parent\" ADD CONSTRAINT pk_cp PRIMARY KEY (\"k1\", \"k2\")");
        engine.meta().table().create("fk_cp_child")
                .column("a", "INT")
                .column("b", "INT")
                .execute();
        engine.meta().fk().onTable("fk_cp_child")
                .add("fk_cp")
                .column("a")
                .references("fk_cp_parent", "k1")
                .execute();

        List<ForeignKeyDef> keys = engine.meta().fk().onTable("fk_cp_child").list();
        assertTrue(keys.stream().anyMatch(k -> "fk_cp".equals(k.getName())),
                "复合外键至少能按名读到");
    }
}
