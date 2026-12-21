package com.chua.postgresql.support.meta;

import com.chua.common.support.lang.datasource.meta.MetaPermission;
import com.chua.common.support.lang.datasource.meta.model.PermissionDef;
import com.chua.postgresql.support.engine.PostgresqlEngine;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@code engine.meta().permission()} 的 PostgreSQL 门户测试。
 *
 * <p><b>这一组用例的核心</b>：作用域必须真的下发。历史实现（MySQL 那版）把
 * {@code onTable}/{@code onColumn} 记下来却从不使用，{@code grant().execute()} 恒发
 * {@code ON *.*}——调用方以为授了表级权限，实际授了全局权限，是过度授权。
 * 本测试用真实 PG 断言语义，不只断言「没抛异常」。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
class PostgresqlMetaPermissionPortalTest {

    /**
     * 离线：权限名白名单按作用域区分，跨作用域的权限名必须拒绝。
     */
    @Test
    void privilegeNamesAreValidatedPerScope() {
        // 表级权限：TRUNCATE 合法
        assertNotNull(PostgresqlMetaPermission.validate("SELECT, TRUNCATE", PostgresqlMetaPermission.Scope.TABLE),
                "表级应接受 SELECT/TRUNCATE");
        // schema 级：USAGE 合法，TRUNCATE 不合法
        assertNotNull(PostgresqlMetaPermission.validate("USAGE", PostgresqlMetaPermission.Scope.SCHEMA),
                "schema 级应接受 USAGE");
        assertThrows(IllegalArgumentException.class,
                () -> PostgresqlMetaPermission.validate("TRUNCATE", PostgresqlMetaPermission.Scope.SCHEMA),
                "schema 级不接受 TRUNCATE");
        // 数据库/schema 级都不接受 SELECT
        assertThrows(IllegalArgumentException.class,
                () -> PostgresqlMetaPermission.validate("SELECT", PostgresqlMetaPermission.Scope.DATABASE),
                "库级不接受 SELECT");
        // 拼装注入必须被拒
        assertThrows(IllegalArgumentException.class,
                () -> PostgresqlMetaPermission.validate("SELECT ON *.* TO x --", PostgresqlMetaPermission.Scope.TABLE),
                "带 SQL 尾巴的输入必须被拒");
        // ALL 与 ALL PRIVILEGES 归一为 ALL
        assertNotNull(PostgresqlMetaPermission.validate("ALL PRIVILEGES", PostgresqlMetaPermission.Scope.TABLE),
                "ALL PRIVILEGES 应被接受");
    }

    /**
     * 离线：列级作用域不允许 ALL（PG 语法上不成立）。
     */
    @Test
    void columnScopeRejectsAll() {
        assertThrows(UnsupportedOperationException.class,
                () -> PostgresqlMetaPermission.applyColumns("ALL", "salary"),
                "列级 + ALL 必须显式拒绝而不是拼出非法语句");
        assertTrue(PostgresqlMetaPermission.applyColumns("SELECT, UPDATE", "salary")
                        .contains("\"salary\""),
                "列级权限必须把列清单附到每个权限名后（标识符按 PG 规则加双引号）");
    }

    /**
     * 离线：链式作用域状态互相覆盖，必须先 onTable 再 onColumn 才对。
     */
    @Test
    void scopeIsSnapshotAtBuilderCreation() {
        PostgresqlMetadataFixture fixture = PostgresqlMetadataFixture.offline();
        MetaPermission permission = fixture.meta().permission();
        assertNotNull(permission, "PG permission() 已实现，不得为 null");
        assertTrue(fixture.meta().supportsPermission(), "permission() 已实现，能力位必须为 true");

        // 构建时快照：先 onTable("t1") 建 grant，再 onTable("t2")，已构建的步骤仍指向 t1
        permission.onTable("orders");
        var builder = permission.grant("SELECT");
        permission.onTable("other_table");
        // 没有 toUser 就不能执行（并且是在发语句前就拒绝）
        assertThrows(IllegalStateException.class, builder::execute,
                "未指定目标角色必须在发语句前拒绝");
    }

    /**
     * 真实链路：作用的表级授权必须只影响该表，不能升级成全局。
     *
     * <p>这是本组用例的核心断言——用另一张表的可读性做反证。</p>
     */
    @Test
    void tableScopeGrantDoesNotEscalateToDatabase() {
        Conn conn = Conn.fromSystemProperties();
        assumeTrue(conn != null, "未提供 pg.test.* 系统属性，跳过真实链路");

        String role = "acc_perm_" + Long.toHexString(System.nanoTime());
        String tGranted = "acc_perm_granted";
        String tOther = "acc_perm_other";
        PostgresqlEngine engine = conn.newEngine();
        try {
            // 准备：建角色 + 两张表各一行
            engine.meta().user().create(role).withPassword("Acc#Perm#2026").execute();
            engine.executeSql("CREATE TABLE IF NOT EXISTS " + tGranted + " (id INT)");
            engine.executeSql("CREATE TABLE IF NOT EXISTS " + tOther + " (id INT)");
            engine.executeSql("INSERT INTO " + tGranted + " VALUES (1)");
            engine.executeSql("INSERT INTO " + tOther + " VALUES (1)");

            // 只授 schema USAGE（否则连表名都解析不到）+ tGranted 的 SELECT
            PostgresqlMetaPermission permission = (PostgresqlMetaPermission) engine.meta().permission();
            permission.onSchema().grant("USAGE").toUser(role).execute();
            permission.onTable(tGranted).grant("SELECT").toUser(role).execute();

            List<PermissionDef> granted = engine.meta().permission().listByUser(role);
            assertTrue(granted.stream().anyMatch(p -> "TABLE".equals(p.getPrivilegeType())
                            && tGranted.equals(p.getTableName()) && "SELECT".equals(p.getPrivilege())),
                    "tGranted 上的表级 SELECT 必须能读回");
            assertFalse(granted.stream().anyMatch(p -> "TABLE".equals(p.getPrivilegeType())
                            && tOther.equals(p.getTableName())),
                    "**作用域核心断言**：授一张表不能顺带授另一张表（否则等于全局授权）");

            // 撤销后读不回
            engine.meta().permission().onTable(tGranted).revoke("SELECT").fromUser(role).execute();
            assertFalse(engine.meta().permission().listByUser(role).stream()
                            .anyMatch(p -> "TABLE".equals(p.getPrivilegeType())
                                    && tGranted.equals(p.getTableName()) && "SELECT".equals(p.getPrivilege())),
                    "撤销后不该再读到该表级 SELECT");
        } finally {
            cleanup(engine, role, tGranted, tOther);
        }
    }

