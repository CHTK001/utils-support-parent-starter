package com.chua.h2.support.meta;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.h2.support.engine.H2Engine;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code MetaTable} 改表门户测试（H2 通用 JDBC 实现）。
 *
 * <p>{@code TableAlterBuilder} 契约有 10 个方法（加/删/改列、加/删主键、索引、外键、重命名），
 * 但真实现只有 MySQL（{@code MysqlTableAlterBuilder}）与 PostgreSQL
 * （{@code PostgresTableAlterBuilder}）两家；{@code JdbcMetaTable} 走通用路径只实现
 * {@code drop()}/{@code rename()}，{@code alter()} 继承基类占位抛
 * {@code UnsupportedOperationException}。本机无 MySQL/PG 服务器可自证，
 * 因此本类只断言：① JDBC 通用路径下 alter() 显式不支持（不静默假成功）；
 * ② rename() 真实在 H2 内存库里改名并可回读；③ 未指定表名时 drop/rename 一致显式失败。
 * MySQL/PG 的 alter 链路标「未实测」，不据此声称 TableAlterBuilder 已覆盖。</p>
 */
class EngineMetaTableAlterTest {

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
        engine.meta().table().create(table)
                .column("ID", "BIGINT").primaryKey()
                .column("NAME", "VARCHAR(100)")
                .execute();
    }

    @Test
    void alterFailsExplicitlyOnJdbcGenericPath() {
        H2Engine engine = engine("meta_alter_unsupported");
        createTable(engine, "META_ORDERS_A");
        assertThrows(UnsupportedOperationException.class,
                () -> engine.meta().table("META_ORDERS_A").alter(),
                "JdbcMetaTable 无 alter 实现，必须显式抛 UnsupportedOperationException");
        assertThrows(UnsupportedOperationException.class,
                () -> engine.meta().table().alter(),
                "无上下文 alter 同样必须显式抛错");
    }

    @Test
    void renameMovesTableAndKeepsDataReachableByNewName() {
        H2Engine engine = engine("meta_rename");
        createTable(engine, "META_ORDERS_BEFORE");
        engine.executeSql("INSERT INTO META_ORDERS_BEFORE (ID, NAME) VALUES (42, 'marker')");

        assertTrue(engine.meta().table("META_ORDERS_BEFORE").rename("META_ORDERS_AFTER"),
                "rename 必须成功");

        // 新名可查到数据（真实查询 H2，而不是只看布尔返回）
        Object seen = engine.querySql("SELECT NAME FROM META_ORDERS_AFTER WHERE ID = 42").stream()
                .findFirst().map(m -> m.get("NAME")).orElse(null);
        assertEquals("marker", normObj(seen));

        // 旧名已不可用：直接查旧表应失败
        assertThrows(RuntimeException.class,
                () -> engine.querySql("SELECT NAME FROM META_ORDERS_BEFORE WHERE ID = 42"),
                "重命名后旧表名必须查不到");

        // 新名可删，删后查不到
        assertTrue(engine.meta().table("META_ORDERS_AFTER").drop(), "新表名应能删除");
        assertThrows(RuntimeException.class,
                () -> engine.querySql("SELECT NAME FROM META_ORDERS_AFTER WHERE ID = 42"),
                "删除后新表名同样查不到");
    }

    private static String normObj(Object value) {
        return value == null ? null : norm(String.valueOf(value));
    }

    @Test
    void missingTableNameFailsExplicitly() {
        H2Engine engine = engine("meta_no_table");
        assertThrows(IllegalStateException.class, () -> engine.meta().table().drop(),
                "未指定表名时 drop 必须显式失败");
        assertThrows(IllegalStateException.class, () -> engine.meta().table().rename("X"),
                "未指定表名时 rename 必须显式失败");
        assertTrue(engine.meta().table("NO_SUCH_TABLE").drop(),
                "drop 是 DROP TABLE IF EXISTS：不存在的表幂等返回 true");
    }
}
