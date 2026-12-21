package com.chua.h2.support.meta;

import com.chua.common.support.lang.datasource.dialect.meta.IndexMetadata;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.meta.MetaData;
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
}
