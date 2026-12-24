package com.chua.common.support.lang.datasource.ast;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AST 解析 SPI 门户测试：覆盖 sql / jsql 两种实现的语句、条件、表达式与参数化往返。
 *
 * <p>每个用例经 {@link AstParsers#parse(String, String, List)} 进入，断言自有 AST 结构、
 * 参数节点与 {@link AstSqlRenderer#render(AstStatement, List)} 回读的最终 SQL。</p>
 */
class AstParserPortalTest {

    // ==================== 门户与 sql 解析器：语句 ====================

    @Test
    void portalRegistersSqlAndJsqlParsers() {
        assertTrue(AstParsers.supports("sql"));
        assertTrue(AstParsers.supports("jsql"));
        assertTrue(AstParsers.languages().contains("SQL"));
        assertTrue(AstParsers.languages().contains("JSQL"));
        assertEquals("sql", AstParsers.of("sql").language());
        assertEquals("jsql", AstParsers.of("jsql").language());
        assertThrows(IllegalArgumentException.class, () -> AstParsers.of("unknown"));
    }

    @Test
    void sqlSelectAllWithoutWhere() {
        AstStatement.Select ast = assertSelect(AstParsers.parse("sql", "select * from user", List.of()));
        assertNull(ast.where());
        assertEquals("user", ast.table());
        assertEquals("SELECT * FROM user", AstSqlRenderer.render(ast, List.of()));
    }

    @Test
    void sqlSelectColumnsWithAliasOrderAndPaging() {
        String sql = "select id, name as display_name, count(*) as total from user "
                + "where age >= ? and name like ? order by id desc, name asc limit 10 offset 20";
        List<Object> params = List.of(18, "to%");
        AstStatement.Select ast = assertSelect(AstParsers.parse("sql", sql, params));
        assertEquals(3, ast.projections().size());
        assertEquals("display_name", ast.projections().get(1).alias());
        assertEquals("COUNT", assertInstanceOf(AstExpr.Function.class, ast.projections().get(2).expr()).name());
        assertEquals(2, ast.orderBy().size());
        assertTrue(ast.orderBy().get(0).desc());
        assertEquals(10, ast.limit());
        assertEquals(20, ast.offset());
        assertEquals("SELECT id, name AS display_name, COUNT(*) AS total FROM user "
                + "WHERE (age >= ? AND name LIKE ?) ORDER BY id DESC, name ASC LIMIT 10 OFFSET 20",
                AstSqlRenderer.render(ast, params));
    }

    @Test
    void sqlInsertUpdateDeleteRoundTripWithLiterals() {
        String insert = "insert into user (id, name, age, active, memo) values (1, 'tom', 31, true, null)";
        AstStatement.Insert insertAst = assertInstanceOf(AstStatement.Insert.class,
                AstParsers.parse("sql", insert, List.of()));
        assertEquals(5, insertAst.rows().get(0).size());
        assertEquals("INSERT INTO user (id, name, age, active, memo) VALUES (1, 'tom', 31, TRUE, NULL)",
                AstSqlRenderer.render(insertAst, List.of()));

        String update = "update user set name = 'jerry', age = 32 where id = 1";
        AstStatement.Update updateAst = assertInstanceOf(AstStatement.Update.class,
                AstParsers.parse("sql", update, List.of()));
        assertEquals(2, updateAst.assignments().size());
        assertEquals("UPDATE user SET name = 'jerry', age = 32 WHERE id = 1",
                AstSqlRenderer.render(updateAst, List.of()));

        String delete = "delete from user where id = 1";
        assertEquals("DELETE FROM user WHERE id = 1",
                AstSqlRenderer.render(AstParsers.parse("sql", delete, List.of()), List.of()));
    }

    @Test
    void sqlInsertMultiRowWithParameters() {
        String sql = "insert into user (id, name) values (?, ?), (?, ?)";
        List<Object> params = List.of(1, "tom", 2, "jerry");
        AstStatement.Insert ast = assertInstanceOf(AstStatement.Insert.class, AstParsers.parse("sql", sql, params));
        assertEquals(2, ast.rows().size());
        assertEquals(4, countParams(ast));
        assertEquals("INSERT INTO user (id, name) VALUES (?, ?), (?, ?)", AstSqlRenderer.render(ast, params));
    }

    @Test
    void sqlUpdateWithoutWhereIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> AstParsers.parse("sql", "update user set name = 'tom' where", List.of()));
    }

    @Test
    void sqlDeleteWithoutWhereAllowedAsFullTableDelete() {
        AstStatement.Delete ast = assertInstanceOf(AstStatement.Delete.class,
                AstParsers.parse("sql", "delete from user", List.of()));
        assertNull(ast.where());
        assertEquals("DELETE FROM user", AstSqlRenderer.render(ast, List.of()));
    }

    // ==================== sql 解析器：比较与逻辑 ====================

    @Test
    void sqlComparisonOperatorsKeepOperatorAndRightValue() {
        String[] ops = {"=", "<>", ">", ">=", "<", "<="};
        String[] rendered = {"=", "<>", ">", ">=", "<", "<="};
        for (int i = 0; i < ops.length; i++) {
            AstStatement.Select ast = assertSelect(AstParsers.parse("sql",
                    "select * from user where age " + ops[i] + " ?", List.of(18)));
            AstPredicate.Compare compare = assertInstanceOf(AstPredicate.Compare.class, ast.where());
            assertEquals(rendered[i], compare.op());
            assertEquals("SELECT * FROM user WHERE age " + rendered[i] + " ?",
                    AstSqlRenderer.render(ast, List.of(18)));
        }
    }

    @Test
    void sqlAndOrNotAndParenthesizedPredicates() {
        String sql = "select * from user where not (status = ? or age < ?) and enabled = ?";
        List<Object> params = List.of("DELETED", 18, true);
        AstStatement.Select ast = assertSelect(AstParsers.parse("sql", sql, params));
        AstPredicate.Logic top = assertInstanceOf(AstPredicate.Logic.class, ast.where());
        assertEquals("AND", top.op());
        assertEquals("NOT", assertInstanceOf(AstPredicate.Logic.class, top.items().get(0)).op());
        assertEquals("OR", assertInstanceOf(AstPredicate.Logic.class,
                assertInstanceOf(AstPredicate.Logic.class, top.items().get(0)).items().get(0)).op());
        assertEquals(3, countParams(ast));
        assertEquals("SELECT * FROM user WHERE ((NOT (status = ? OR age < ?)) AND enabled = ?)",
                AstSqlRenderer.render(ast, params));
    }

    @Test
    void sqlInNotEmptyAndEmptyKeepParameterNodes() {
        String sql = "select * from user where id in (?, ?) and status not in ('DELETED', 'BANNED')";
        List<Object> params = List.of(1, 2);
        AstStatement.Select ast = assertSelect(AstParsers.parse("sql", sql, params));
        AstPredicate.Logic logic = assertInstanceOf(AstPredicate.Logic.class, ast.where());
        assertTrue(assertInstanceOf(AstPredicate.In.class, logic.items().get(0)).negated() == false);
        assertTrue(assertInstanceOf(AstPredicate.In.class, logic.items().get(1)).negated());
        assertEquals(2, countParams(ast));
        assertEquals("SELECT * FROM user WHERE (id IN (?, ?) AND status NOT IN ('DELETED', 'BANNED'))",
                AstSqlRenderer.render(ast, params));

        AstStatement.Select empty = assertSelect(AstParsers.parse("sql", "select * from user where id in ()", List.of()));
        assertTrue(assertInstanceOf(AstPredicate.In.class, empty.where()).negated() == false);
    }

    @Test
    void sqlBetweenAndIsNullAndLikeVariants() {
        String sql = "select * from user where age between ? and ? and deleted_at is null "
                + "and updated_at is not null and name like ? and code not like ?";
        List<Object> params = List.of(18, 60, "to%", "%tmp%");
        AstStatement.Select ast = assertSelect(AstParsers.parse("sql", sql, params));
        assertEquals(4, countParams(ast));
        assertEquals("SELECT * FROM user WHERE ((age BETWEEN ? AND ?) AND deleted_at IS NULL "
                + "AND updated_at IS NOT NULL AND name LIKE ? AND code NOT LIKE ?)",
                AstSqlRenderer.render(ast, params));
    }

    @Test
    void sqlGroupByHavingWithParameters() {
        String sql = "select * from user where active = ? group by status having count(*) > ?";
        List<Object> params = List.of(true, 2);
        AstStatement.Select ast = assertSelect(AstParsers.parse("sql", sql, params));
        assertEquals(1, ast.groupBy().size());
        assertNotNull(ast.having());
        assertEquals(2, countParams(ast));
        assertEquals("SELECT * FROM user WHERE active = ? GROUP BY status HAVING COUNT(*) > ?",
                AstSqlRenderer.render(ast, params));
    }

    // ==================== sql 解析器：参数与字面量 ====================

    @Test
    void sqlParameterFormsAndMixedLiterals() {
        List<Object> params = List.of(18, "tom", 60);
        AstStatement.Select indexed = assertSelect(AstParsers.parse("sql",
                "select * from user where age >= ?0 and name = ?1 or age <= ?2", params));
        assertEquals(3, countParams(indexed));
        assertEquals("SELECT * FROM user WHERE ((age >= ? AND name = ?) OR age <= ?)",
                AstSqlRenderer.render(indexed, params));

        AstStatement.Select dollar = assertSelect(AstParsers.parse("sql",
                "select * from user where age >= $p0 and status = 'ACTIVE' and score > 12.5", params));
        assertEquals(1, countParams(dollar));
        assertEquals("SELECT * FROM user WHERE (age >= ? AND status = 'ACTIVE' AND score > 12.5)",
                AstSqlRenderer.render(dollar, params));

        AstStatement.Select escaped = assertSelect(AstParsers.parse("sql",
                "select * from user where name = 'it''s'", List.of()));
        assertEquals("SELECT * FROM user WHERE name = 'it''s'", AstSqlRenderer.render(escaped, List.of()));
    }

    @Test
    void sqlRejectsMissingOrOutOfRangeParameters() {
        assertThrows(IllegalArgumentException.class,
                () -> AstParsers.parse("sql", "select * from user where id = ?", List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> AstParsers.parse("sql", "select * from user where id = ?3", List.of(1, 2)));
        assertThrows(IllegalArgumentException.class, () -> AstParsers.parse("sql", "", List.of()));
        assertThrows(IllegalArgumentException.class, () -> AstParsers.parse("sql", "merge into user", List.of()));
    }

    // ==================== jsql 解析器：语句与表达式 ====================

    @Test
    void jsqlSelectComplexPredicateAndPaging() {
        String sql = "select * from user where (age >= ? or name = ?) and deleted_at is null order by id desc limit 10";
        List<Object> params = List.of(18, "tom");
        AstStatement.Select ast = assertSelect(AstParsers.parse("jsql", sql, params));
        assertEquals(2, countParams(ast));
        assertEquals("SELECT * FROM user WHERE ((age >= ? OR name = ?) AND deleted_at IS NULL) "
                + "ORDER BY id DESC LIMIT 10", AstSqlRenderer.render(ast, params));
    }

    @Test
    void jsqlInBetweenLikeIsNullNotNullAndLiterals() {
        String sql = "select * from user where id in (?, ?) and age between 18 and 60 "
                + "and name like ? and memo is not null and active = true and score > 12.5";
        List<Object> params = List.of(1, 2, "to%");
        AstStatement ast = AstParsers.parse("jsql", sql, params);
        assertEquals(3, countParams(ast));
        assertEquals("SELECT * FROM user WHERE (((((id IN (?, ?) AND (age BETWEEN 18 AND 60)) "
                + "AND name LIKE ?) AND memo IS NOT NULL) AND active = TRUE) AND score > 12.5)",
                AstSqlRenderer.render(ast, params));
    }

    @Test
    void jsqlInsertUpdateDeleteRoundTrip() {
        AstStatement.Insert insert = assertInstanceOf(AstStatement.Insert.class,
                AstParsers.parse("jsql", "insert into user (id, name) values (?, ?)", List.of(1, "tom")));
        assertEquals("INSERT INTO user (id, name) VALUES (?, ?)",
                AstSqlRenderer.render(insert, List.of(1, "tom")));

        AstStatement.Update update = assertInstanceOf(AstStatement.Update.class,
                AstParsers.parse("jsql", "update user set name = ?, age = ? where id = ?", List.of("jerry", 32, 1)));
        assertEquals("UPDATE user SET name = ?, age = ? WHERE id = ?",
                AstSqlRenderer.render(update, List.of("jerry", 32, 1)));

        AstStatement.Delete delete = assertInstanceOf(AstStatement.Delete.class,
                AstParsers.parse("jsql", "delete from user where id = ?", List.of(1)));
        assertEquals("DELETE FROM user WHERE id = ?", AstSqlRenderer.render(delete, List.of(1)));
    }

    @Test
    void jsqlRejectsMissingParametersAndUnsupportedSyntax() {
        assertThrows(IllegalArgumentException.class,
                () -> AstParsers.parse("jsql", "select * from user where id = ?", List.of()));
        assertThrows(UnsupportedOperationException.class,
                () -> AstParsers.parse("jsql", "select date_format(created_at, '%Y') from user", List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> AstParsers.parse("jsql", "select * from user where", List.of()));
    }

    // ==================== JOIN 与子查询 ====================

    @Test
    void sqlJoinRendersKindAliasAndOnCondition() {
        String sql = "select * from user u left join dept d on u.dept_id = d.id "
                + "inner join role r on u.role_id = r.id where u.active = ?";
        List<Object> params = List.of(true);
        AstStatement.Select ast = assertSelect(AstParsers.parse("sql", sql, params));
        assertEquals(2, ast.joins().size());
        assertEquals(">", ast.joins().get(0).kind());
        assertEquals("d", ast.joins().get(0).alias());
        assertEquals("<>", ast.joins().get(1).kind());
        assertEquals("SELECT * FROM user u LEFT JOIN dept d ON u.dept_id = d.id "
                + "INNER JOIN role r ON u.role_id = r.id WHERE u.active = ?",
                AstSqlRenderer.render(ast, params));
    }

    @Test
    void sqlSubQueryInExistsAndNotExists() {
        String sql = "select * from user where id in (select user_id from orders where status = ?) "
                + "and exists (select 1 from login where user_id = user.id) "
                + "and not exists (select 1 from ban where user_id = user.id)";
        List<Object> params = List.of("PAID");
        AstStatement.Select ast = assertSelect(AstParsers.parse("sql", sql, params));
        AstPredicate.Logic top = assertInstanceOf(AstPredicate.Logic.class, ast.where());
        AstPredicate.In in = assertInstanceOf(AstPredicate.In.class, top.items().get(0));
        assertInstanceOf(AstExpr.SubQuery.class, in.values());
        assertInstanceOf(AstPredicate.Exists.class, top.items().get(1));
        assertInstanceOf(AstPredicate.Exists.class, top.items().get(2));
        assertEquals(1, countParams(ast));
        assertEquals("SELECT * FROM user WHERE (id IN (SELECT user_id FROM orders WHERE status = ?) "
                + "AND EXISTS (SELECT 1 FROM login WHERE user_id = user.id) "
                + "AND NOT EXISTS (SELECT 1 FROM ban WHERE user_id = user.id))",
                AstSqlRenderer.render(ast, params));
        assertEquals(1, countParams(ast));
    }

    @Test
    void jsqlJoinAndSubQueryRoundTrip() {
        String sql = "select * from user u left join dept d on u.dept_id = d.id "
                + "where u.id in (select user_id from orders where status = ?) "
                + "and exists (select 1 from login where user_id = u.id)";
        List<Object> params = List.of("PAID");
        AstStatement.Select ast = assertSelect(AstParsers.parse("jsql", sql, params));
        assertEquals(1, ast.joins().size());
        assertEquals(">", ast.joins().get(0).kind());
        assertEquals(1, countParams(ast));
        assertEquals("SELECT * FROM user u LEFT JOIN dept d ON u.dept_id = d.id "
                + "WHERE (u.id IN (SELECT user_id FROM orders WHERE status = ?) "
                + "AND EXISTS (SELECT 1 FROM login WHERE user_id = u.id))",
                AstSqlRenderer.render(ast, params));
    }

    // ==================== 函数 ====================

    @Test
    void sqlFunctionsInProjectionWhereAndHaving() {
        String sql = "select count(*), sum(amount) as total, lower(name) from orders "
                + "where upper(status) = ? and length(name) > ? "
                + "group by lower(name) having avg(amount) >= ?";
        List<Object> params = List.of("PAID", 3, 100);
        AstStatement.Select ast = assertSelect(AstParsers.parse("sql", sql, params));
        assertEquals(3, ast.projections().size());
        assertEquals("COUNT", assertInstanceOf(AstExpr.Function.class, ast.projections().get(0).expr()).name());
        assertEquals("total", ast.projections().get(1).alias());
        assertEquals("LOWER", assertInstanceOf(AstExpr.Function.class, ast.projections().get(2).expr()).name());
        assertEquals(3, countParams(ast));
        assertEquals("SELECT COUNT(*), SUM(amount) AS total, LOWER(name) FROM orders "
                + "WHERE (UPPER(status) = ? AND LENGTH(name) > ?) "
                + "GROUP BY LOWER(name) HAVING AVG(amount) >= ?",
                AstSqlRenderer.render(ast, params));
    }

    @Test
    void sqlNestedAndScalarFunctionsWithParameters() {
        String sql = "select * from user where lower(trim(name)) = ? and abs(age - ?) <= ?";
        List<Object> params = List.of("tom", 18, 2);
        AstStatement.Select ast = assertSelect(AstParsers.parse("sql", sql, params));
        assertEquals("LOWER", assertInstanceOf(AstExpr.Function.class,
                assertInstanceOf(AstPredicate.Compare.class,
                        assertInstanceOf(AstPredicate.Logic.class, ast.where()).items().get(0)).left()).name());
        assertEquals(3, countParams(ast));
        assertEquals("SELECT * FROM user WHERE (LOWER(TRIM(name)) = ? AND ABS((age - ?)) <= ?)",
                AstSqlRenderer.render(ast, params));
    }

    @Test
    void jsqlFunctionsInProjectionWhereAndHaving() {
        String sql = "select count(*), sum(amount) as total, lower(name) from orders "
                + "where upper(status) = ? and length(name) > ? "
                + "group by lower(name) having avg(amount) >= ?";
        List<Object> params = List.of("PAID", 3, 100);
        AstStatement.Select ast = assertSelect(AstParsers.parse("jsql", sql, params));
        assertEquals(3, ast.projections().size());
        assertEquals("total", ast.projections().get(1).alias());
        assertEquals(3, countParams(ast));
        assertEquals("SELECT COUNT(*), SUM(amount) AS total, LOWER(name) FROM orders "
                + "WHERE (UPPER(status) = ? AND LENGTH(name) > ?) "
                + "GROUP BY LOWER(name) HAVING AVG(amount) >= ?",
                AstSqlRenderer.render(ast, params));
    }

    // ==================== 辅助 ====================

    /**
     * 断言为 SELECT 并返回。
     *
     * @param ast AST 语句
     * @return SELECT 节点
     */
    private static AstStatement.Select assertSelect(AstStatement ast) {
        return assertInstanceOf(AstStatement.Select.class, ast);
    }

    /**
     * 统计 AST 中参数节点数量。
     *
     * @param statement AST 语句
     * @return 参数节点数
     */
    private static int countParams(AstStatement statement) {
        return switch (statement) {
            case AstStatement.Select s -> countExprs(s.projections().stream().map(AstStatement.Projection::expr).toList())
                    + countParams(s.where()) + countParams(s.having())
                    + s.groupBy().stream().mapToInt(AstParserPortalTest::countExpr).sum();
            case AstStatement.Insert i -> i.rows().stream().flatMap(List::stream)
                    .mapToInt(AstParserPortalTest::countExpr).sum();
            case AstStatement.Update u -> u.assignments().values().stream()
                    .mapToInt(AstParserPortalTest::countExpr).sum() + countParams(u.where());
            case AstStatement.Delete d -> countParams(d.where());
        };
    }

    /**
     * 统计条件中的参数节点数量。
     *
     * @param predicate 条件
     * @return 数量
     */
    private static int countParams(AstPredicate predicate) {
        if (predicate == null) {
            return 0;
        }
        return switch (predicate) {
            case AstPredicate.Compare c -> countExpr(c.left()) + countExpr(c.right());
            case AstPredicate.In in -> countExpr(in.expr()) + countExpr(in.values());
            case AstPredicate.Between b -> countExpr(b.expr()) + countExpr(b.lower()) + countExpr(b.upper());
            case AstPredicate.IsNull n -> countExpr(n.expr());
            case AstPredicate.Logic l -> l.items().stream().mapToInt(AstParserPortalTest::countParams).sum();
            case AstPredicate.Exists e -> countParams(e.statement());
        };
    }

    /**
     * 统计表达式列表中的参数节点数量。
     *
     * @param exprs 表达式列表
     * @return 数量
     */
    private static int countExprs(List<AstExpr> exprs) {
        return exprs.stream().mapToInt(AstParserPortalTest::countExpr).sum();
    }

    /**
     * 统计表达式中的参数节点数量。
     *
     * @param expr 表达式
     * @return 数量
     */
    private static int countExpr(AstExpr expr) {
        if (expr instanceof AstExpr.Parameter) {
            return 1;
        }
        if (expr instanceof AstExpr.Function f) {
            return countExprs(f.args());
        }
        if (expr instanceof AstExpr.SubQuery sub) {
            return countParams(sub.statement());
        }
        if (expr instanceof AstExpr.Binary b) {
            return countExpr(b.left()) + countExpr(b.right());
        }
        return 0;
    }
}
