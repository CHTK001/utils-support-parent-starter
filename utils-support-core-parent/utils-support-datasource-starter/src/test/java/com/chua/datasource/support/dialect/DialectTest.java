package com.chua.datasource.support.dialect;

import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.dialect.Pagination;
import org.junit.jupiter.api.Test;

import java.sql.Types;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Dialect} 门户测试：覆盖方言注册、标识符引用、分页、UPSERT、类型映射与 URL 生成。
 *
 * <p>门户口径：调用方只经 {@link Dialect#require(String)} / {@link Dialect#getExtension(String)}
 * / {@link Dialect#listAll()} 取方言，因此断言全部落在门户入口，
 * 不单独为 MysqlDialect / OracleDialect 等实现类建测试。</p>
 *
 * <p>方言行为由 {@code META-INF/dialect-env/*.env} 驱动，断言的是这些配置对外承诺的
 * 稳定契约（引用符、分页形态、UPSERT 能力、占位符替换），不是内部字段。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class DialectTest {

    /**
     * 国产 / 协议兼容数据库：新增协议必须能解析出方言，且引用符与分页能力与家族一致。
     *
     * <p>这一组是 2026-12-11 补充的 A 档（协议兼容，只差方言配置）：达梦走双引号，
     * MySQL 家族（TiDB/Doris/StarRocks/OceanBase）走反引号，PG 家族（Kingbase/GaussDB）
     * 与 Trino 走双引号；全部分页走 LIMIT/OFFSET。</p>
     */
    @Test
    void dialectRegistryResolvesVendorCompatibleProtocols() {
        for (String protocol : new String[]{"dm", "tidb", "doris", "starrocks", "oceanbase",
                "kingbase", "gaussdb", "trino"}) {
            Dialect dialect = Dialect.require(protocol);
            assertEquals(protocol, dialect.protocol(), "protocol() 必须回显注册键: " + protocol);
            assertTrue(dialect.supportsLimit(), protocol + " 必须声明 LIMIT/OFFSET 分页");
        }

        // MySQL 家族：反引号
        for (String protocol : new String[]{"tidb", "doris", "starrocks", "oceanbase"}) {
            assertEquals("`user_name`", Dialect.require(protocol).quote("user_name"),
                    protocol + " 必须用反引号");
        }
        // 达梦 / PG 家族 / Trino：双引号
        for (String protocol : new String[]{"dm", "kingbase", "gaussdb", "trino"}) {
            assertEquals("\"user_name\"", Dialect.require(protocol).quote("user_name"),
                    protocol + " 必须用双引号");
        }

        // MPP 分析库与 Trino 没有通用 upsert 语义
        assertFalse(Dialect.require("doris").supportsUpsert(), "Doris 依赖 Unique Key 表模型，不支持通用 upsert");
        assertFalse(Dialect.require("starrocks").supportsUpsert(), "StarRocks 依赖主键模型，不支持通用 upsert");
        assertFalse(Dialect.require("trino").supportsUpsert(), "Trino 不支持 upsert");
        assertFalse(Dialect.require("dm").supportsUpsert(), "达梦 upsert 走 MERGE INTO，无通用模板");
        // MySQL 家族与 PG 家族支持
        assertTrue(Dialect.require("tidb").supportsUpsert(), "TiDB 支持 ON DUPLICATE KEY UPDATE");
        assertTrue(Dialect.require("kingbase").supportsUpsert(), "金仓支持 ON CONFLICT");
    }

    /**
     * 方言注册表：核心协议必须可解析；未知协议返回 null，require 必须显式报错。
     */
    @Test
    void dialectRegistryResolvesCoreProtocolsAndRejectsUnknown() {
        for (String protocol : new String[]{"mysql", "postgresql", "oracle", "sqlserver", "sqlite", "h2",
                "mariadb", "clickhouse", "duckdb", "hive", "derby"}) {
            Dialect dialect = Dialect.getExtension(protocol);
            assertNotNull(dialect, "协议未注册方言: " + protocol);
            assertEquals(protocol, dialect.protocol(), "protocol() 必须回显注册键");
        }

        assertNull(Dialect.getExtension("no-such-db"));

        IllegalStateException unknown = assertThrows(IllegalStateException.class,
                () -> Dialect.require("no-such-db"));
        assertTrue(unknown.getMessage().contains("no-such-db"), "错误信息必须带出未注册协议");

        Map<String, Dialect> all = Dialect.listAll();
        assertTrue(all.size() >= 11, "至少应注册 11 个核心方言，实际 " + all.size());
        java.util.Set<String> protocols = new java.util.HashSet<>();
        for (Dialect dialect : all.values()) {
            protocols.add(dialect.protocol());
        }
        for (String protocol : new String[]{"mysql", "postgresql", "oracle", "sqlserver", "sqlite", "h2"}) {
            assertTrue(protocols.contains(protocol), "listAll 必须包含 " + protocol + "，实际 " + protocols);
        }
    }

    /**
     * 标识符引用：MySQL 用反引号，PostgreSQL / Oracle / SQL Server 用双引号，
     * 内部出现的闭引号必须加倍转义，避免注入与提前闭合。
     */
    @Test
    void quoteUsesVendorSpecificDelimitersAndEscapes() {
        assertEquals("`user_name`", Dialect.require("mysql").quote("user_name"));
        assertEquals("\"user_name\"", Dialect.require("postgresql").quote("user_name"));
        assertEquals("\"user_name\"", Dialect.require("oracle").quote("user_name"));
        assertEquals("\"user_name\"", Dialect.require("sqlserver").quote("user_name"));

        assertEquals("`a``b`", Dialect.require("mysql").quote("a`b"), "反引号必须加倍");
        assertEquals("\"a\"\"b\"", Dialect.require("postgresql").quote("a\"b"), "双引号必须加倍");

        assertNull(Dialect.require("mysql").quote(null));
        assertEquals("`plain`", Dialect.require("mysql").quote("plain"),
                "有引用符的方言必须始终包裹标识符");
    }

    /**
     * 分页：各数据库必须产出自己可执行的形态（LIMIT/OFFSET、ROWNUM、OFFSET..FETCH）。
     */
    @Test
    void paginationProducesVendorSpecificSql() {
        Pagination page2 = new Pagination().setPageNum(2).setPageSize(10);
        assertEquals(10, page2.getOffset(), "第 2 页每页 10 条偏移应为 10");
        assertEquals(10, page2.getLimit());

        String mysql = Dialect.require("mysql").processSql("select * from t", page2);
        assertTrue(mysql.contains("LIMIT 10"), "MySQL 必须用 LIMIT，实际 " + mysql);
        assertTrue(mysql.contains("OFFSET 10"), "MySQL 必须带 OFFSET，实际 " + mysql);

        String postgres = Dialect.require("postgresql").getPaginationSql("select * from t", 3, 5);
        assertTrue(postgres.contains("LIMIT 5") && postgres.contains("OFFSET 10"),
                "PostgreSQL 必须用 LIMIT/OFFSET，实际 " + postgres);

        String oracle = Dialect.require("oracle").getPaginationSql("select * from t", 2, 10);
        assertTrue(oracle.contains("ROWNUM"), "Oracle 必须用 ROWNUM 包裹，实际 " + oracle);
        assertTrue(oracle.contains("ROW_ID"), "Oracle 分页必须带 ROW_ID 过滤，实际 " + oracle);

        String sqlserver = Dialect.require("sqlserver").getPaginationSql("select * from t", 2, 10);
        assertTrue(sqlserver.contains("OFFSET 10 ROWS"), "SQL Server 必须用 OFFSET..FETCH，实际 " + sqlserver);
        assertTrue(sqlserver.contains("FETCH NEXT 10 ROWS ONLY"), "SQL Server 必须带 FETCH NEXT，实际 " + sqlserver);
        assertTrue(sqlserver.contains("ORDER BY"),
                "SQL Server 的 OFFSET..FETCH 必须有 ORDER BY，缺失时方言应补伪排序，实际 " + sqlserver);

        String sqliteFirst = Dialect.require("sqlite").getPaginationSql("select * from t", 1, 10);
        assertEquals("select * from t LIMIT 10", sqliteFirst, "SQLite 第一页不应带 OFFSET 子句");
        String sqliteSecond = Dialect.require("sqlite").getPaginationSql("select * from t", 2, 10);
        assertTrue(sqliteSecond.contains("LIMIT 10") && sqliteSecond.contains("OFFSET 10"),
                "SQLite 第二页必须带 OFFSET，实际 " + sqliteSecond);
    }

    /**
     * UPSERT：支持者必须给出各自语法，不支持者必须显式抛异常而不是拼出无效 SQL。
     */
    @Test
    void upsertFollowsVendorSyntaxOrThrows() {
        Dialect mysql = Dialect.require("mysql");
        assertTrue(mysql.supportsUpsert());
        String mysqlUpsert = mysql.getUpsertSql("t_user", "id, name", "?, ?", "name = values(name)");
        assertTrue(mysqlUpsert.contains("on duplicate key update"), "MySQL UPSERT 语法错误: " + mysqlUpsert);
        assertTrue(mysqlUpsert.contains("`t_user`"), "UPSERT 表名必须被引用: " + mysqlUpsert);

        Dialect postgres = Dialect.require("postgresql");
        assertTrue(postgres.supportsUpsert());
        String pgUpsert = postgres.getUpsertSql("t_user", "id, name", "?, ?", "name = excluded.name");
        assertTrue(pgUpsert.contains("on conflict"), "PostgreSQL UPSERT 必须用 on conflict: " + pgUpsert);
        assertTrue(pgUpsert.contains("(id)"), "冲突列应回落首个列: " + pgUpsert);

        Dialect sqlite = Dialect.require("sqlite");
        assertTrue(sqlite.supportsUpsert());
        assertTrue(sqlite.getUpsertSql("t", "id, v", "?, ?", "v = excluded.v").contains("on conflict"));

        Dialect h2 = Dialect.require("h2");
        assertTrue(h2.supportsUpsert());
        assertTrue(h2.getUpsertSql("t", "id, v", "?, ?", "v").contains("MERGE INTO"),
                "H2 UPSERT 必须用 MERGE INTO");

        Dialect oracle = Dialect.require("oracle");
        assertFalse(oracle.supportsUpsert());
        assertThrows(UnsupportedOperationException.class,
                () -> oracle.getUpsertSql("t", "id", "?", "id = ?"),
                "不支持的数据库必须显式拒绝而不是产出无效 SQL");
    }

    /**
     * 类型映射：由 env 的 type.* 决定，未知类型回落 VARCHAR(len)，长度占位符必须替换。
     */
    @Test
    void typeMappingUsesEnvironmentAndReplacesPlaceholders() {
        Dialect mysql = Dialect.require("mysql");
        assertEquals("BIGINT", mysql.getTypeName(Types.BIGINT, 0, 0, 0));
        assertEquals("VARCHAR(255)", mysql.getTypeName(Types.VARCHAR, 0, 0, 0),
                "env 对 VARCHAR 的声明即最终类型");
        assertEquals("CHAR(128)", mysql.getTypeName(Types.CHAR, 128, 0, 0), "长度占位符必须被替换");
        assertEquals("CHAR(255)", mysql.getTypeName(Types.CHAR, 0, 0, 0), "缺省长度应为 255");
        assertEquals("DATETIME(3)", mysql.getTypeName(Types.TIMESTAMP, 0, 0, 3));

        String unknownType = mysql.getTypeName(99999, 0, 0, 0);
        assertTrue(unknownType.startsWith("VARCHAR("), "未知类型必须回落 VARCHAR(len)，实际 " + unknownType);
    }

    /**
     * URL 与库名：占位符必须被替换干净；{@code getDatabaseName} 必须能解析标准 JDBC URL。
     */
    @Test
    void urlTemplateAndDatabaseNameParsing() {
        String oracle = Dialect.require("oracle").getUrl("10.0.0.1", 1521, "orcl");
        assertEquals("jdbc:oracle:thin:@10.0.0.1:1521:orcl", oracle);

        String sqlserver = Dialect.require("sqlserver").getUrl("10.0.0.2", 1433, "shop");
        assertTrue(sqlserver.contains("10.0.0.2:1433") && sqlserver.contains("databaseName=shop"),
                "SQL Server URL 模板错误: " + sqlserver);

        String sqlite = Dialect.require("sqlite").getUrl("", 0, "/data/app.db");
        assertEquals("jdbc:sqlite:/data/app.db", sqlite);

        Dialect mysql = Dialect.require("mysql");
        assertEquals("shop", mysql.getDatabaseName("jdbc:mysql://127.0.0.1:3306/shop?useSSL=false"));
        assertEquals("shop", mysql.getDatabaseName("jdbc:mysql://127.0.0.1:3306/shop"));
        assertNull(mysql.getDatabaseName("jdbc:mysql://127.0.0.1:3306/"));
        assertNull(mysql.getDatabaseName("not-a-url"));
        assertNull(mysql.getDatabaseName(null));

        for (String protocol : new String[]{"mysql", "postgresql", "oracle", "sqlserver", "sqlite", "h2"}) {
            String url = Dialect.require(protocol).getUrl("h", 1, "db");
            assertFalse(url.contains("<IP>") || url.contains("<PORT>") || url.contains("<DATABASE>"),
                    protocol + " 的 URL 占位符未替换: " + url);
        }
    }

    /**
     * 能力位与关键字：自增、内联注释、向量/JSON、查询语言必须按数据库如实声明。
     */
    @Test
    void capabilityFlagsAndKeywordsMatchVendor() {
        Dialect mysql = Dialect.require("mysql");
        assertEquals("AUTO_INCREMENT", mysql.getAutoIncrementKeyword());
        assertTrue(mysql.supportsInlineComment(), "MySQL 支持内联注释");
        assertTrue(mysql.getTableComment("备注").contains("COMMENT"), "MySQL 表注释必须是内联片段");
        assertTrue(mysql.supportsVector());
        assertTrue(mysql.supportsJson());
        assertEquals("sql", mysql.queryLang());

        Dialect sqlite = Dialect.require("sqlite");
        assertEquals("AUTOINCREMENT", sqlite.getAutoIncrementKeyword());

        Dialect sqlserver = Dialect.require("sqlserver");
        assertEquals("IDENTITY(1,1)", sqlserver.getAutoIncrementKeyword());

        Dialect postgres = Dialect.require("postgresql");
        assertEquals("GENERATED BY DEFAULT AS IDENTITY", postgres.getAutoIncrementKeyword());

        Dialect oracle = Dialect.require("oracle");
        assertFalse(oracle.supportsInlineComment(), "Oracle 不支持内联注释，需独立 COMMENT ON");
        assertFalse(oracle.supportsJson());
    }

    /**
     * DDL / DML 片段：表名必须被引用，WHERE 为空时不得多拼一个空的 where。
     */
    @Test
    void ddlAndDmlFragmentsQuoteNamesAndSkipEmptyWhere() {
        Dialect mysql = Dialect.require("mysql");

        assertEquals("drop table if exists `t_user`", mysql.getDropTableString("t_user"));
        assertEquals("alter table `t_user`", mysql.getAlterTableString("t_user"));
        assertEquals("alter table `t_user` rename to `t_user_old`",
                mysql.getRenameTableString("t_user", "t_user_old"));

        assertEquals("insert into `t_user` (id, name) values (?, ?)",
                mysql.getInsertSql("t_user", "id, name", "?, ?"));
        assertEquals("update `t_user` set name = ? where id = ?",
                mysql.getUpdateSql("t_user", "name = ?", "id = ?"));
        assertEquals("update `t_user` set name = ?",
                mysql.getUpdateSql("t_user", "name = ?", null), "无 WHERE 时不得拼空 where");
        assertEquals("delete from `t_user` where id = ?", mysql.getDeleteSql("t_user", "id = ?"));
        assertEquals("delete from `t_user`", mysql.getDeleteSql("t_user", "  "), "空白 WHERE 必须忽略");

        assertThrows(IllegalArgumentException.class, () -> mysql.getDropTableString(null),
                "表名缺失必须被拒绝");
        assertThrows(IllegalArgumentException.class, () -> mysql.getDropTableString("a b"),
                "非法表名必须被拒绝");
    }
}
