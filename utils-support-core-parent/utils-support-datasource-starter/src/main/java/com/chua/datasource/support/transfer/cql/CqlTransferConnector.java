package com.chua.datasource.support.transfer.cql;

import com.chua.common.support.lang.ast.BTreeNode;
import com.chua.common.support.lang.datasource.ast.AstExpr;
import com.chua.common.support.lang.datasource.ast.AstParser;
import com.chua.common.support.lang.datasource.ast.AstParsers;
import com.chua.common.support.lang.datasource.ast.AstPredicate;
import com.chua.common.support.lang.datasource.ast.AstStatement;
import com.chua.common.support.lang.datasource.dialect.SqlName;

import com.chua.common.support.lang.datasource.transfer.SqlStatements;
import com.chua.common.support.lang.datasource.transfer.SqlTransferCapability;
import com.chua.common.support.lang.datasource.transfer.SqlTransferConnector;
import com.chua.common.support.lang.datasource.transfer.SqlTransferResult;
import com.chua.common.support.lang.datasource.transfer.SqlTransferStatement;
import com.chua.common.support.spi.annotations.Spi;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * SQL ↔ Cassandra CQL 双向转换器。
 *
 * <p>正向：{@link SqlTransferStatement} → CQL 文本（{@code ?} 参数绑定，按序返回 parameters）。
 * 反向：CQL 文本 + parameters → {@link SqlTransferStatement} → SQL。</p>
 *
 * <p>支持范围：SELECT / INSERT / UPDATE / DELETE、WHERE 条件（= / &lt;&gt; / &gt; / &gt;= /
 * &lt; / &lt;= / IN / LIKE / IS NULL / BETWEEN / AND / NOT）、ORDER BY、LIMIT。
 * 不支持 OR、JOIN、子查询、OFFSET、聚合与 HAVING，均显式拒绝，不静默丢弃。</p>
 *
 * @author CH
 * @since 4.0.0.56
 */
@Spi("cql")
public class CqlTransferConnector implements SqlTransferConnector {

    /** 语言标识。 */
    private static final String LANGUAGE = "cql";

    /** 自有 AST 解析门户（参数占位保留为 AST 节点，不做字面量代回）。 */
    private final AstParser astParser = AstParsers.of("sql");

    @Override
    public String language() {
        return LANGUAGE;
    }

    @Override
    public SqlTransferCapability capability() {
        return new SqlTransferCapability(true, true, true, true, true, true, true,
                "参数以 ? 绑定；不支持 OR / JOIN / 子查询 / OFFSET / 聚合 / HAVING");
    }

    @Override
    public SqlTransferResult translate(SqlTransferStatement statement) {
        capability().check(statement);
        rejectUnsupported(statement);
        return switch (statement.type()) {
            case SELECT -> select(statement);
            case INSERT -> insert(statement);
            case UPDATE -> update(statement);
            case DELETE -> delete(statement);
        };
    }

    /**
     * 只渲染 WHERE 条件片段。
     *
     * @param predicate 条件树，可为 null
     * @return CQL 条件与参数
     */
    @Override
    public SqlTransferResult translatePredicate(BTreeNode predicate) {
        Renderer renderer = new Renderer();
        String text = predicate == null ? "" : renderer.where(predicate);
        return SqlTransferResult.of(LANGUAGE, text, renderer.params);
    }

    @Override
    public SqlTransferStatement reverse(SqlTransferResult result) {
        String text = result.statement().trim();
        List<Object> params = result.parameters();
        String head = firstWord(text).toUpperCase(Locale.ROOT);
        return switch (head) {
            case "SELECT" -> reverseSelect(text, params);
            case "INSERT" -> reverseInsert(text, params);
            case "UPDATE" -> reverseUpdate(text, params);
            case "DELETE" -> reverseDelete(text, params);
            default -> throw new IllegalArgumentException("无法识别的 CQL 语句: " + text);
        };
    }

    // ==================== 正向 ====================

    /**
     * 拒绝 CQL 不支持的语义。
     *
     * @param statement 语句
     */
    private static void rejectUnsupported(SqlTransferStatement statement) {
        if (statement.hasGrouping() || statement.hasAggregates() || statement.hasExpressions()) {
            throw new UnsupportedOperationException("CQL 不支持分组、聚合或表达式投影");
        }
        if (statement.offset() > 0) {
            throw new UnsupportedOperationException("CQL 不支持 OFFSET");
        }
    }

