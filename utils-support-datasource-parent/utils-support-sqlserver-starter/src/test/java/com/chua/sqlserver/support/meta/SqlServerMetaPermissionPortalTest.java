package com.chua.sqlserver.support.meta;

import com.chua.common.support.lang.datasource.meta.MetaPermission;
import com.chua.common.support.lang.datasource.meta.model.PermissionDef;
import com.chua.datasource.support.meta.AbstractMetaData;
import com.chua.sqlserver.support.engine.SqlServerEngine;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * SQL Server {@code engine.meta().permission()} 的门户测试。
 *
 * <p><b>核心反证：作用域不能静默降级。</b>表级授权必须生成
 * {@code ON [schema].[table]}，并在任何情况下都不能出现 {@code ON DATABASE::}；列级授权必须
 * 把列清单附到每个权限名后；只有完全不调用 {@code onTable/onColumn} 时，才允许数据库级
 * {@code ON DATABASE::[db]}。离线用例直接观察包级拼装函数与构建时快照，真实链路用例只有在
 * {@code sqlserver.test.*} 属性齐全时执行，并且只经 {@code engine.meta().permission()} 门户。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
class SqlServerMetaPermissionPortalTest {

    /**
     * 验证表级授权只指向指定表，且构建后改链式目标不会改变已构建语句。
     */
    @Test
    void tableScopeNeverEscalatesToDatabase() {
        SqlServerMetaPermission permission = offlinePermission();
        permission.onTable("dbo.orders");
        SqlServerMetaPermission.StatementPlan plan = permission.plan("SELECT");

        // 构建后切换目标：计划快照必须仍指向 dbo.orders。
        permission.onColumn("dbo.other", "payload");

        String sql = SqlServerMetaPermission.grantStatement(
                plan.scope(), plan.target(), plan.privileges(), "sales", "dbo", "report_user");

        assertEquals(SqlServerMetaPermission.Scope.TABLE, plan.scope(),
                "onTable 必须被识别为 TABLE 作用域");
        assertEquals(new SqlServerMetaPermission.Target("dbo.orders", null), plan.target(),
                "grant() 构建时必须快照表目标，后续链式状态不得污染计划");
        assertEquals("GRANT SELECT ON [dbo].[orders] TO [report_user]", sql,
                "**作用域核心反证**：表级授权必须只指向该表");
        assertFalse(sql.contains("ON DATABASE::"),
                "**严禁静默升级**：表级授权的 ON 子句绝不能退化成数据库级");
    }

    /**
     * 验证列级授权把列清单附到每个权限名后，且只指向该列。
     */
    @Test
    void columnScopeAppendsColumnToEveryPrivilege() {
        SqlServerMetaPermission permission = offlinePermission();
        permission.onColumn("sales.accounts", "salary");
        SqlServerMetaPermission.StatementPlan plan = permission.plan("SELECT, UPDATE");

        String sql = SqlServerMetaPermission.grantStatement(
                plan.scope(), plan.target(), plan.privileges(), "sales", "dbo", "payroll_reader");

        assertEquals(SqlServerMetaPermission.Scope.COLUMN, plan.scope(),
                "onColumn 必须被识别为 COLUMN 作用域");
        assertEquals("GRANT SELECT ([salary]), UPDATE ([salary]) ON [sales].[accounts] TO [payroll_reader]",
                sql,
                "列级授权的每个权限名都必须带该列清单");
        assertEquals(2, occurrences(sql, "([salary])"),
                "SELECT 和 UPDATE 必须各自附带一次列清单");
        assertFalse(sql.contains("([id])"), "列级授权不得顺带指向其它列");
        assertFalse(sql.contains("ON DATABASE::"), "列级授权绝不能退化成数据库级");
        assertThrows(UnsupportedOperationException.class,
                () -> permission.onColumn("sales.accounts", "salary").grant("ALL"),
                "SQL Server 不支持列级 ALL，必须在构建时显式拒绝");
    }

