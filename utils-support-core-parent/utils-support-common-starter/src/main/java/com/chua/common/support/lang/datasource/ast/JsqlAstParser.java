package com.chua.common.support.lang.datasource.ast;

import com.chua.common.support.spi.annotations.Spi;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.JdbcParameter;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ExpressionList;
import net.sf.jsqlparser.expression.operators.relational.GreaterThan;
import net.sf.jsqlparser.expression.operators.relational.GreaterThanEquals;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.MinorThan;
import net.sf.jsqlparser.expression.operators.relational.MinorThanEquals;
import net.sf.jsqlparser.expression.operators.relational.NotEqualsTo;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.update.Update;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于 JSqlParser 5.4 的 SQL AST 解析器（SPI 别名 {@code jsql}，作为复杂 SQL 默认实现）。
 *
 * <p>把 JSqlParser 语法树转为自有轻量 AST：参数占位（{@code ?} / {@code $pN}）保留为
 * {@link AstExpr.Parameter}，不做字面量代回；不支持的语法显式拒绝。</p>
 *
 * @author CH
 * @since 4.0.0.56
 */
@Spi("jsql")
public class JsqlAstParser implements AstParser {

    @Override
    public String language() {
        return "jsql";
    }

    @Override
    public AstStatement parse(String statement, List<Object> parameters) {
        if (statement == null || statement.isBlank()) {
            throw new IllegalArgumentException("SQL 不能为空");
        }
        List<Object> params = parameters == null ? List.of() : parameters;
        try {
            Statement parsed = CCJSqlParserUtil.parse(statement);
            return convert(parsed, params);
        } catch (JSQLParserException e) {
            throw new IllegalArgumentException("SQL 解析失败: " + e.getMessage(), e);
        }
    }

    /**
     * JSqlParser 语句 → 自有 AST。
     *
     * @param statement 语句
     * @param params    参数
     * @return 自有 AST
     */
    private static AstStatement convert(Statement statement, List<Object> params) {
        if (statement instanceof Select select) {
            if (!(select.getSelectBody() instanceof PlainSelect plain)) {
                throw new UnsupportedOperationException("只支持简单 SELECT（不支持 UNION/集合运算）");
            }
            return convertSelect(plain, params);
        }
        if (statement instanceof Insert insert) {
            return convertInsert(insert, params);
        }
        if (statement instanceof Update update) {
            return convertUpdate(update, params);
        }
        if (statement instanceof Delete delete) {
            AstPredicate where = convertPredicate(delete.getWhere(), params);
            return new AstStatement.Delete(plainName(delete.getTable().getName()), where);
        }
        throw new UnsupportedOperationException("不支持的 SQL 语句: " + statement.getClass().getSimpleName());
    }

    /**
     * 转换 SELECT。
     *
     * @param plain  PlainSelect
     * @param params 参数
     * @return 自有 AST
     */
    private static AstStatement.Select convertSelect(PlainSelect plain, List<Object> params) {
        List<AstStatement.Projection> projections = new ArrayList<>();
        for (SelectItem<?> item : plain.getSelectItems()) {
            projections.add(new AstStatement.Projection(convertExpr(item.getExpression(), params),
                    item.getAliasName()));
        }
        List<AstStatement.Join> joins = new ArrayList<>();
        if (plain.getJoins() != null) {
            for (var join : plain.getJoins()) {
                String kind = join.isLeft() ? ">" : join.isRight() ? "<"
                        : join.isFull() ? "><" : "<>";
                String joinedTable;
                String joinedAlias = null;
                if (join.getRightItem() instanceof net.sf.jsqlparser.schema.Table table) {
                    joinedTable = plainName(table.getName());
                    joinedAlias = table.getAlias() == null ? null : plainName(table.getAlias().getName());
                } else {
                    joinedTable = plainName(join.getRightItem().toString());
                }
                joins.add(new AstStatement.Join(kind, joinedTable, joinedAlias,
                        convertPredicate(join.getOnExpression(), params)));
            }
        }
        String fromTable = plain.getFromItem() instanceof net.sf.jsqlparser.schema.Table table
                ? plainName(table.getName()) : plainName(plain.getFromItem().toString());
        String fromAlias = plain.getFromItem() instanceof net.sf.jsqlparser.schema.Table table
                && table.getAlias() != null ? plainName(table.getAlias().getName()) : null;
        AstPredicate where = convertPredicate(plain.getWhere(), params);
        List<AstStatement.Order> orderBy = new ArrayList<>();
        if (plain.getOrderByElements() != null) {
            for (var order : plain.getOrderByElements()) {
                Expression expr = order.getExpression();
                if (!(expr instanceof net.sf.jsqlparser.schema.Column col)) {
                    throw new UnsupportedOperationException("ORDER BY 仅支持列: " + expr);
                }
                orderBy.add(new AstStatement.Order(new AstExpr.Column(
                        col.getTable() == null ? null : plainName(col.getTable().getName()),
                        plainName(col.getColumnName())), !order.isAsc()));
            }
        }
        int limit = 0;
        int offset = 0;
        if (plain.getLimit() != null) {
            if (plain.getLimit().getRowCount() instanceof LongValue rowCount) {
                limit = (int) rowCount.getValue();
            }
            if (plain.getLimit().getOffset() instanceof LongValue offsetValue) {
                offset = (int) offsetValue.getValue();
            }
        }
        List<AstExpr> groupBy = new ArrayList<>();
        if (plain.getGroupBy() != null && plain.getGroupBy().getGroupByExpressions() != null) {
            for (Expression expr : plain.getGroupBy().getGroupByExpressions().getExpressions()) {
                groupBy.add(convertExpr(expr, params));
            }
        }
        return new AstStatement.Select(fromTable, fromAlias,
                projections, joins, where, groupBy, convertPredicate(plain.getHaving(), params),
                orderBy, limit, offset);
    }