    /**
     * 生成 SELECT。
     *
     * @param statement 语句
     * @return CQL 与参数
     */
    private SqlTransferResult select(SqlTransferStatement statement) {
        Renderer renderer = new Renderer();
        StringBuilder sb = new StringBuilder("SELECT ");
        sb.append(statement.selectAll() ? "*" : String.join(", ", statement.columns()));
        sb.append(" FROM ").append(table(statement.table()));
        if (statement.hasWhere()) {
            sb.append(" WHERE ").append(renderer.where(statement.where()));
        }
        if (!statement.sorts().isEmpty()) {
            sb.append(" ORDER BY ");
            for (int i = 0; i < statement.sorts().size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                SqlTransferStatement.Sort sort = statement.sorts().get(i);
                sb.append(column(sort.column())).append(sort.desc() ? " DESC" : " ASC");
            }
        }
        if (statement.limit() > 0) {
            sb.append(" LIMIT ").append(statement.limit());
        }
        return SqlTransferResult.of(LANGUAGE, sb.toString(), renderer.params);
    }

    /**
     * 生成 INSERT。
     *
     * @param statement 语句
     * @return CQL 与参数
     */
    private SqlTransferResult insert(SqlTransferStatement statement) {
        List<String> columns = statement.columns();
        List<Object> params = new ArrayList<>();
        StringBuilder sb = new StringBuilder("INSERT INTO ").append(table(statement.table()))
                .append(" (").append(String.join(", ", columns)).append(") VALUES ");
        List<List<Object>> rows = statement.rows();
        for (int i = 0; i < rows.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            List<Object> row = rows.get(i);
            sb.append('(');
            for (int j = 0; j < row.size(); j++) {
                if (j > 0) {
                    sb.append(", ");
                }
                params.add(row.get(j));
                sb.append('?');
            }
            sb.append(')');
        }
        return SqlTransferResult.of(LANGUAGE, sb.toString(), params);
    }