    /**
     * 验证只有完全不指定表或列时才走数据库作用域。
     */
    @Test
    void databaseScopeIsUsedOnlyWithoutTableOrColumn() {
        SqlServerMetaPermission permission = offlinePermission();
        SqlServerMetaPermission.StatementPlan plan = permission.plan("CONNECT");
        String sql = SqlServerMetaPermission.grantStatement(
                plan.scope(), plan.target(), plan.privileges(), "shop", "dbo", "report_user");

        assertEquals(SqlServerMetaPermission.Scope.DATABASE, plan.scope(),
                "未调用 onTable/onColumn 才是 DATABASE 作用域");
        assertEquals(new SqlServerMetaPermission.Target(null, null), plan.target(),
                "数据库级计划不得携带表或列目标");
        assertEquals("GRANT CONNECT ON DATABASE::[shop] TO [report_user]", sql,
                "数据库级授权必须显式下发 DATABASE::[db]");

        assertThrows(UnsupportedOperationException.class,
                () -> SqlServerMetaPermission.scopeOf(null, "salary"),
                "只有列没有表属于不支持的作用域，不能降级为数据库级");
        assertThrows(UnsupportedOperationException.class,
                () -> SqlServerMetaPermission.objectClause(
                        SqlServerMetaPermission.Scope.DATABASE, "shop", "dbo",
                        new SqlServerMetaPermission.Target("orders", null)),
                "数据库作用域携带表目标时必须显式拒绝");
        assertThrows(UnsupportedOperationException.class,
                () -> permission.onTable("other.sales.orders"),
                "跨库三段式对象作用域超出本接口语义，必须显式拒绝");
    }

    /**
     * 验证权限名按作用域命中白名单，注入尾巴整体拒绝。
     */
    @Test
    void privilegeWhitelistRejectsInjectionTails() {
        assertEquals("SELECT, UPDATE", SqlServerMetaPermission.validatePrivileges(
                        " select, update ", SqlServerMetaPermission.Scope.TABLE),
                "权限名应去空白并规范化为大写");
        assertEquals("CONNECT", SqlServerMetaPermission.validatePrivileges(
                        "CONNECT", SqlServerMetaPermission.Scope.DATABASE),
                "CONNECT 是数据库级合法权限");

        assertThrows(IllegalArgumentException.class,
                () -> SqlServerMetaPermission.validatePrivileges(
                        "SELECT ON DATABASE::[master] TO [evil] --",
                        SqlServerMetaPermission.Scope.TABLE),
                "带完整 SQL 尾巴的权限输入必须拒绝");
        assertThrows(IllegalArgumentException.class,
                () -> SqlServerMetaPermission.validatePrivileges(
                        "SELECT, DROP TABLE", SqlServerMetaPermission.Scope.TABLE),
                "白名单外权限必须拒绝");
        assertThrows(IllegalArgumentException.class,
                () -> SqlServerMetaPermission.validatePrivileges(
                        "SELECT", SqlServerMetaPermission.Scope.DATABASE),
                "DATABASE 作用域不接受 SELECT");
        assertThrows(IllegalArgumentException.class,
                () -> SqlServerMetaPermission.validatePrivileges(
                        "CONNECT", SqlServerMetaPermission.Scope.TABLE),
                "TABLE 作用域不接受数据库级 CONNECT");
        assertThrows(IllegalArgumentException.class,
                () -> SqlServerMetaPermission.validatePrivileges(
                        "DELETE", SqlServerMetaPermission.Scope.COLUMN),
                "COLUMN 作用域只接受列级可用的四种权限");
    }

    /**
     * 验证方括号标识符转义，注入内容无法闭合标识符。
     */
    @Test
    void identifierBracketIsEscaped() {
        assertEquals("[a]]b]", SqlServerMetaPermission.quoteIdentifier("a]b", "标识符"),
                "内部右方括号必须按 SQL Server 规则加倍");

        SqlServerMetaPermission permission = offlinePermission();
        permission.onTable("dbo.orders] ON DATABASE::[master] TO [evil] --");
        SqlServerMetaPermission.StatementPlan plan = permission.plan("SELECT");
        String statement = SqlServerMetaPermission.grantStatement(
                plan.scope(), plan.target(), plan.privileges(), "shop", "dbo", "reader");
        String revokeSql = SqlServerMetaPermission.revokeStatement(
                plan.scope(), plan.target(), plan.privileges(), "shop", "dbo", "reader");

        assertEquals("GRANT SELECT ON [dbo].[orders]] ON DATABASE::[master]] TO [evil]] --] TO [reader]",
                statement,
                "表名内的每个右方括号都必须加倍，整段恶意文本只能留在同一个引用标识符内");
        assertEquals("REVOKE SELECT ON [dbo].[orders]] ON DATABASE::[master]] TO [evil]] --] FROM [reader]",
                revokeSql,
                "回收语句必须使用同一标识符转义规则");
        String statementOutsideIdentifiers = stripQuotedIdentifiers(statement);
        String revokeOutsideIdentifiers = stripQuotedIdentifiers(revokeSql);
        assertEquals(1, occurrences(statementOutsideIdentifiers, " ON "),
                "剥离已引用标识符后只能有一个可执行 ON 子句，注入负载必须仍锁在标识符内");
        assertEquals(1, occurrences(statementOutsideIdentifiers, " TO "),
                "剥离已引用标识符后只能有一个可执行 TO 子句");
        assertEquals(1, occurrences(revokeOutsideIdentifiers, " ON "),
                "回收语句剥离已引用标识符后也只能有一个 ON 子句");
        assertEquals(1, occurrences(revokeOutsideIdentifiers, " FROM "),
                "回收语句剥离已引用标识符后只能有一个 FROM 子句");
        assertEquals("[role]] WITH GRANT OPTION]",
                SqlServerMetaPermission.quoteIdentifier("role] WITH GRANT OPTION", "用户名"),
                "用户名中的右方括号同样必须加倍");
    }

