package com.chua.common.support.lang.ast;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ExpressionParser} 门户测试：四家方言解析器真实往返。
 *
 * <p>门户入口 = {@code ServiceProvider.of(ExpressionParser.class).getExtension(name)}；
 * 注册 expr/sql/cypher/lucene 四家。断言落在业务结论：根节点类型/运算符、
 * 子节点列与值、{@code generate(parse(x))} 收敛、空白/null/残缺表达式显式拒绝、
 * 未知类型返回 null。不测实现类内部。</p>
 */
class ExpressionParserTest {

    private static ExpressionParser parser(String name) {
        ExpressionParser parser = ServiceProvider.of(ExpressionParser.class).getExtension(name);
        assertNotNull(parser, name + " 实现必须已注册");
        return parser;
    }

    @Test
    void allFourDialectsAreRegistered() {
        Set<String> names = ServiceProvider.of(ExpressionParser.class).getExtensions();
        for (String expected : new String[]{"EXPR", "SQL", "CYPHER", "LUCENE"}) {
            assertTrue(names.contains(expected), "注册表必须含 " + expected + "，实际 " + names);
        }
        assertEquals("expr", parser("expr").type());
        assertEquals("sql", parser("sql").type());
        assertEquals("cypher", parser("cypher").type());
        assertEquals("lucene", parser("lucene").type());
        assertNull(ServiceProvider.of(ExpressionParser.class).getExtension("no-such-dialect"),
                "未知类型必须返回 null");
    }

    @Test
    void exprParsesLogicAndCompareAndRegenerates() {
        ExpressionParser expr = parser("expr");
        BTreeNode tree = expr.parse("age > 18 AND status == 'active'");
        assertEquals(BTreeNode.Type.LOGIC, tree.getType());
        assertTrue(tree.isAnd(), "根节点必须是 AND");
        assertEquals(BTreeNode.Type.COMPARE, tree.getLeft().getType());
        assertEquals(">", tree.getLeft().getOperator());
        assertEquals("age", tree.getLeft().getLeft().getOperator());
        assertEquals("18", String.valueOf(tree.getLeft().getRight().getValue()));
        String generated = expr.generate(tree);
        assertTrue(generated.contains("age > 18") && generated.contains("status"), "回生成必须含两端条件: " + generated);
        // 往返收敛：再解析回生成文本仍可解析且根类型不变
        assertEquals(BTreeNode.Type.LOGIC, expr.parse(generated).getType());
    }

    @Test
    void exprParsesLikeInBetweenAndIsNull() {
        ExpressionParser expr = parser("expr");
        BTreeNode like = expr.parse("name LIKE '%test%' OR id IN (1, 2, 3)");
        assertTrue(like.isOr(), "LIKE/IN 组合根节点必须是 OR，实际 " + like.getOperator());
        BTreeNode between = expr.parse("age BETWEEN 18 AND 65");
        assertEquals(BTreeNode.Type.COMPARE, between.getType());
        assertEquals("BETWEEN", between.getOperator());
        assertTrue(expr.generate(between).contains("BETWEEN 18 AND 65"));
        BTreeNode isNull = expr.parse("deleted_at IS NULL");
        assertEquals("IS NULL", isNull.getOperator());
        assertTrue(expr.generate(isNull).contains("IS NULL"));
    }

    @Test
    void exprParsesNotAndParenthesizedOr() {
        ExpressionParser expr = parser("expr");
        BTreeNode tree = expr.parse("NOT disabled AND (role = 'admin' OR role = 'super')");
        assertTrue(tree.isAnd());
        assertEquals(BTreeNode.Type.NOT, tree.getLeft().getType());
        assertTrue(tree.getRight().isOr(), "括号内必须是 OR");
        assertEquals("admin", String.valueOf(tree.getRight().getLeft().getRight().getValue()));
    }

    @Test
    void sqlAndCypherAndLuceneParseTheirDialects() {
        ExpressionParser sql = parser("sql");
        BTreeNode sqlTree = sql.parse("age > 18 AND status = 'active'");
        assertTrue(sqlTree.isAnd());
        assertTrue(sql.generate(sqlTree).contains("status = 'active'"), "SQL 回生成必须含等值条件");

        ExpressionParser cypher = parser("cypher");
        BTreeNode cypherTree = cypher.parse("n.age > 18 AND n.status = 'active'");
        assertTrue(cypherTree.isAnd());
        assertTrue(cypher.generate(cypherTree).contains("n.age"), "Cypher 回生成必须保留节点前缀");

        ExpressionParser lucene = parser("lucene");
        BTreeNode luceneTree = lucene.parse("title:hello AND body:world");
        assertTrue(luceneTree.isAnd());
        String luceneGenerated = lucene.generate(luceneTree);
        assertTrue(luceneGenerated.contains("title:hello") && luceneGenerated.contains("body:world"),
                "Lucene 回生成必须含两端字段条件: " + luceneGenerated);
    }

    @Test
    void blankNullAndTruncatedExpressionsAreRejected() {
        ExpressionParser expr = parser("expr");
        assertThrows(IllegalArgumentException.class, () -> expr.parse("  "), "空白表达式必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> expr.parse(null), "null 表达式必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> expr.parse("age >"), "残缺表达式必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> parser("sql").parse("age >"),
                "SQL 方言残缺表达式同样必须拒绝");
    }
}