    /**
     * 生成 UPDATE。
     *
     * @param statement 语句
     * @return CQL 与参数
     */
    private SqlTransferResult update(SqlTransferStatement statement) {
        Renderer renderer = new Renderer();
        StringBuilder sb = new StringBuilder("UPDATE ").append(table(statement.table())).append(" SET ");
        boolean first = true;
        for (Map.Entry<String, Object> entry : statement.values().entrySet()) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append(column(entry.getKey())).append(" = ").append(renderer.param(entry.getValue()));
        }
        if (statement.hasWhere()) {
            sb.append(" WHERE ").append(renderer.where(statement.where()));
        }
        return SqlTransferResult.of(LANGUAGE, sb.toString(), renderer.params);
    }

    /**
     * 生成 DELETE。
     *
     * @param statement 语句
     * @return CQL 与参数
     */
    private SqlTransferResult delete(SqlTransferStatement statement) {
        Renderer renderer = new Renderer();
        StringBuilder sb = new StringBuilder("DELETE FROM ").append(table(statement.table()));
        if (statement.hasWhere()) {
            sb.append(" WHERE ").append(renderer.where(statement.where()));
        }
        return SqlTransferResult.of(LANGUAGE, sb.toString(), renderer.params);
    }

    // ==================== 反向 ====================

    /**
     * 反向解析 SELECT。
     *
     * @param text   CQL
     * @param params 参数
     * @return 语句模型
     */
    private SqlTransferStatement reverseSelect(String text, List<Object> params) {
        String body = text.substring("SELECT".length()).trim();
        int from = indexOfKeyword(body, "FROM");
        if (from < 0) {
            throw new IllegalArgumentException("CQL SELECT 缺少 FROM: " + text);
        }
        String columns = body.substring(0, from).trim();
        String tail = body.substring(from + "FROM".length()).trim();
        int whereAt = indexOfKeyword(tail, "WHERE");
        String table = (whereAt < 0 ? tail : tail.substring(0, whereAt)).trim();
        String rest = whereAt < 0 ? "" : tail.substring(whereAt + "WHERE".length()).trim();
        BTreeNode where = null;
        int orderAt = indexOfKeyword(rest, "ORDER BY");
        int limitAt = indexOfKeyword(rest, "LIMIT");
        int condEnd = minPositive(orderAt, limitAt);
        if (condEnd >= 0) {
            where = parseWhere(rest.substring(0, condEnd).trim(), params);
        } else if (!rest.isEmpty()) {
            where = parseWhere(rest, params);
        }
        List<SqlTransferStatement.Sort> sorts = new ArrayList<>();
        int limit = 0;
        if (orderAt >= 0) {
            int end = limitAt > orderAt ? limitAt : rest.length();
            String orderText = rest.substring(orderAt + "ORDER BY".length(), end).trim();
            for (String item : orderText.split(",")) {
                String[] parts = item.trim().split("\\s+");
                sorts.add(new SqlTransferStatement.Sort(column(parts[0]),
                        parts.length > 1 && "DESC".equalsIgnoreCase(parts[1])));
            }
        }
        if (limitAt >= 0) {
            limit = Integer.parseInt(rest.substring(limitAt + "LIMIT".length()).trim());
        }
        List<String> columnList = new ArrayList<>();
        boolean selectAll = "*".equals(columns.trim());
        if (!selectAll) {
            for (String item : columns.split(",")) {
                columnList.add(column(item.trim()));
            }
        }
        return SqlTransferStatement.select(table, columnList, selectAll, where, sorts, limit, 0);
    }

    /**
     * 反向解析 INSERT。
     *
     * @param text   CQL
     * @param params 参数
     * @return 语句模型
     */
    private SqlTransferStatement reverseInsert(String text, List<Object> params) {
        int into = indexOfKeyword(text, "INTO");
        int values = indexOfKeyword(text, "VALUES");
        if (into < 0 || values < 0) {
            throw new IllegalArgumentException("CQL INSERT 需要 INTO 与 VALUES: " + text);
        }
        String head = text.substring(into + "INTO".length(), values).trim();
        int brace = head.indexOf('(');
        if (brace < 0 || !head.endsWith(")")) {
            throw new IllegalArgumentException("CQL INSERT 必须显式给出列名: " + text);
        }
        String table = head.substring(0, brace).trim();
        List<String> columns = new ArrayList<>();
        for (String item : head.substring(brace + 1, head.length() - 1).split(",")) {
            columns.add(column(item.trim()));
        }
        String valuesText = text.substring(values + "VALUES".length()).trim();
        List<List<Object>> rows = new ArrayList<>();
        int paramIndex = 0;
        List<String> groups = splitGroups(valuesText);
        for (String group : groups) {
            String inner = group.trim();
            if (!inner.startsWith("(") || !inner.endsWith(")")) {
                throw new IllegalArgumentException("CQL VALUES 行必须是括号组: " + group);
            }
            inner = inner.substring(1, inner.length() - 1).trim();
            List<Object> row = new ArrayList<>();
            if (!inner.isEmpty()) {
                for (String item : inner.split(",")) {
                    String value = item.trim();
                    if ("?".equals(value)) {
                        row.add(paramOf(paramIndex++, params));
                    } else {
                        row.add(literalOf(value));
                    }
                }
            }
            if (row.size() != columns.size()) {
                throw new IllegalArgumentException("CQL VALUES 列数不一致: " + row.size() + " != " + columns.size());
            }
            rows.add(row);
        }
        return SqlTransferStatement.insert(table, columns, rows);
    }

    /**
     * 反向解析 UPDATE。
     *
     * @param text   CQL
     * @param params 参数
     * @return 语句模型
     */
    private SqlTransferStatement reverseUpdate(String text, List<Object> params) {
        String body = text.substring("UPDATE".length()).trim();
        int setAt = indexOfKeyword(body, "SET");
        int whereAt = indexOfKeyword(body, "WHERE");
        if (setAt < 0) {
            throw new IllegalArgumentException("CQL UPDATE 缺少 SET: " + text);
        }
        String table = body.substring(0, setAt).trim();
        String setText = body.substring(setAt + "SET".length(),
                whereAt < 0 ? body.length() : whereAt).trim();
        Map<String, Object> values = new LinkedHashMap<>();
        int paramIndex = 0;
        for (String item : setText.split(",")) {
            int eq = item.indexOf('=');
            if (eq < 0) {
                throw new IllegalArgumentException("CQL SET 赋值缺少 '=': " + item);
            }
            String value = item.substring(eq + 1).trim();
            values.put(column(item.substring(0, eq).trim()),
                    "?".equals(value) ? paramOf(paramIndex++, params) : literalOf(value));
        }
        BTreeNode where = whereAt < 0 ? null
                : parseWhere(body.substring(whereAt + "WHERE".length()).trim(), params.subList(paramIndex, params.size()));
        return SqlTransferStatement.update(table, values, where);
    }

    /**
     * 反向解析 DELETE。
     *
     * @param text   CQL
     * @param params 参数
     * @return 语句模型
     */
    private SqlTransferStatement reverseDelete(String text, List<Object> params) {
        String body = text.substring("DELETE".length()).trim();
        int from = indexOfKeyword(body, "FROM");
        if (from < 0) {
            throw new IllegalArgumentException("CQL DELETE 缺少 FROM: " + text);
        }
        String head = body.substring(0, from).trim();
        if (!head.isEmpty()) {
            throw new UnsupportedOperationException("CQL DELETE 列级删除暂不支持: " + head);
        }
        String tail = body.substring(from + "FROM".length()).trim();
        int whereAt = indexOfKeyword(tail, "WHERE");
        String table = (whereAt < 0 ? tail : tail.substring(0, whereAt)).trim();
        BTreeNode where = whereAt < 0 ? null
                : parseWhere(tail.substring(whereAt + "WHERE".length()).trim(), params);
        return SqlTransferStatement.delete(table, where);
    }

    /**
     * 经自有 AST 门户解析 WHERE 文本，参数占位保留为 {@link AstExpr.Parameter}。
     *
     * @param text   WHERE 文本
     * @param params 参数（仅用于个数校验）
     * @return 条件树
     */
    private BTreeNode parseWhere(String text, List<Object> params) {
        if (text == null || text.isBlank()) {
            return null;
        }
        // 用同名列引用的简单 SELECT 包装，复用 AST 门户解析 WHERE 子树
        AstStatement.Select ast = (AstStatement.Select) astParser.parse(
                "select * from __where__ where " + text, params);
        return toBTree(ast.where(), params);
    }

    /**
     * 自有 AST 条件 → 现有中间模型条件树（参数解析为值，供 SqlStatements.write 渲染）。
     *
     * @param predicate AST 条件
     * @param params    参数
     * @return BTreeNode
     */
    private static BTreeNode toBTree(AstPredicate predicate, List<Object> params) {
        if (predicate == null) {
            return null;
        }
        return switch (predicate) {
            case AstPredicate.Compare c -> BTreeNode.compare(c.op(),
                    toBTree(c.left(), params), toBTree(c.right(), params));
            case AstPredicate.In in -> {
                List<AstExpr> values = in.values() instanceof AstExpr.Function f ? f.args() : List.of(in.values());
                List<Object> resolved = values.stream().map(v -> toValue(v, params)).toList();
                yield BTreeNode.compare(in.negated() ? "NOT IN" : "IN",
                        toBTree(in.expr(), params), BTreeNode.value(resolved));
            }
            case AstPredicate.Between b -> BTreeNode.compare(b.negated() ? "NOT BETWEEN" : "BETWEEN",
                    toBTree(b.expr(), params),
                    BTreeNode.logic("AND", toBTree(b.lower(), params), toBTree(b.upper(), params)));
            case AstPredicate.IsNull n -> BTreeNode.compare(n.negated() ? "IS NOT NULL" : "IS NULL",
                    toBTree(n.expr(), params), null);
            case AstPredicate.Logic logic -> {
                if ("NOT".equalsIgnoreCase(logic.op())) {
                    yield BTreeNode.not(toBTree(logic.items().get(0), params));
                }
                BTreeNode result = toBTree(logic.items().get(0), params);
                for (int i = 1; i < logic.items().size(); i++) {
                    result = BTreeNode.logic(logic.op(), result, toBTree(logic.items().get(i), params));
                }
                yield result;
            }
            case AstPredicate.Exists e -> BTreeNode.raw((e.negated() ? "NOT EXISTS" : "EXISTS"));
        };
    }

    /**
     * 自有 AST 表达式 → BTreeNode。
     *
     * @param expr   AST 表达式
     * @param params 参数
     * @return BTreeNode
     */
    private static BTreeNode toBTree(AstExpr expr, List<Object> params) {
        return switch (expr) {
            case AstExpr.Column c -> BTreeNode.column(c.name());
            case AstExpr.Literal l -> BTreeNode.value(l.value());
            case AstExpr.Parameter p -> BTreeNode.value(paramOf(p.index(), params));
            case AstExpr.Star ignored -> BTreeNode.raw("*");
            case AstExpr.Function f -> BTreeNode.function(f.name(), f.args().stream()
                    .map(arg -> toBTree(arg, params)).toArray(BTreeNode[]::new));
            case AstExpr.SubQuery s -> BTreeNode.raw("(" + s.statement() + ")");
            case AstExpr.Binary b -> BTreeNode.raw("(" + toBTree(b.left(), params) + " "
                    + b.op() + " " + toBTree(b.right(), params) + ")");
        };
    }

    /**
     * 自有 AST 表达式 → 实际值（用于 IN 列表）。
     *
     * @param expr   AST 表达式
     * @param params 参数
     * @return 值
     */
    private static Object toValue(AstExpr expr, List<Object> params) {
        if (expr instanceof AstExpr.Parameter p) {
            return paramOf(p.index(), params);
        }
        if (expr instanceof AstExpr.Literal l) {
            return l.value();
        }
        throw new IllegalArgumentException("IN 列表元素只能是字面量或参数: " + expr);
    }

    // ==================== 辅助 ====================

    /**
     * 校验并输出表名。
     *
     * @param table 表名
     * @return 表名
     */
    private static String table(String table) {
        if (table == null || table.isBlank()) {
            throw new IllegalArgumentException("CQL 表名不能为空");
        }
        return SqlName.checkSimple(table, "CQL 表名");
    }

    /**
     * 校验并输出列名。
     *
     * @param column 列名
     * @return 列名
     */
    private static String column(String column) {
        if (column == null || column.isBlank()) {
            throw new IllegalArgumentException("CQL 列名不能为空");
        }
        return SqlName.checkSimple(column, "CQL 列名");
    }

    /**
     * 按参数下标取值。
     *
     * @param index  下标
     * @param params 参数
     * @return 参数值
     */
    private static Object paramOf(int index, List<Object> params) {
        if (index < 0 || index >= params.size()) {
            throw new IllegalArgumentException("CQL 缺少第 " + index + " 个参数");
        }
        return params.get(index);
    }

    /**
     * 解析字面量。
     *
     * @param text 字面量文本
     * @return 值
     */
    private static Object literalOf(String text) {
        if (text.startsWith("'") && text.endsWith("'") && text.length() >= 2) {
            return text.substring(1, text.length() - 1).replace("''", "'");
        }
        if ("NULL".equalsIgnoreCase(text)) {
            return null;
        }
        if ("TRUE".equalsIgnoreCase(text)) {
            return Boolean.TRUE;
        }
        if ("FALSE".equalsIgnoreCase(text)) {
            return Boolean.FALSE;
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException ignored) {
            // 继续浮点
        }
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException ignored) {
            return text;
        }
    }

    /**
     * 取首词。
     *
     * @param text 文本
     * @return 首词
     */
    private static String firstWord(String text) {
        int end = 0;
        while (end < text.length() && !Character.isWhitespace(text.charAt(end))) {
            end++;
        }
        return text.substring(0, end);
    }

    /**
     * 顶层关键字定位。
     *
     * @param text    文本
     * @param keyword 关键字
     * @return 下标，未命中 -1
     */
    private static int indexOfKeyword(String text, String keyword) {
        int depth = 0;
        boolean quoted = false;
        for (int i = 0; i + keyword.length() <= text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\'') {
                quoted = !quoted;
                continue;
            }
            if (quoted) {
                continue;
            }
            if (ch == '(' || ch == '[' || ch == '{') {
                depth++;
            } else if (ch == ')' || ch == ']' || ch == '}') {
                depth--;
            } else if (depth == 0 && text.regionMatches(true, i, keyword, 0, keyword.length())) {
                boolean beforeOk = i == 0 || Character.isWhitespace(text.charAt(i - 1));
                int end = i + keyword.length();
                boolean afterOk = end == text.length() || Character.isWhitespace(text.charAt(end));
                if (beforeOk && afterOk) {
                    return i;
                }
            }
        }
        return -1;
    }

    /**
     * 取最小正下标。
     *
     * @param values 下标
     * @return 最小正值，-1 表示没有
     */
    private static int minPositive(int... values) {
        int best = -1;
        for (int value : values) {
            if (value >= 0 && (best < 0 || value < best)) {
                best = value;
            }
        }
        return best;
    }

    /**
     * 按顶层逗号切分 VALUES 行组。
     *
     * @param text 文本
     * @return 行组
     */
    private static List<String> splitGroups(String text) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int start = 0;
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\'') {
                quoted = !quoted;
                continue;
            }
            if (quoted) {
                continue;
            }
            if (ch == '(') {
                depth++;
            } else if (ch == ')') {
                depth--;
            } else if (ch == ',' && depth == 0) {
                parts.add(text.substring(start, i).trim());
                start = i + 1;
            }
        }
        String last = text.substring(start).trim();
        if (!last.isEmpty()) {
            parts.add(last);
        }
        return parts;
    }

    /**
     * CQL WHERE 渲染器，收集参数并输出 {@code ?} 占位。
     */
    private static final class Renderer {

        private final List<Object> params = new ArrayList<>();

        /**
         * 追加参数。
         *
         * @param value 参数值
         * @return 占位符
         */
        String param(Object value) {
            params.add(value);
            return "?";
        }

        /**
         * 渲染条件树。
         *
         * @param node 条件树
         * @return CQL 条件文本
         */
        String where(BTreeNode node) {
            if (node == null) {
                return "";
            }
            return switch (node.getType()) {
                case LOGIC -> {
                    if (!"AND".equalsIgnoreCase(node.getOperator())) {
                        throw new UnsupportedOperationException("CQL 不支持逻辑运算符: " + node.getOperator());
                    }
                    yield "(" + where(node.getLeft()) + " AND " + where(node.getRight()) + ")";
                }
                case NOT -> "(NOT " + where(node.getRight()) + ")";
                case COMPARE -> compare(node);
                case COLUMN -> column(node.getOperator());
                case VALUE -> param(node.getValue());
                default -> throw new UnsupportedOperationException("CQL 不支持的表达式节点: " + node.getType());
            };
        }

        /**
         * 渲染比较运算。
         *
         * @param node 比较节点
         * @return 条件文本
         */
        private String compare(BTreeNode node) {
            String left = where(node.getLeft());
            String op = node.getOperator() == null ? "" : node.getOperator().trim();
            String upper = op.toUpperCase(Locale.ROOT);
            return switch (upper) {
                case "IS NULL", "IS NOT NULL" -> left + " " + upper;
                case "LIKE" -> left + " LIKE " + param(node.getRight().getValue());
                case "NOT LIKE" -> "(NOT " + left + " LIKE " + param(node.getRight().getValue()) + ")";
                case "IN", "NOT IN" -> {
                    Collection<?> values = inValues(node.getRight());
                    if (values.isEmpty()) {
                        yield "NOT IN".equals(upper) ? "1 = 1" : "1 = 0";
                    }
                    StringBuilder sb = new StringBuilder(left).append(upper).append(" (");
                    boolean first = true;
                    for (Object value : values) {
                        if (!first) {
                            sb.append(", ");
                        }
                        first = false;
                        sb.append(param(value));
                    }
                    yield sb.append(')').toString();
                }
                case "BETWEEN", "NOT BETWEEN" -> {
                    BTreeNode range = node.getRight();
                    if (range == null || range.getLeft() == null || range.getRight() == null) {
                        throw new IllegalArgumentException("BETWEEN 需要上下界");
                    }
                    String low = value(range.getLeft());
                    String high = value(range.getRight());
                    yield "NOT BETWEEN".equals(upper)
                            ? "(" + left + " < " + low + " OR " + left + " > " + high + ")"
                            : "(" + left + " >= " + low + " AND " + left + " <= " + high + ")";
                }
                case "=" -> left + " = " + value(node.getRight());
                case "<>", "!=" -> left + " <> " + value(node.getRight());
                case ">", ">=", "<", "<=" -> left + " " + upper + " " + value(node.getRight());
                default -> throw new UnsupportedOperationException("CQL 不支持的比较运算符: " + op);
            };
        }

        /**
         * 渲染右值。
         *
         * @param node 右值节点
         * @return 文本
         */
        private String value(BTreeNode node) {
            if (node == null) {
                throw new IllegalArgumentException("缺少右值");
            }
            if (node.getType() == BTreeNode.Type.VALUE) {
                return param(node.getValue());
            }
            return where(node);
        }

        /**
         * 取 IN 集合。
         *
         * @param node 右值节点
         * @return 集合
         */
        private static Collection<?> inValues(BTreeNode node) {
            if (node == null) {
                throw new IllegalArgumentException("IN 缺少取值列表");
            }
            if (node.getValue() instanceof Collection<?> collection) {
                return collection;
            }
            if (node.getValue() instanceof String text) {
                return SqlStatements.parseInlineList(text);
            }
            throw new IllegalArgumentException("IN 取值必须是集合: " + node.getValue());
        }
    }
}