    /**
     * 验证步骤缺少目标用户时在发 SQL 前拒绝。
     */
    @Test
    void missingPrincipalIsRejectedBeforeExecution() {
        SqlServerMetaPermission permission = offlinePermission();
        permission.onTable("dbo.orders");
        assertThrows(IllegalStateException.class,
                () -> permission.grant("SELECT").execute(),
                "未指定 toUser 时必须拒绝");
        assertThrows(IllegalStateException.class,
                () -> permission.revoke("SELECT").execute(),
                "未指定 fromUser 时必须拒绝");
    }

    /**
     * 真实链路：通过门户执行表级和列级授权，确认读模型回读相同作用域。
     *
     * <p>缺少 {@code sqlserver.test.*} 系统属性时整项跳过。测试使用唯一用户与表名，
     * 在 {@code finally} 中按依赖顺序撤销、删除，不接触既有业务数据。</p>
     */
    @Test
    void tableAndColumnGrantsRoundTripThroughPortal() {
        ConnectionOptions connection = ConnectionOptions.fromSystemProperties();
        assumeTrue(connection != null,
                "缺少 sqlserver.test.host/port/database/user 系统属性，跳过 SQL Server 真实链路");

        String suffix = Long.toHexString(System.nanoTime());
        String principal = "acc_perm_" + suffix;
        // SQL Server 的系统视图只返回裸对象名（不带 schema），所以断言用的也是裸名
        String bareTable = "acc_perm_t_" + suffix;
        String bareOtherTable = "acc_perm_x_" + suffix;
        String table = "dbo." + bareTable;
        String otherTable = "dbo." + bareOtherTable;
        SqlServerEngine engine = connection.newEngine();
        try {
            engine.executeSql("CREATE TABLE " + table + " (id INT, salary INT)");
            engine.executeSql("CREATE TABLE " + otherTable + " (id INT)");
            engine.executeSql("CREATE USER " + SqlServerMetaPermission.quoteIdentifier(principal, "用户名")
                    + " WITHOUT LOGIN");

            MetaPermission portal = engine.meta().permission();
            assertNotNull(portal, "SQL Server permission() 门户不得返回 null");
            assertTrue(engine.meta().supportsPermission(),
                    "permission() 已实现时 supportsPermission() 必须为 true");

            // **SQL Server 特有语义**：先授表级 SELECT 再授列级 SELECT 不会报错，但 SQL Server
            // 认为列级被表级覆盖，**不会新增记录**。要观察列级作用域必须用不同权限。
            portal.onTable(table).grant("SELECT").toUser(principal).execute();
            portal.onColumn(table, "salary").grant("UPDATE").toUser(principal).execute();

            List<PermissionDef> grants = engine.meta().permission().listByUser(principal);
            assertTrue(grants.stream().anyMatch(definition ->
                            "TABLE".equals(definition.getPrivilegeType())
                                    && bareTable.equals(definition.getTableName())
                                    && "SELECT".equals(definition.getPrivilege())),
                    "表级 SELECT 必须能通过 portal 读回（系统视图的 table_name 是裸名，实际: " + grants + "）");
            assertTrue(grants.stream().anyMatch(definition ->
                            "COLUMN".equals(definition.getPrivilegeType())
                                    && bareTable.equals(definition.getTableName())
                                    && "salary".equals(definition.getColumnName())
                                    && "UPDATE".equals(definition.getPrivilege())),
                    "salary 列级 UPDATE 必须能通过 portal 读回（实际: " + grants + "）");
            assertFalse(grants.stream().anyMatch(definition ->
                            "COLUMN".equals(definition.getPrivilegeType())
                                    && "id".equals(definition.getColumnName())),
                    "**列级反证**：授权 salary 不得顺带授权 id");
            assertFalse(grants.stream().anyMatch(definition ->
                            "DATABASE".equals(definition.getPrivilegeType())
                                    && ("SELECT".equals(definition.getPrivilege())
                                    || "UPDATE".equals(definition.getPrivilege()))),
                    "**作用域反证**：表级/列级权限都不得变成数据库级");
            assertFalse(grants.stream().anyMatch(definition ->
                            "TABLE".equals(definition.getPrivilegeType())
                                    && bareOtherTable.equals(definition.getTableName())),
                    "授权一张表不得顺带影响另一张表");

            portal.onColumn(table, "salary").revoke("UPDATE").fromUser(principal).execute();
            portal.onTable(table).revoke("SELECT").fromUser(principal).execute();
            List<PermissionDef> remaining = engine.meta().permission().listByUser(principal);
            assertFalse(remaining.stream().anyMatch(definition ->
                            ("SELECT".equals(definition.getPrivilege())
                                    || "UPDATE".equals(definition.getPrivilege()))
                                    && bareTable.equals(definition.getTableName())),
                    "撤销后不得再读回该表的 SELECT/UPDATE");
        } finally {
            cleanup(engine, principal, table, otherTable);
        }
    }

