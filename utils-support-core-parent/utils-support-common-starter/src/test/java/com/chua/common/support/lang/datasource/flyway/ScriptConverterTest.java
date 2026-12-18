package com.chua.common.support.lang.datasource.flyway;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ScriptConverter} 门户测试：MySQL 脚本迁移到其它方言的真实改写语义。
 *
 * <p>门户口径：调用方只经 {@link ScriptConverter#getExtension(String)} /
 * {@link ScriptConverter#convert(String, String)} / {@link ScriptConverter#convertAll(List, String)}
 * 使用，因此断言全部落在门户入口，不为 DefaultScriptConverter / H2ScriptConverter 等实现类建测试。</p>
 *
 * <p>输入形态按 {@code SHOW CREATE TABLE} 的真实输出（每列一行、列尾 {@code COMMENT 'x'}、
 * 表尾 {@code ENGINE=...}），因为转换器按行处理列注释。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ScriptConverterTest {

    /**
     * 多行 MySQL DDL，与 {@code SHOW CREATE TABLE} 输出同形。
     */
    private static final String MYSQL_DDL = "CREATE TABLE `t_user` (\n"
            + "  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',\n"
            + "  `name` VARCHAR(64) DEFAULT '' COMMENT '名称',\n"
            + "  `gmt` DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',\n"
            + "  PRIMARY KEY (`id`),\n"
            + "  KEY `idx_name` (`name`) USING BTREE\n"
            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 ROW_FORMAT=DYNAMIC COMMENT='用户表'";

    /**
     * 能力声明与 SPI 取用：任何非空协议都支持，空协议取不到转换器。
     */
    @Test
    void supportsAnyProtocolAndExtensionLookup() {
        ScriptConverter converter = ScriptConverter.getExtension("h2");
        assertNotNull(converter, "h2 必须能取到转换器");
        assertTrue(converter.supports("h2"));
        assertTrue(converter.supports("postgresql"));
        assertFalse(converter.supports(null), "空协议不属于任何目标库");

        assertNull(ScriptConverter.getExtension(null));
        assertNull(ScriptConverter.getExtension("   "));

        Set<String> names = ServiceProvider.of(ScriptConverter.class).getExtensions();
        assertFalse(names.isEmpty(), "至少必须注册默认转换器");
        assertTrue(names.stream().anyMatch(n -> n.equalsIgnoreCase("default")),
                "默认实现必须登记为 default，实际 " + names);
    }

    /**
     * MySQL 系原样返回：脚本本身就是 MySQL 风格，迁移到 MySQL 不应改写任何字符。
     */
    @Test
    void mysqlAndMariadbPassThroughUnchanged() {
        for (String protocol : new String[]{"mysql", "mariadb"}) {
            ScriptConverter converter = ScriptConverter.getExtension(protocol);
            assertNotNull(converter);
            assertEquals(MYSQL_DDL, converter.convert(MYSQL_DDL, protocol),
                    protocol + " 必须原样返回 DDL");
            String alter = "ALTER TABLE `t_user` ADD COLUMN `age` INT DEFAULT 0 COMMENT '年龄'";
            assertEquals(alter, converter.convert(alter, protocol),
                    protocol + " 必须原样返回 ALTER");
            assertEquals("INSERT INTO `t_user` (`name`) VALUES (NOW())",
                    converter.convert("INSERT INTO `t_user` (`name`) VALUES (NOW())", protocol));
        }
    }

    /**
     * MySQL 专属语句在其它目标库必须整条丢弃（返回 null），而不是原样执行失败。
     */
    @Test
    void mysqlOnlyStatementsAreDroppedForOtherTargets() {
        ScriptConverter converter = ScriptConverter.getExtension("h2");
        assertNotNull(converter);
        for (String sql : new String[]{"SET NAMES utf8mb4", "SET FOREIGN_KEY_CHECKS = 0",
                "SET @v = 1", "PREPARE stmt FROM @v", "EXECUTE stmt", "DEALLOCATE PREPARE stmt"}) {
            assertNull(converter.convert(sql, "h2"), "必须丢弃 MySQL 专属语句: " + sql);
        }
    }

    /**
     * 自引用 DELETE 统一加派生表：MySQL 本身也不允许在 FROM 子查询里引用被修改的表。
     */
    @Test
    void selfReferencingDeleteGetsDerivedTable() {
        String sql = "DELETE FROM `t_user` WHERE `id` IN (SELECT `id` FROM `t_user` WHERE `age` > 1)";
        for (String protocol : new String[]{"mysql", "h2", "postgresql", "oracle", "sqlserver", "sqlite"}) {
            ScriptConverter converter = ScriptConverter.getExtension(protocol);
            assertNotNull(converter);
            String out = converter.convert(sql, protocol);
            assertNotNull(out);
            assertTrue(out.contains("_selfref"), protocol + " 必须加派生表别名: " + out);
            assertTrue(out.contains("FROM t_user"), protocol + " 外层表名不得再被引用符包裹: " + out);
            assertTrue(out.contains("WHERE `id` IN (SELECT * FROM ("),
                    protocol + " 子查询必须改为 SELECT * FROM (派生表): " + out);
        }
    }

    /**
     * CREATE TABLE 迁移：剥离 MySQL 专属尾属性与列注释、丢弃行内索引、改写自增关键字。
     */
    @Test
    void createTableStripsMysqlSpecificsAndRewritesIdentity() {
        ScriptConverter h2 = ScriptConverter.getExtension("h2");
        assertNotNull(h2);
        String out = h2.convert(MYSQL_DDL, "h2");
        assertNotNull(out);

        assertFalse(out.contains("ENGINE"), "必须剥离 ENGINE: " + out);
        assertFalse(out.contains("CHARSET"), "必须剥离 CHARSET: " + out);
        assertFalse(out.contains("ROW_FORMAT"), "必须剥离 ROW_FORMAT: " + out);
        assertFalse(out.contains("COMMENT"), "必须剥离表/列 COMMENT: " + out);
        assertFalse(out.contains("USING BTREE"), "必须丢弃行内索引: " + out);
        assertFalse(out.contains("KEY `idx_name`"), "必须丢弃行内索引: " + out);

        assertFalse(out.contains("AUTO_INCREMENT"), "必须改写自增关键字: " + out);
        assertTrue(out.contains("GENERATED BY DEFAULT AS IDENTITY"), "H2 自增应改为 IDENTITY: " + out);
        assertTrue(out.contains("PRIMARY KEY (`id`)"), "主键必须保留: " + out);
        assertTrue(out.contains("`name` VARCHAR(64) DEFAULT ''"), "列定义必须保留: " + out);

        assertEquals(MYSQL_DDL.length() > out.length(), true, "迁移后语句应更短（去掉专属属性）");
    }

    /**
     * 自增关键字按目标库改写：SQL Server 用 IDENTITY(1,1)，SQLite 直接去掉。
     */
    @Test
    void identityKeywordFollowsVendor() {
        ScriptConverter sqlserver = ScriptConverter.getExtension("sqlserver");
        assertNotNull(sqlserver);
        String tsql = sqlserver.convert(MYSQL_DDL, "sqlserver");
        assertNotNull(tsql);
        assertTrue(tsql.contains("IDENTITY(1,1)"), "SQL Server 自增必须是 IDENTITY(1,1): " + tsql);
        assertFalse(tsql.contains("AUTO_INCREMENT"));
        assertTrue(tsql.contains("DATETIME2"), "SQL Server 的 DATETIME 应映射为 DATETIME2: " + tsql);

        ScriptConverter sqlite = ScriptConverter.getExtension("sqlite");
        assertNotNull(sqlite);
        String lite = sqlite.convert(MYSQL_DDL, "sqlite");
        assertNotNull(lite);
        assertFalse(lite.contains("AUTO_INCREMENT"), "SQLite 必须去掉自增关键字: " + lite);
        assertFalse(lite.contains("GENERATED BY DEFAULT AS IDENTITY"),
                "SQLite 不应引入 IDENTITY: " + lite);
        assertTrue(lite.contains("`id` BIGINT NOT NULL"), "列定义必须保留: " + lite);
    }

    /**
     * 类型与函数映射：DATETIME→TIMESTAMP（PG/Oracle）、NOW()→CURRENT_TIMESTAMP / SYSDATE。
     */
    @Test
    void typeAndFunctionMappingFollowsVendor() {
        ScriptConverter postgres = ScriptConverter.getExtension("postgresql");
        assertNotNull(postgres);
        String pg = postgres.convert(MYSQL_DDL, "postgresql");
        assertNotNull(pg);
        assertTrue(pg.contains("`gmt` TIMESTAMP"), "PostgreSQL 的 DATETIME 应映射为 TIMESTAMP: " + pg);
        assertEquals("INSERT INTO `t_user` (`name`) VALUES (CURRENT_TIMESTAMP)",
                postgres.convert("INSERT INTO `t_user` (`name`) VALUES (NOW())", "postgresql"));

        ScriptConverter oracle = ScriptConverter.getExtension("oracle");
        assertNotNull(oracle);
        assertEquals("INSERT INTO `t_user` (`name`) VALUES (SYSDATE)",
                oracle.convert("INSERT INTO `t_user` (`name`) VALUES (NOW())", "oracle"));

        ScriptConverter mysql = ScriptConverter.getExtension("mysql");
        assertNotNull(mysql);
        assertEquals("INSERT INTO `t_user` (`name`) VALUES (NOW())",
                mysql.convert("INSERT INTO `t_user` (`name`) VALUES (NOW())", "mysql"),
                "MySQL 不应改写 NOW()");
    }

    /**
     * ALTER TABLE 迁移：只剥列注释，不动列类型与默认值。
     */
    @Test
    void alterTableStripsColumnCommentOnly() {
        String alter = "ALTER TABLE `t_user` ADD COLUMN `age` INT DEFAULT 0 COMMENT '年龄'";
        ScriptConverter h2 = ScriptConverter.getExtension("h2");
        assertNotNull(h2);

        String out = h2.convert(alter, "h2");
        assertEquals("ALTER TABLE `t_user` ADD COLUMN `age` INT DEFAULT 0", out,
                "必须只剥注释、保留类型与默认值");
    }

    /**
     * 可移植补列：{@code ADD COLUMN IF NOT EXISTS} 在 MySQL 侧必须剥掉
     * （MySQL 8 直接 1064；MariaDB / H2 / PostgreSQL 原生支持，保留）。
     */
    @Test
    void addColumnIfNotExistsIsStrippedForMysqlOnly() {
        String alter = "ALTER TABLE `t_user` ADD COLUMN IF NOT EXISTS `age` INT DEFAULT 0 COMMENT '年龄'";
        ScriptConverter mysql = ScriptConverter.getExtension("mysql");
        assertNotNull(mysql);
        assertEquals("ALTER TABLE `t_user` ADD COLUMN `age` INT DEFAULT 0 COMMENT '年龄'",
                mysql.convert(alter, "mysql"), "MySQL 8 不接受 IF NOT EXISTS，必须剥掉");

        ScriptConverter h2 = ScriptConverter.getExtension("h2");
        assertNotNull(h2);
        String h2Out = h2.convert(alter, "h2");
        assertTrue(h2Out.contains("ADD COLUMN IF NOT EXISTS"), "H2 原生支持，应保留：" + h2Out);

        // 列定义里出现同样的文字不能被误剥
        String tricky = "ALTER TABLE `t` ADD COLUMN IF NOT EXISTS `c` INT COMMENT 'flag IF NOT EXISTS in comment'";
        assertEquals("ALTER TABLE `t` ADD COLUMN `c` INT COMMENT 'flag IF NOT EXISTS in comment'",
                mysql.convert(tricky, "mysql"));

        // 多列一次补：每一列都要剥
        String multi = "ALTER TABLE `t` ADD COLUMN IF NOT EXISTS `a` INT, ADD COLUMN IF NOT EXISTS `b` INT";
        assertEquals("ALTER TABLE `t` ADD COLUMN `a` INT, ADD COLUMN `b` INT",
                mysql.convert(multi, "mysql"));
    }

    /**
     * 可移植索引：{@code CREATE [UNIQUE] INDEX IF NOT EXISTS} / {@code DROP INDEX IF EXISTS}
     * 在 MySQL 侧必须剥掉（MySQL 8 直接语法错），H2 等方言保留。
     */
    @Test
    void indexIfNotExistsIsStrippedForMysqlOnly() {
        ScriptConverter mysql = ScriptConverter.getExtension("mysql");
        assertNotNull(mysql);
        assertEquals("CREATE INDEX idx_a ON t (c)",
                mysql.convert("CREATE INDEX IF NOT EXISTS idx_a ON t (c)", "mysql"));
        assertEquals("CREATE UNIQUE INDEX idx_b ON t (c)",
                mysql.convert("CREATE UNIQUE INDEX IF NOT EXISTS idx_b ON t (c)", "mysql"));
        assertEquals("DROP INDEX idx_a ON t",
                mysql.convert("DROP INDEX IF EXISTS idx_a ON t", "mysql"));

        ScriptConverter h2 = ScriptConverter.getExtension("h2");
        assertNotNull(h2);
        assertTrue(h2.convert("CREATE INDEX IF NOT EXISTS idx_a ON t (c)", "h2")
                .contains("IF NOT EXISTS"), "H2 原生支持，应保留");
    }

    /**
     * 批量转换：null / 空白语句与「被丢弃的语句」都不进结果，且顺序保持。
     */
    @Test
    void convertAllDropsBlankAndDiscardedStatements() {
        ScriptConverter converter = ScriptConverter.getExtension("h2");
        assertNotNull(converter);

        List<String> input = Arrays.asList(
                "SET NAMES utf8mb4",
                "CREATE TABLE `a` (`x` INT)",
                null,
                "  ",
                "SET @v = 1",
                "ALTER TABLE `a` ADD COLUMN `y` INT");
        List<String> out = converter.convertAll(input, "h2");

        assertEquals(2, out.size(), "只剩 1 条 CREATE 与 1 条 ALTER，实际 " + out);
        assertTrue(out.get(0).startsWith("CREATE TABLE"), "顺序必须保持，实际 " + out);
        assertTrue(out.get(1).startsWith("ALTER TABLE"), "顺序必须保持，实际 " + out);
        assertFalse(out.contains(null));
    }

    /**
     * 空输入边界：空语句原样返回、空协议原样返回、null 语句返回 null。
     */
    @Test
    void blankInputsAreReturnedAsIs() {
        ScriptConverter converter = ScriptConverter.getExtension("h2");
        assertNotNull(converter);

        assertEquals("", converter.convert("", "h2"));
        assertEquals("   ", converter.convert("   ", "h2"));
        assertNull(converter.convert(null, "h2"));

        String sql = "CREATE TABLE `a` (`x` INT)";
        assertSame(sql, converter.convert(sql, null), "空协议不得改写语句");
        assertTrue(converter.convertAll(List.of(), "h2").isEmpty());
    }
}
