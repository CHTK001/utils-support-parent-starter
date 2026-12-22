package com.chua.datasource.support.meta;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 外键实现的纯拼装门禁（不连库）。
 *
 * <p><b>为什么要这组</b>：{@code JdbcMetaForeignKey} 会覆盖 H2 / SQLite / DuckDB 三套库，
 * 其中后两者<strong>只能在建表时内联声明外键</strong>、既不支持 {@code ALTER TABLE ADD CONSTRAINT}
 * 也不支持 {@code DROP CONSTRAINT}。若只测 H2，这两个库会在运行期才暴露失败。
 * 这里用不依赖具体库的方式锁住两条约定：</p>
 * <ul>
 *   <li>引用动作白名单（{@code CASCADE / SET NULL / SET DEFAULT / RESTRICT / NO ACTION}）；</li>
 *   <li>JDBC 规则码到 SQL 关键字的映射方向正确。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.52
 */
class JdbcMetaForeignKeyRulesTest {

    /**
     * 引用动作白名单：合法值原样（规范化为大写、压缩空白），非法值拒绝。
     */
    @Test
    void referenceActionsAreValidated() {
        assertEquals("CASCADE", JdbcMetaForeignKey.checkRule("cascade"));
        assertEquals("SET NULL", JdbcMetaForeignKey.checkRule("  set   null  "));
        assertEquals("NO ACTION", JdbcMetaForeignKey.checkRule("no action"));
        assertEquals("RESTRICT", JdbcMetaForeignKey.checkRule("RESTRICT"));
        assertEquals("SET DEFAULT", JdbcMetaForeignKey.checkRule("set default"));
        assertThrows(IllegalArgumentException.class, () -> JdbcMetaForeignKey.checkRule("DELETE CASCADE"),
                "带语句的输入必须被拒（白名单只认单个动作关键字）");
        assertThrows(IllegalArgumentException.class, () -> JdbcMetaForeignKey.checkRule(""),
                "空串必须被拒");
        assertThrows(IllegalArgumentException.class, () -> JdbcMetaForeignKey.checkRule(null),
                "null 必须被拒");
    }

    /**
     * JDBC 规则码映射：必须是「码 → 关键字」的正确方向。
     *
     * <p>这段容易写错方向（把关键字当码值去查找），断言用真实常量值锁定。</p>
     */
    @Test
    void jdbcRuleCodesMapToKeywords() {
        assertEquals("CASCADE", JdbcMetaForeignKey.ruleName(java.sql.DatabaseMetaData.importedKeyCascade));
        assertEquals("SET NULL", JdbcMetaForeignKey.ruleName(java.sql.DatabaseMetaData.importedKeySetNull));
        assertEquals("SET DEFAULT", JdbcMetaForeignKey.ruleName(java.sql.DatabaseMetaData.importedKeySetDefault));
        assertEquals("RESTRICT", JdbcMetaForeignKey.ruleName(java.sql.DatabaseMetaData.importedKeyRestrict));
        assertEquals("NO ACTION", JdbcMetaForeignKey.ruleName(java.sql.DatabaseMetaData.importedKeyNoAction),
                "NO ACTION 是缺省值，不能被翻译成别的关键字");
        assertEquals("NO ACTION", JdbcMetaForeignKey.ruleName(-1), "未知码必须回落到 NO ACTION");
    }

    /**
     * 类必须对外暴露「按外键名构造」的入口，且与「按表名构造」签名不同。
     *
     * <p>这是防回归：{@code MetaData#fk(String)} 传的是外键名，若被当成表名传给
     * {@code onTable} 语义，{@code list()} 会被过滤成空。两者必须能区分。</p>
     */
    @Test
    void nameBasedConstructorIsDistinctFromTableConstructor() throws Exception {
        java.lang.reflect.Constructor<JdbcMetaForeignKey> byTable =
                JdbcMetaForeignKey.class.getDeclaredConstructor(
                        AbstractMetaData.class,
                        com.chua.common.support.lang.datasource.engine.Engine.class, String.class);
        java.lang.reflect.Constructor<JdbcMetaForeignKey> byName =
                JdbcMetaForeignKey.class.getDeclaredConstructor(
                        AbstractMetaData.class,
                        com.chua.common.support.lang.datasource.engine.Engine.class,
                        String.class, boolean.class);
        assertNotNull(byTable, "必须有按表名构造的入口");
        assertNotNull(byName, "必须有按外键名构造的入口");
        assertTrue(byTable.getParameterCount() != byName.getParameterCount(),
                "两个构造器参数个数必须不同，否则调用方无从区分语义");
    }
}