    /**
     * 创建离线权限对象，引擎使用不可达地址且不会触发连接。
     *
     * @return 权限对象
     */
    private static SqlServerMetaPermission offlinePermission() {
        SqlServerEngine engine = new SqlServerEngine();
        engine.addDataSource("default", "127.0.0.1", 1, "accmeta", "accmeta", "accmeta");
        return new SqlServerMetaPermission((AbstractMetaData) engine.meta());
    }

    /**
     * 统计子串出现次数。
     *
     * @param value 原文本
     * @param token 待统计子串
     * @return 出现次数
     */
    private static int occurrences(String value, String token) {
        int count = 0;
        int offset = 0;
        while ((offset = value.indexOf(token, offset)) >= 0) {
            count++;
            offset += token.length();
        }
        return count;
    }

    /**
     * 去除方括号引用标识符，仅保留 SQL 语法结构性文本。
     *
     * <p>标识符中的右方括号已按 SQL Server 规则成对转义，因此遇到两个连续右方括号时
     * 继续留在当前标识符内；单个右方括号才结束引用。该函数只用于测试断言，不参与产品 SQL。</p>
     *
     * @param sql 完整 SQL
     * @return 所有方括号标识符被替换为占位符后的文本
     */
    private static String stripQuotedIdentifiers(String sql) {
        StringBuilder result = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (!quoted) {
                if (ch == '[') {
                    quoted = true;
                    result.append("<identifier>");
                } else {
                    result.append(ch);
                }
                continue;
            }
            if (ch == ']') {
                if (i + 1 < sql.length() && sql.charAt(i + 1) == ']') {
                    i++;
                } else {
                    quoted = false;
                }
            }
        }
        return result.toString();
    }

    /**
     * 清理真实链路产生的用户与表，每一项独立收尾以保留原始断言失败信息。
     *
     * @param engine      引擎
     * @param principal   测试用户
     * @param table       测试表
     * @param otherTable  另一张测试表
     */
    private static void cleanup(SqlServerEngine engine, String principal, String table, String otherTable) {
        try {
            engine.executeSql("DROP USER IF EXISTS " + SqlServerMetaPermission.quoteIdentifier(principal, "用户名"));
        } catch (RuntimeException ignored) {
            // 清理失败不覆盖原始断言结果。
        }
        for (String dropped : new String[]{table, otherTable}) {
            try {
                engine.executeSql("DROP TABLE IF EXISTS " + dropped);
            } catch (RuntimeException ignored) {
                // 清理失败不覆盖原始断言结果。
            }
        }
        try {
            engine.close();
        } catch (RuntimeException ignored) {
            // 清理失败不覆盖原始断言结果。
        }
    }

    /**
     * 真实 SQL Server 连接参数。
     *
     * @param host     主机
     * @param port     端口
     * @param database 数据库
     * @param user     用户
     * @param password 口令
     */
    private record ConnectionOptions(String host, int port, String database, String user, String password) {

        /**
         * 从系统属性读取连接参数；任一项缺失时返回 {@code null} 供测试跳过。
         *
         * @return 连接参数或 {@code null}
         */
        static ConnectionOptions fromSystemProperties() {
            String host = System.getProperty("sqlserver.test.host");
            String port = System.getProperty("sqlserver.test.port");
            String database = System.getProperty("sqlserver.test.database");
            String user = System.getProperty("sqlserver.test.user");
            if (host == null || host.isBlank() || port == null || port.isBlank()
                    || database == null || database.isBlank() || user == null || user.isBlank()) {
                return null;
            }
            return new ConnectionOptions(host, Integer.parseInt(port), database, user,
                    System.getProperty("sqlserver.test.password", ""));
        }

        /**
         * 创建并配置 SQL Server 引擎。
         *
         * @return 引擎
         */
        SqlServerEngine newEngine() {
            SqlServerEngine engine = new SqlServerEngine();
            engine.addDataSource("default", host, port, database, user, password);
            return engine;
        }
    }
}
