package com.chua.datasource.support.transfer.gql;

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
 * SQL ↔ GQL（ISO 图查询语言）双向转换器。
 *
 * <p>节点标签映射为 GQL 图模式 {@code (n:Label)}，列映射为节点属性 {@code n.prop}，
 * 参数以 {@code $pN} 绑定，按序通过 {@link SqlTransferResult#parameters()} 返回。</p>
 *
 * <pre>
 *   SELECT id, name FROM User WHERE age >= $p0 ORDER BY id DESC LIMIT 10
 *   → MATCH (n:User) WHERE n.age >= $p0 RETURN n.id, n.name ORDER BY n.id DESC LIMIT 10
 * </pre>
 *
 * <p>反向只接受本类生成的四类形状（MATCH…RETURN / CREATE / MATCH…SET / MATCH…DETACH DELETE），
 * 其它 GQL（多跳路径、MERGE、CALL、子查询）显式拒绝。</p>
 *
 * @author CH
 * @since 4.0.0.56
 */
@Spi("gql")
public class GqlTransferConnector implements SqlTransferConnector {

    /** 语言标识。 */
    private static final String LANGUAGE = "gql";

    /** 节点变量。 */
    private static final String VAR = "n";

    /** 自有 AST 解析门户（参数保留为 AST 节点）。 */
    private final AstParser astParser = AstParsers.of("sql");

    @Override
    public String language() {
        return LANGUAGE;
    }

    @Override
    public SqlTransferCapability capability() {
        return new SqlTransferCapability(true, true, true, true, true, true, true,
                "参数以 $pN 绑定；支持单节点 MATCH 与单标签 CREATE，不支持多跳/子查询/MERGE");
    }

    @Override
    public SqlTransferResult translate(SqlTransferStatement statement) {
        capability().check(statement);
        if (statement.hasGrouping() || statement.hasAggregates() || statement.hasExpressions()) {
            throw new UnsupportedOperationException("GQL 转换器不支持分组、聚合或表达式投影");
        }
        if (statement.offset() > 0) {
            throw new UnsupportedOperationException("GQL 转换器不支持 OFFSET");
        }
        return switch (statement.type()) {
            case SELECT -> select(statement);
            case INSERT -> insert(statement);
            case UPDATE -> update(statement);
            case DELETE -> delete(statement);
        };
    }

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
            case "MATCH" -> reverseMatch(text, params);
            case "CREATE" -> reverseCreate(text, params);
            default -> throw new IllegalArgumentException("无法识别的 GQL 语句: " + text);
        };
    }

    // ==================== 正向 ====================

    /**
     * 生成 SELECT。
     *
     * @param statement 语句
     * @return GQL 与参数
     */
    private SqlTransferResult select(SqlTransferStatement statement) {
        Renderer renderer = new Renderer();
        StringBuilder sb = new StringBuilder("MATCH ").append(node(statement.table()));
        if (statement.hasWhere()) {
            sb.append(" WHERE ").append(renderer.where(statement.where()));
        }
        sb.append(" RETURN ");
        if (statement.selectAll()) {
            sb.append(VAR);
        } else {
            List<String> columns = statement.columns();
            for (int i = 0; i < columns.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(VAR).append('.').append(property(columns.get(i)));
            }
        }
        if (!statement.sorts().isEmpty()) {
            sb.append(" ORDER BY ");
            for (int i = 0; i < statement.sorts().size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                SqlTransferStatement.Sort sort = statement.sorts().get(i);
                sb.append(VAR).append('.').append(property(sort.column()))
                        .append(sort.desc() ? " DESC" : " ASC");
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
     * @return GQL 与参数
     */
    private SqlTransferResult insert(SqlTransferStatement statement) {
        List<String> columns = statement.columns();
        List<Object> params = new ArrayList<>();
        StringBuilder sb = new StringBuilder("CREATE (").append(VAR).append(':')
                .append(SqlName.checkSimple(statement.table(), "GQL 标签")).append(" {");
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            params.add(statement.rows().get(0).get(i));
            sb.append(property(columns.get(i))).append(": $p").append(params.size() - 1);
        }
        sb.append("})");
        return SqlTransferResult.of(LANGUAGE, sb.toString(), params);
    }

    /**
     * 生成 UPDATE。
     *
     * @param statement 语句
     * @return GQL 与参数
     */
    private SqlTransferResult update(SqlTransferStatement statement) {
        Renderer renderer = new Renderer();
        StringBuilder sb = new StringBuilder("MATCH ").append(node(statement.table()));
        if (statement.hasWhere()) {
            sb.append(" WHERE ").append(renderer.where(statement.where()));
        }
        sb.append(" SET ");
        boolean first = true;
        for (Map.Entry<String, Object> entry : statement.values().entrySet()) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append(VAR).append('.').append(property(entry.getKey()))
                    .append(" = ").append(renderer.param(entry.getValue()));
        }
        return SqlTransferResult.of(LANGUAGE, sb.toString(), renderer.params);
    }

    /**
     * 生成 DELETE。
     *
     * @param statement 语句
     * @return GQL 与参数
     */
    private SqlTransferResult delete(SqlTransferStatement statement) {
        Renderer renderer = new Renderer();
        StringBuilder sb = new StringBuilder("MATCH ").append(node(statement.table()));
        if (statement.hasWhere()) {
            sb.append(" WHERE ").append(renderer.where(statement.where()));
        }
        sb.append(" DETACH DELETE ").append(VAR);
        return SqlTransferResult.of(LANGUAGE, sb.toString(), renderer.params);
    }

    // ==================== 反向 ====================

    /**
     * 反向解析 MATCH…。
     *
     * @param text   GQL
     * @param params 参数
     * @return 语句模型
     */
    private SqlTransferStatement reverseMatch(String text, List<Object> params) {
        String prefix = "MATCH (n:";
        if (!text.startsWith(prefix)) {
            throw new IllegalArgumentException("只支持单节点 MATCH (n:Label) 形状: " + text);
        }
        int close = text.indexOf(')', prefix.length());
        if (close < 0) {
            throw new IllegalArgumentException("MATCH 节点括号未闭合: " + text);
        }
        String label = unquote(text.substring(prefix.length(), close));
        String rest = text.substring(close + 1).trim();
        int whereAt = indexOfKeyword(rest, "WHERE");
        BTreeNode where = null;
        if (whereAt >= 0) {
            int tailAt = minPositive(indexOfKeyword(rest, "RETURN"), indexOfKeyword(rest, "SET"),
                    indexOfKeyword(rest, "DETACH DELETE"));
            if (tailAt < 0) {
                throw new IllegalArgumentException("WHERE 之后缺少 RETURN/SET/DETACH DELETE: " + text);
            }
            where = parseWhere(rest.substring(whereAt + "WHERE".length(), tailAt).trim(), params);
            rest = rest.substring(tailAt).trim();
        }
        if (rest.startsWith("RETURN")) {
            return reverseSelect(label, where, rest.substring("RETURN".length()).trim());
        }
        if (rest.startsWith("SET")) {
            return reverseUpdate(label, where, rest.substring("SET".length()).trim(), params);
        }
        if (rest.startsWith("DETACH DELETE")) {
            String after = rest.substring("DETACH DELETE".length()).trim();
            if (!VAR.equals(after)) {
                throw new IllegalArgumentException("只支持 DETACH DELETE n: " + after);
            }
            return SqlTransferStatement.delete(label, where);
        }
        throw new IllegalArgumentException("无法识别的 MATCH 尾巴: " + rest);
    }

    /**
     * 反向解析 MATCH…RETURN。
     *
     * @param label 标签
     * @param where 条件
     * @param tail  尾巴
     * @return 语句模型
     */
    private SqlTransferStatement reverseSelect(String label, BTreeNode where, String tail) {
        int orderAt = indexOfKeyword(tail, "ORDER BY");
        int limitAt = indexOfKeyword(tail, "LIMIT");
        int end = minPositive(orderAt, limitAt);
        String projection = (end < 0 ? tail : tail.substring(0, end)).trim();
        String suffix = end < 0 ? "" : tail.substring(end).trim();
        List<SqlTransferStatement.Sort> sorts = new ArrayList<>();
        if (orderAt >= 0) {
            int orderEnd = limitAt > orderAt ? limitAt : tail.length();
            String orderText = tail.substring(orderAt + "ORDER BY".length(), orderEnd).trim();
            for (String item : orderText.split(",")) {
                String[] parts = item.trim().split("\\s+");
                sorts.add(new SqlTransferStatement.Sort(stripVar(parts[0]),
                        parts.length > 1 && "DESC".equalsIgnoreCase(parts[1])));
            }
        }
        int limit = limitAt >= 0 ? Integer.parseInt(tail.substring(limitAt + "LIMIT".length()).trim()) : 0;
        boolean selectAll = VAR.equals(projection);
        List<String> columns = new ArrayList<>();
        if (!selectAll) {
            for (String item : projection.split(",")) {
                String text = item.trim();
                if (!text.startsWith(VAR + ".")) {
                    throw new UnsupportedOperationException("无法反向解析 GQL 投影: " + text);
                }
                columns.add(property(stripVar(text)));
            }
        }
        return SqlTransferStatement.select(label, columns, selectAll, where, sorts, limit, 0);
    }

    /**
     * 反向解析 MATCH…SET。
     *
     * @param label  标签
     * @param where  条件
     * @param tail   SET 之后
     * @param params 参数
     * @return 语句模型
     */
    private SqlTransferStatement reverseUpdate(String label, BTreeNode where, String tail, List<Object> params) {
        Map<String, Object> values = new LinkedHashMap<>();
        int index = 0;
        for (String item : tail.split(",")) {
            int eq = item.indexOf('=');
            if (eq < 0) {
                throw new IllegalArgumentException("SET 赋值缺少 '=': " + item);
            }
            String value = item.substring(eq + 1).trim();
            values.put(property(stripVar(item.substring(0, eq).trim())),
                    value.startsWith("$p") ? paramOf(Integer.parseInt(value.substring(2)), params) : literalOf(value));
            index++;
        }
        return SqlTransferStatement.update(label, values, where);
    }

    /**
     * 反向解析 CREATE。
     *
     * @param text   GQL
     * @param params 参数
     * @return 语句模型
     */
    private SqlTransferStatement reverseCreate(String text, List<Object> params) {
        String prefix = "CREATE (n:";
        if (!text.startsWith(prefix)) {
            throw new IllegalArgumentException("只支持 CREATE (n:Label {...}) 形状: " + text);
        }
        int brace = text.indexOf('{');
        int endBrace = text.lastIndexOf('}');
        if (brace < 0 || endBrace < brace) {
            throw new IllegalArgumentException("CREATE 必须带属性映射: " + text);
        }
        String label = unquote(text.substring(prefix.length(), brace).trim().replace(")", ""));
        List<String> columns = new ArrayList<>();
        List<Object> row = new ArrayList<>();
        for (String item : text.substring(brace + 1, endBrace).split(",")) {
            int colon = item.indexOf(':');
            if (colon < 0) {
                throw new IllegalArgumentException("CREATE 属性缺少 ':': " + item);
            }
            columns.add(property(item.substring(0, colon).trim()));
            String value = item.substring(colon + 1).trim();
            row.add(value.startsWith("$p") ? paramOf(Integer.parseInt(value.substring(2)), params) : literalOf(value));
        }
        return SqlTransferStatement.insert(label, columns, List.of(row));
    }

    /**
     * 经自有 AST 门户解析 WHERE，参数占位保留为 {@link AstExpr.Parameter}。
     *
     * @param text   WHERE 文本
     * @param params 参数
     * @return 条件树
     */
    private BTreeNode parseWhere(String text, List<Object> params) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String normalized = java.util.regex.Pattern.compile("\\bn\\.")
                .matcher(text.replace("$p", "?")).replaceAll("");
        AstStatement.Select ast = (AstStatement.Select) astParser.parse(
                "select * from __where__ where " + normalized, params);
        return toBTree(ast.where(), params);
    }

    /**
     * 自有 AST 条件 → 现有中间模型条件树。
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
     * 自有 AST 表达式 → 实际值。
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

    /**
     * 去掉列名的 {@code n.} 前缀。
     *
     * @param name 列名
     * @return 裸列名
     */
    private static String stripVar(String name) {
        String trimmed = name.trim();
        return trimmed.startsWith(VAR + ".") ? trimmed.substring(2) : trimmed;
    }

    // ==================== 辅助 ====================

    /**
     * 生成节点模式。
     *
     * @param label 标签
     * @return 节点模式
     */
    private static String node(String label) {
        String checked = SqlName.checkSimple(label, "GQL 标签");
        return "(" + VAR + ":" + checked + ")";
    }

    /**
     * 校验属性名。
     *
     * @param name 属性名
     * @return 属性名
     */
    private static String property(String name) {
        return SqlName.checkSimple(name, "GQL 属性");
    }

    /**
     * 去除标签引号。
     *
     * @param text 文本
     * @return 裸标签
     */
    private static String unquote(String text) {
        String trimmed = text.trim();
        return trimmed.startsWith("`") && trimmed.endsWith("`") && trimmed.length() >= 2
                ? trimmed.substring(1, trimmed.length() - 1) : trimmed;
    }

    /**
     * 按参数下标取值。
     *
     * @param index  下标
     * @param params 参数
     * @return 值
     */
    private static Object paramOf(int index, List<Object> params) {
        if (index < 0 || index >= params.size()) {
            throw new IllegalArgumentException("GQL 缺少参数 $p" + index);
        }
        return params.get(index);
    }

    /**
     * 解析字面量。
     *
     * @param text 文本
     * @return 值
     */
    private static Object literalOf(String text) {
        if (text.startsWith("'") && text.endsWith("'") && text.length() >= 2) {
            return text.substring(1, text.length() - 1).replace("''", "'");
        }
        if ("TRUE".equalsIgnoreCase(text)) {
            return Boolean.TRUE;
        }
        if ("FALSE".equalsIgnoreCase(text)) {
            return Boolean.FALSE;
        }
        if ("NULL".equalsIgnoreCase(text)) {
            return null;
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
     * @return 下标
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
     * @return 最小正值，-1 表示无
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
     * WHERE 渲染器，输出 {@code $pN} 参数。
     */
    private static final class Renderer {

        private final List<Object> params = new ArrayList<>();

        /**
         * 追加参数。
         *
         * @param value 值
         * @return 占位
         */
        String param(Object value) {
            params.add(value);
            return "$p" + (params.size() - 1);
        }

        /**
         * 渲染条件树。
         *
         * @param node 节点
         * @return GQL 条件
         */
        String where(BTreeNode node) {
            if (node == null) {
                return "";
            }
            return switch (node.getType()) {
                case LOGIC -> {
                    if (!"AND".equalsIgnoreCase(node.getOperator())) {
                        throw new UnsupportedOperationException("GQL 转换器不支持逻辑运算符: " + node.getOperator());
                    }
                    yield "(" + where(node.getLeft()) + " AND " + where(node.getRight()) + ")";
                }
                case NOT -> "(NOT " + where(node.getRight()) + ")";
                case COMPARE -> compare(node);
                case COLUMN -> VAR + "." + property(stripVar(node.getOperator()));
                case VALUE -> param(node.getValue());
                default -> throw new UnsupportedOperationException("GQL 不支持的表达式节点: " + node.getType());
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
                case "IN", "NOT IN" -> {
                    Collection<?> values = inValues(node.getRight());
                    if (values.isEmpty()) {
                        yield "NOT IN".equals(upper) ? "1 = 1" : "1 = 0";
                    }
                    StringBuilder sb = new StringBuilder(left).append(upper).append(" [");
                    boolean first = true;
                    for (Object value : values) {
                        if (!first) {
                            sb.append(", ");
                        }
                        first = false;
                        sb.append(param(value));
                    }
                    yield sb.append(']').toString();
                }
                case "BETWEEN", "NOT BETWEEN" -> {
                    BTreeNode range = node.getRight();
                    if (range == null || range.getLeft() == null || range.getRight() == null) {
                        throw new IllegalArgumentException("BETWEEN 需要上下界");
                    }
                    String low = value(range.getLeft());
                    String high = value(range.getRight());
                    yield "NOT BETWEEN".equals(upper)
                            ? "NOT (" + left + " >= " + low + " AND " + left + " <= " + high + ")"
                            : "(" + left + " >= " + low + " AND " + left + " <= " + high + ")";
                }
                case "LIKE" -> left + " LIKE " + param(node.getRight().getValue());
                case "NOT LIKE" -> "(NOT " + left + " LIKE " + param(node.getRight().getValue()) + ")";
                case "=" -> left + " = " + value(node.getRight());
                case "<>", "!=" -> left + " <> " + value(node.getRight());
                case ">", ">=", "<", "<=" -> left + " " + upper + " " + value(node.getRight());
                default -> throw new UnsupportedOperationException("GQL 不支持的比较运算符: " + op);
            };
        }

        /**
         * 渲染右值。
         *
         * @param node 节点
         * @return 文本
         */
        private String value(BTreeNode node) {
            if (node == null) {
                throw new IllegalArgumentException("缺少右值");
            }
            return node.getType() == BTreeNode.Type.VALUE ? param(node.getValue()) : where(node);
        }

        /**
         * 取 IN 列表。
         *
         * @param node 节点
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
