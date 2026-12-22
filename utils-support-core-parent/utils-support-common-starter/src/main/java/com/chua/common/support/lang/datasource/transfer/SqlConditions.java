package com.chua.common.support.lang.datasource.transfer;

import com.chua.common.support.lang.ast.BTreeNode;
import com.chua.common.support.lang.ast.parser.SqlExpressionParser;
import com.chua.common.support.lang.datasource.engine.wrapper.Condition;
import com.chua.common.support.utils.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 结构化条件（{@link Condition}）与规范化表达式树（{@link BTreeNode}）的互转。
 *
 * <p>各 {@code Engine} 拿到的是条件列表而不是 SQL 文本，转换器消费的是表达式树；
 * 本类就是两者之间的唯一适配点，避免每个引擎各写一份「条件转 AST」。</p>
 *
 * <p>运算符映射：{@code IN}/{@code NOT IN} 的取值集合原样挂在 VALUE 节点上；
 * {@code BETWEEN} 拆成上下界；{@code IS NULL}/{@code IS NOT NULL} 右侧为空。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class SqlConditions {

    private static final SqlExpressionParser EXPRESSION_PARSER = new SqlExpressionParser();

    /**
     * 工具类，禁止实例化。
     */
    private SqlConditions() {
    }

    /**
     * 解析 SQL 条件文本，并按顺序绑定问号参数。
     *
     * <p>只替换 SQL 字符串字面量之外的 {@code ?}；字符串中的问号与 SQL 双引号转义
     * {@code ''} 均保留。参数数量必须和占位符完全一致，避免条件静默错位。</p>
     *
     * @param expression WHERE 条件文本（不含 WHERE 关键字）
     * @param parameters 顺序参数，可为 null/空
     * @return 条件 AST
     */
    public static BTreeNode parse(String expression, List<?> parameters) {
        if (expression == null || expression.isBlank()) {
            if (parameters != null && !parameters.isEmpty()) {
                throw new IllegalArgumentException("SQL 条件没有占位符，但提供了参数");
            }
            return null;
        }
        List<?> values = parameters == null ? List.of() : parameters;
        StringBuilder bound = new StringBuilder(expression.length() + values.size() * 8);
        int parameter = 0;
        for (int i = 0; i < expression.length(); i++) {
            char current = expression.charAt(i);
            if (current == '\'' || current == '"') {
                char quote = current;
                bound.append(current);
                i++;
                while (i < expression.length()) {
                    char quoted = expression.charAt(i);
                    if (quoted == quote) {
                        if (i + 1 < expression.length() && expression.charAt(i + 1) == quote) {
                            bound.append(quote).append(quote);
                            i += 2;
                        } else {
                            bound.append(quoted);
                            i++;
                            break;
                        }
                    } else if (quoted == '\\' && i + 1 < expression.length()) {
                        bound.append(quoted).append(expression.charAt(i + 1));
                        i += 2;
                    } else {
                        bound.append(quoted);
                        i++;
                    }
                }
                continue;
            }
            if (current == '?') {
                if (parameter >= values.size()) {
                    throw new IllegalArgumentException("SQL 条件参数不足: placeholders="
                            + (parameter + 1) + ", params=" + values.size());
                }
                bound.append(SqlStatements.literal(values.get(parameter++)));
            } else {
                bound.append(current);
            }
        }
        if (parameter != values.size()) {
            throw new IllegalArgumentException("SQL 条件参数过多: placeholders=" + parameter
                    + ", params=" + values.size());
        }
        return EXPRESSION_PARSER.parse(bound.toString());
    }

    /**
     * 把条件列表转成表达式树（条件之间按 AND 连接）。
     *
     * @param conditions 条件列表
     * @return 表达式树；无有效条件时返回 null
     */
    public static BTreeNode toTree(List<Condition> conditions) {
        if (conditions == null || conditions.isEmpty()) {
            return null;
        }
        BTreeNode result = null;
        for (Condition condition : conditions) {
            BTreeNode node = toTree(condition);
            if (node == null) {
                continue;
            }
            result = result == null ? node : BTreeNode.and(result, node);
        }
        return result;
    }

    /**
     * 单个条件转表达式树。
     *
     * @param condition 条件
     * @return 表达式树；无列名时返回 null
     */
    public static BTreeNode toTree(Condition condition) {
        if (condition == null) {
            return null;
        }
        if (condition.isNested()) {
            return nested(condition);
        }
        String column = condition.getColumnName();
        if (StringUtils.isEmpty(column)) {
            return null;
        }
        String operator = condition.getOperator() == null ? "=" : condition.getOperator().trim();
        String upper = operator.toUpperCase(Locale.ROOT);
        Object value = condition.getValue();
        BTreeNode left = BTreeNode.column(column);
        return switch (upper) {
            case "IS NULL", "IS NOT NULL" -> BTreeNode.compare(upper, left, null);
            case "IN", "NOT IN" -> BTreeNode.compare(upper, left, BTreeNode.value(value));
            case "BETWEEN", "NOT BETWEEN" -> between(upper, left, value);
            default -> BTreeNode.compare(operator, left, BTreeNode.value(value));
        };
    }

    /**
     * 组装 BETWEEN（取值必须是长度 2 的数组/集合）。
     *
     * @param operator 运算符
     * @param left     左值
     * @param value    上下界
     * @return 表达式树
     */
    private static BTreeNode between(String operator, BTreeNode left, Object value) {
        Object[] range = toRange(value);
        if (range == null || range.length != 2) {
            throw new IllegalArgumentException(operator + " 需要长度 2 的上下界取值，实际: " + value);
        }
        return BTreeNode.compare(operator, left,
                BTreeNode.compare("AND", BTreeNode.value(range[0]), BTreeNode.value(range[1])));
    }

    /**
     * 把数组/集合统一成数组。
     *
     * @param value 取值
     * @return 数组，无法转换时返回 null
     */
    private static Object[] toRange(Object value) {
        if (value instanceof Object[] array) {
            return array;
        }
        if (value instanceof List<?> list) {
            return list.toArray();
        }
        if (value instanceof java.util.Collection<?> collection) {
            List<Object> copy = new ArrayList<>(collection.size());
            copy.addAll(collection);
            return copy.toArray();
        }
        return null;
    }

    /**
     * 嵌套条件转表达式树。
     *
     * @param condition 嵌套条件
     * @return 表达式树
     */
    private static BTreeNode nested(Condition condition) {
        List<Condition> children = condition.getNested();
        if (children == null || children.isEmpty()) {
            return null;
        }
        boolean or = "OR".equalsIgnoreCase(condition.getNestedOperator());
        BTreeNode result = null;
        for (Condition child : children) {
            BTreeNode node = toTree(child);
            if (node == null) {
                continue;
            }
            if (result == null) {
                result = node;
            } else {
                result = or ? BTreeNode.or(result, node) : BTreeNode.and(result, node);
            }
        }
        return result;
    }
}
