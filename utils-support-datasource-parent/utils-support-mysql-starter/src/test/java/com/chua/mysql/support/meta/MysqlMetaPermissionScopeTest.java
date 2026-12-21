package com.chua.mysql.support.meta;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
/**
 * MySQL 权限作用域门禁测试。
 *
 * <p><b>为什么必须有这一组</b>：{@code MysqlMetaPermission} 曾把
 * {@link com.chua.common.support.lang.datasource.meta.MetaPermission#onTable(String)} /
 * {@code onColumn} 记下来却从不使用，{@code grant().execute()} 恒发 {@code ON *.*}——
 * 调用方以为授了表级/列级权限，<strong>实际授的是全局权限</strong>。这是过度授权，
 * 而且因为没有任何测试与调用方，长期无人发现。本测试把作用域拼接固定下来，
 * 使「表级被升级成全局」不可能再静默回归。</p>
 *
 * <p>无需数据库：只断言拼装结果（真实链路需 MySQL 实例，属集成测试范畴）。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
class MysqlMetaPermissionScopeTest {

    /**
     * 未指定表时必须仍是全局 {@code *.*}（这是唯一的「全局」路径）。
     */
    @Test
    void nullTableStaysGlobal() {
        assertEquals("*.*", MysqlMetaPermission.onClause("shop", null),
                "未指定表时才是全局授权");
    }

    /**
     * 指定表时必须是 {@code `db`.`table`}，绝不能退化成 {@code *.*}。
     */
    @Test
    void tableScopeIsQualified() {
        assertEquals("`shop`.`orders`", MysqlMetaPermission.onClause("shop", "orders"),
                "**作用域核心断言**：指定表必须下发到该表，不能升级成全局");
    }

    /**
     * 标识符里的反引号必须加倍，否则能被提前闭合、拼出任意尾巴。
     */
    @Test
    void identifierQuoteIsEscaped() {
        assertEquals("`a``b`", MysqlMetaPermission.onClause("db", "a`b")
                        .substring(MysqlMetaPermission.onClause("db", "a`b").lastIndexOf('.') + 1),
                "标识符内的反引号必须加倍转义");
    }

    /**
     * 列级授权必须给每个权限名补列清单。
     */
    @Test
    void columnScopeAppendsColumns() {
        assertEquals("SELECT (`salary`), UPDATE (`salary`)",
                MysqlMetaPermission.privilegeWithColumns("SELECT, UPDATE", "salary"),
                "列级授权必须把列清单附加到每个权限名后");
    }

    /**
     * 列级 + ALL 在 MySQL 语法上不成立，必须显式拒绝而不是拼出非法语句。
     */
    @Test
    void columnScopeRejectsAll() {
        assertThrows(UnsupportedOperationException.class,
                () -> MysqlMetaPermission.privilegeWithColumns("ALL", "salary"),
                "列级 + ALL 必须显式拒绝");
    }

    /**
     * 标识符引用会把注入尾巴整体包进同一个标识符，不会拼出第二条 {@code ON} 子句。
     */
    @Test
    void injectionPayloadStaysInsideIdentifier() {
        String clause = MysqlMetaPermission.onClause("db", "t` ON *.* TO evil --");
        assertEquals("`db`.`t`` ON *.* TO evil --`", clause,
                "反引号加倍后整段成为单个标识符，注入尾巴无法闭合标识符");
        // 结构判定：整体必须是 `db`.`<任意，内部反引号成对>`
        assertTrue(clause.matches("^`db`\\.`(?:[^`]|``)+`$"),
                "拼装结果必须整体是一个引用标识符，注入尾巴不得逃出：实际 " + clause);
    }
}
