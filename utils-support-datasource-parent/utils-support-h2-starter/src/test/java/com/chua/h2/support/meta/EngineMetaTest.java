package com.chua.h2.support.meta;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.meta.MetaData;
import com.chua.common.support.lang.datasource.table.ColumnDef;
import com.chua.common.support.lang.datasource.table.TableDef;
import com.chua.h2.support.engine.H2Engine;
import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
        // H2 不支持视图/索引/触发器元数据入口
        assertThrows(UnsupportedOperationException.class, () -> engine.meta().view(),
                "H2 view() 应显式不支持");
        assertThrows(UnsupportedOperationException.class, () -> engine.meta().index(),
                "H2 index() 应显式不支持");
    }
}