    /**
     * 转换 INSERT。
     *
     * @param insert INSERT
     * @param params 参数
     * @return 自有 AST
     */
    private static AstStatement.Insert convertInsert(Insert insert, List<Object> params) {
        List<String> columns = new ArrayList<>();
        if (insert.getColumns() != null) {
            for (var column : insert.getColumns()) {
                columns.add(plainName(column.getColumnName()));
            }
        }
        List<List<AstExpr>> rows = new ArrayList<>();
        net.sf.jsqlparser.statement.select.Values values = insert.getValues();
        if (values != null && values.getExpressions() != null) {
            List<AstExpr> row = new ArrayList<>();
            for (Expression expression : values.getExpressions().getExpressions()) {
                row.add(convertExpr(expression, params));
            }
            rows.add(row);
        } else {
            throw new UnsupportedOperationException("INSERT 仅支持 VALUES 列表");
        }
        return new AstStatement.Insert(plainName(insert.getTable().getName()), columns, rows);
    }

    /**
     * 转换 UPDATE。
     *
     * @param update UPDATE
     * @param params 参数
     * @return 自有 AST
     */
    private static AstStatement.Update convertUpdate(Update update, List<Object> params) {
        Map<String, AstExpr> assignments = new LinkedHashMap<>();
        if (update.getUpdateSets() != null && !update.getUpdateSets().isEmpty()) {
            for (var set : update.getUpdateSets()) {
                if (set.getColumns() == null || set.getValues() == null
                        || set.getColumns().size() != set.getValues().size()) {
                    throw new UnsupportedOperationException("UPDATE SET 列与值数量不一致");
                }
                for (int i = 0; i < set.getColumns().size(); i++) {
                    assignments.put(plainName(set.getColumns().get(i).getColumnName()),
                            convertExpr(set.getValues().get(i), params));
                }
            }
        } else if (update.getColumns() != null && update.getExpressions() != null) {
            for (int i = 0; i < update.getColumns().size(); i++) {
                assignments.put(plainName(update.getColumns().get(i).getColumnName()),
                        convertExpr(update.getExpressions().get(i), params));
            }
        }
        AstPredicate where = convertPredicate(update.getWhere(), params);
        return new AstStatement.Update(plainName(update.getTable().getName()), assignments, where);
    }