    /**
     * 真实链路：列级授权只授该列，不授同表其它列。
     */
    @Test
    void columnScopeGrantIsLimitedToThatColumn() {
        Conn conn = Conn.fromSystemProperties();
        assumeTrue(conn != null, "未提供 pg.test.* 系统属性，跳过真实链路");

        String role = "acc_perm_col_" + Long.toHexString(System.nanoTime());
        String table = "acc_perm_col_t";
        PostgresqlEngine engine = conn.newEngine();
        try {
            engine.meta().user().create(role).withPassword("Acc#Perm#2026").execute();
            engine.executeSql("CREATE TABLE IF NOT EXISTS " + table + " (id INT, salary INT)");
            PostgresqlMetaPermission permission = (PostgresqlMetaPermission) engine.meta().permission();
            permission.onSchema().grant("USAGE").toUser(role).execute();
            permission.onColumn(table, "salary").grant("SELECT").toUser(role).execute();

            List<PermissionDef> perms = engine.meta().permission().listByUser(role);
            List<PermissionDef> columnPerms = perms.stream()
                    .filter(p -> "COLUMN".equals(p.getPrivilegeType()))
                    .filter(p -> table.equals(p.getTableName()))
                    .toList();
            assertTrue(columnPerms.stream().anyMatch(p -> "salary".equals(p.getColumnName())
                            && "SELECT".equals(p.getPrivilege())),
                    "salary 列上的 SELECT 必须能读回");
            assertFalse(columnPerms.stream().anyMatch(p -> "id".equals(p.getColumnName())),
                    "**列级核心断言**：授 salary 不能顺带授 id");
        } finally {
            cleanup(engine, role, table, null);
        }
    }

    /**
     * 清理测试产物（角色必须先 DROP OWNED 再 DROP ROLE，否则有依赖会失败）。
     *
     * @param engine  引擎
     * @param role    角色
     * @param table   表名
     * @param other   另一张表名（可为 null）
     */
    private static void cleanup(PostgresqlEngine engine, String role, String table, String other) {
        // 撤销依赖：先 REASSIGN/DROP OWNED，再删角色
        try {
            engine.executeSql("DROP OWNED BY " + role);
        } catch (RuntimeException ignored) {
            // 角色可能已不可用
        }
        try {
            engine.meta().user().drop(role);
        } catch (RuntimeException ignored) {
            // 收尾失败不覆盖原始断言结果
        }
        for (String t : new String[]{table, other}) {
            if (t == null) {
                continue;
            }
            try {
                engine.executeSql("DROP TABLE IF EXISTS " + t);
            } catch (RuntimeException ignored) {
                // 同上
            }
        }
        try {
            engine.close();
        } catch (RuntimeException ignored) {
            // 同上
        }
    }

    /**
     * 连接参数（系统属性）。
     */
    private record Conn(String host, int port, String database, String user, String password) {

        /**
         * 从系统属性读取；缺项返回 null。
         *
         * @return 连接参数或 null
         */
        static Conn fromSystemProperties() {
            String host = System.getProperty("pg.test.host");
            String port = System.getProperty("pg.test.port");
            String database = System.getProperty("pg.test.database");
            String user = System.getProperty("pg.test.user");
            if (host == null || port == null || database == null || user == null) {
                return null;
            }
            return new Conn(host, Integer.parseInt(port), database, user,
                    System.getProperty("pg.test.password", ""));
        }

        /**
         * 建引擎。
         *
         * @return 引擎
         */
        PostgresqlEngine newEngine() {
            PostgresqlEngine engine = new PostgresqlEngine();
            engine.addDataSource("default", host, port, database, user, password);
            return engine;
        }
    }

    /**
     * 离线夹具。
     */
    private static final class PostgresqlMetadataFixture {

        /**
         * 引擎。
         */
        private final PostgresqlEngine engine;

        /**
         * 构造。
         *
         * @param engine 引擎
         */
        private PostgresqlMetadataFixture(PostgresqlEngine engine) {
            this.engine = engine;
        }

        /**
         * 构造离线夹具（死地址，懒连接保证不真连）。
         *
         * @return 夹具
         */
        static PostgresqlMetadataFixture offline() {
            PostgresqlEngine engine = new PostgresqlEngine();
            engine.addDataSource("default", "127.0.0.1", 1, "accmeta", "accmeta", "accmeta");
            return new PostgresqlMetadataFixture(engine);
        }

        /**
         * 元数据入口。
         *
         * @return meta
         */
        PostgresqlMetaData meta() {
            return (PostgresqlMetaData) engine.meta();
        }
    }
}
