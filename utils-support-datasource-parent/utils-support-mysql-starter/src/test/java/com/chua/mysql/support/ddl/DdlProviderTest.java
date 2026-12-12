package com.chua.mysql.support.ddl;

import com.chua.common.support.lang.datasource.engine.ddl.ColumnDef;
import com.chua.common.support.lang.datasource.engine.ddl.DdlProvider;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DdlProvider} 门户测试：mysql 与 postgresql 方言渲染及默认兜底拒绝口径。
 *
 * <p>门户入口 = SPI 按名取实现（{@code mysql}/{@code postgresql}/{@code ddl-provider}）
 * 后 {@code supports/createDatabase/dropDatabase/createTable}。
 * 断言落在业务结论上：注册表、各方言 supports 互斥、MySQL 建库 utf8mb4/反引号、
 * 建表含列与主键与注释、PG 建库的 DO 幂等块、默认兜底实现显式不支持、空列拒绝。</p>
 *
 * <p>注：SPI 键 {@code ddl-provider} 的无参取受 SPI 排序影响（可能返回任一方言实现），
 * 因此默认兜底口径用 {@code new DefaultDdlProvider()} 类级断言，SPI 层只断言可取到实现。</p>
 */
class DdlProviderTest {

    private static List<ColumnDef> usersColumns() {
        return List.of(
                new ColumnDef().setName("id").setType("BIGINT").setPrimaryKey(true).setAutoIncrement(true).setNullable(false),
                new ColumnDef().setName("name").setType("VARCHAR(64)").setNullable(true).setComment("nick"));
    }

    @Test
    void mysqlAndPostgresqlAreRegistered() {
        Set<String> names = ServiceProvider.of(DdlProvider.class).getExtensions();
        assertTrue(names.contains("MYSQL"), "注册表必须含 MYSQL，实际 " + names);
        assertTrue(names.contains("POSTGRESQL"), "注册表必须含 POSTGRESQL，实际 " + names);
        assertNotNull(ServiceProvider.of(DdlProvider.class).getExtension("ddl-provider"),
                "兜底键 ddl-provider 必须可 SPI 取到实现");
        assertNull(ServiceProvider.of(DdlProvider.class).getExtension("no-such-ddl"),
                "未知实现必须返回 null");
    }

    @Test
    void dialectSupportIsMutuallyExclusive() {
        DdlProvider mysql = ServiceProvider.of(DdlProvider.class).getExtension("mysql");
        DdlProvider postgresql = ServiceProvider.of(DdlProvider.class).getExtension("postgresql");
        assertTrue(mysql.supports("mysql"));
        assertTrue(mysql.supports("mariadb"));
        assertFalse(mysql.supports("postgresql"));
        assertFalse(mysql.supports(null));
        assertTrue(postgresql.supports("postgresql"));
        assertFalse(postgresql.supports("mysql"));
        assertFalse(postgresql.supports(null));
    }

    @Test
    void mysqlRendersDatabaseAndTable() {
        DdlProvider mysql = ServiceProvider.of(DdlProvider.class).getExtension("mysql");
        String database = mysql.createDatabase("appdb");
        assertTrue(database.contains("CREATE DATABASE IF NOT EXISTS `appdb`"), "MySQL 建库必须含反引号库名，实际 " + database);
        assertTrue(database.contains("utf8mb4"), "MySQL 建库必须指定 utf8mb4，实际 " + database);
        assertTrue(mysql.dropDatabase("appdb").contains("DROP DATABASE IF EXISTS `appdb`"));

        String table = mysql.createTable("users", usersColumns());
        assertTrue(table.contains("CREATE TABLE IF NOT EXISTS `users`"), "建表语句必须含表名，实际 " + table);
        assertTrue(table.contains("`id` BIGINT NOT NULL AUTO_INCREMENT"), "主键列必须渲染自增，实际 " + table);
        assertTrue(table.contains("`name` VARCHAR(64)"), "可空列必须渲染类型，实际 " + table);
        assertTrue(table.contains("COMMENT 'nick'"), "列注释必须渲染，实际 " + table);
        assertTrue(table.contains("PRIMARY KEY (`id`)"), "主键必须为表级约束，实际 " + table);
    }

    @Test
    void postgresqlRendersIdempotentDatabase() {
        DdlProvider postgresql = ServiceProvider.of(DdlProvider.class).getExtension("postgresql");
        String database = postgresql.createDatabase("appdb");
        assertTrue(database.contains("DO $$ BEGIN CREATE DATABASE \"appdb\""),
                "PG 建库必须用 DO 块幂等（无 IF NOT EXISTS 原生语法），实际 " + database);
        assertTrue(database.contains("duplicate_database"), "PG 建库必须捕获 duplicate_database，实际 " + database);

        String table = postgresql.createTable("users", usersColumns());
        assertTrue(table.contains("CREATE TABLE IF NOT EXISTS \"users\""), "PG 建表必须含双引号表名，实际 " + table);
        assertTrue(table.contains("\"id\" BIGINT"), "PG 主键列必须渲染，实际 " + table);
        assertTrue(table.contains("PRIMARY KEY"), "PG 必须含主键约束，实际 " + table);
    }

    @Test
    void defaultProviderRejectsAllOperations() {
        com.chua.datasource.support.ddl.DefaultDdlProvider fallback =
                new com.chua.datasource.support.ddl.DefaultDdlProvider();
        assertFalse(fallback.supports("mysql"));
        assertFalse(fallback.supports(null));
        assertThrows(UnsupportedOperationException.class, () -> fallback.createDatabase("x"));
        assertThrows(UnsupportedOperationException.class, () -> fallback.dropDatabase("x"));
        assertThrows(UnsupportedOperationException.class, () -> fallback.createTable("t", usersColumns()));
    }

    @Test
    void emptyColumnsAreRejected() {
        DdlProvider mysql = ServiceProvider.of(DdlProvider.class).getExtension("mysql");
        assertThrows(IllegalArgumentException.class, () -> mysql.createTable("users", List.of()),
                "空列清单必须显式拒绝，不得生成空表 DDL");
    }
}