    /**
     * 转换条件表达式。
     *
     * @param expression 表达式
     * @param params     参数
     * @return 自有条件节点
     */
    private static AstPredicate convertPredicate(Expression expression, List<Object> params) {
        if (expression == null) {
            return null;
        }
        if (expression instanceof AndExpression and) {
            return new AstPredicate.Logic("AND", List.of(
                    convertPredicate(and.getLeftExpression(), params),
                    convertPredicate(and.getRightExpression(), params)));
        }
        if (expression instanceof OrExpression or) {
            return new AstPredicate.Logic("OR", List.of(
                    convertPredicate(or.getLeftExpression(), params),
                    convertPredicate(or.getRightExpression(), params)));
        }
        if (expression instanceof net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList<?> parenthesized) {
            List<AstPredicate> items = new ArrayList<>();
            for (Expression item : parenthesized.getExpressions()) {
                items.add(convertPredicate(item, params));
            }
            return items.size() == 1 ? items.get(0) : new AstPredicate.Logic("AND", items);
        }
        if (expression instanceof IsNullExpression isNull) {
            return new AstPredicate.IsNull(convertExpr(isNull.getLeftExpression(), params), isNull.isNot());
        }
        if (expression instanceof Between between) {
            return new AstPredicate.Between(convertExpr(between.getLeftExpression(), params),
                    convertExpr(between.getBetweenExpressionStart(), params),
                    convertExpr(between.getBetweenExpressionEnd(), params), true, true, between.isNot());
        }
        if (expression instanceof InExpression in) {
            AstExpr values;
            if (in.getRightExpression() instanceof net.sf.jsqlparser.statement.select.ParenthesedSelect parenthesized
                    && parenthesized.getPlainSelect() != null) {
                values = new AstExpr.SubQuery(convertSelect(parenthesized.getPlainSelect(), params));
            } else if (in.getRightExpression() instanceof net.sf.jsqlparser.statement.select.Select subSelect
                    && subSelect.getSelectBody() instanceof PlainSelect plain) {
                values = new AstExpr.SubQuery(convertSelect(plain, params));
            } else if (in.getRightExpression() instanceof ExpressionList<?> list) {
                values = new AstExpr.Function("IN_LIST", list.getExpressions().stream()
                        .map(e -> convertExpr(e, params)).toList());
            } else {
                values = convertExpr(in.getRightExpression(), params);
            }
            return new AstPredicate.In(convertExpr(in.getLeftExpression(), params), values, in.isNot());
        }
        if (expression instanceof net.sf.jsqlparser.expression.operators.relational.ExistsExpression exists) {
            AstStatement sub = null;
            if (exists.getRightExpression() instanceof net.sf.jsqlparser.statement.select.ParenthesedSelect parenthesized
                    && parenthesized.getPlainSelect() != null) {
                sub = convertSelect(parenthesized.getPlainSelect(), params);
            } else if (exists.getRightExpression() instanceof net.sf.jsqlparser.statement.select.Select subSelect
                    && subSelect.getSelectBody() instanceof PlainSelect plain) {
                sub = convertSelect(plain, params);
            }
            if (sub == null) {
                throw new UnsupportedOperationException("EXISTS 只支持简单 SELECT 子查询");
            }
            return new AstPredicate.Exists(sub, exists.isNot());
        }
        if (expression instanceof LikeExpression like) {
            return new AstPredicate.Compare(like.isNot() ? "NOT LIKE" : "LIKE",
                    convertExpr(like.getLeftExpression(), params),
                    convertExpr(like.getRightExpression(), params));
        }
        String op = null;
        if (expression instanceof EqualsTo) {
            op = "=";
        } else if (expression instanceof NotEqualsTo) {
            op = "<>";
        } else if (expression instanceof GreaterThan) {
            op = ">";
        } else if (expression instanceof GreaterThanEquals) {
            op = ">=";
        } else if (expression instanceof MinorThan) {
            op = "<";
        } else if (expression instanceof MinorThanEquals) {
            op = "<=";
        }
        if (op != null) {
            var binary = (net.sf.jsqlparser.expression.operators.relational.ComparisonOperator) expression;
            return new AstPredicate.Compare(op,
                    convertExpr(binary.getLeftExpression(), params),
                    convertExpr(binary.getRightExpression(), params));
        }
        throw new UnsupportedOperationException("不支持的条件表达式: " + expression.getClass().getSimpleName());
    }

    /**
     * 转换值/列/参数表达式。
     *
     * @param expression 表达式
     * @param params     参数
     * @return 自有表达式
     */
    private static AstExpr convertExpr(Expression expression, List<Object> params) {
        if (expression instanceof net.sf.jsqlparser.statement.select.AllColumns) {
            return new AstExpr.Star();
        }
        if (expression instanceof JdbcParameter parameter) {
            int index = parameter.getIndex() - 1;
            if (index < 0 || index >= params.size()) {
                throw new IllegalArgumentException("缺少参数 #" + index);
            }
            return new AstExpr.Parameter(index);
        }
        if (expression instanceof NullValue) {
            return new AstExpr.Literal(null);
        }
        if (expression instanceof StringValue value) {
            return new AstExpr.Literal(value.getValue());
        }
        if (expression instanceof LongValue value) {
            return new AstExpr.Literal(value.getValue());
        }
        if (expression instanceof net.sf.jsqlparser.expression.DoubleValue value) {
            return new AstExpr.Literal(value.getValue());
        }
        if (expression instanceof net.sf.jsqlparser.expression.BooleanValue value) {
            return new AstExpr.Literal(value.getValue());
        }
        if (expression instanceof net.sf.jsqlparser.schema.Column column) {
            return new AstExpr.Column(column.getTable() == null ? null : plainName(column.getTable().getName()),
                    plainName(column.getColumnName()));
        }
        if (expression instanceof net.sf.jsqlparser.expression.Function function) {
            if ("DATE_FORMAT".equalsIgnoreCase(function.getName())) {
                throw new UnsupportedOperationException("简单 AST 不支持方言函数: " + function.getName());
            }
            List<AstExpr> args = new ArrayList<>();
            if (function.getParameters() != null) {
                for (Expression arg : function.getParameters().getExpressions()) {
                    args.add(convertExpr(arg, params));
                }
            } else if (function.getNamedParameters() != null) {
                for (Expression arg : function.getNamedParameters().getExpressions()) {
                    args.add(convertExpr(arg, params));
                }
            }
            return new AstExpr.Function(function.getName().toUpperCase(java.util.Locale.ROOT), args);
        }
        throw new UnsupportedOperationException("不支持的表达式: " + expression.getClass().getSimpleName());
    }

    /**
     * 去掉引号。
     *
     * @param name 名称
     * @return 裸名
     */
    private static String plainName(String name) {
        if (name == null) {
            return null;
        }
        String trimmed = name.trim();
        if (trimmed.startsWith("`") && trimmed.endsWith("`") && trimmed.length() >= 2) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }
}
