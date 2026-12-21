package com.chua.neo4j.support.transfer;

import com.chua.common.support.lang.ast.BTreeNode;
import com.chua.common.support.lang.ast.parser.CypherExpressionParser;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.datasource.transfer.SqlLike;
import com.chua.common.support.lang.datasource.transfer.SqlTransferCapability;
import com.chua.common.support.lang.datasource.transfer.SqlTransferConnector;
import com.chua.common.support.lang.datasource.transfer.SqlTransferResult;
import com.chua.common.support.lang.datasource.transfer.SqlStatements;
import com.chua.common.support.lang.datasource.transfer.SqlTransferStatement;
import com.chua.common.support.spi.annotations.Spi;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SQL ↔ Neo4j Cypher 转换器。
 *
 * <p>词表：表名映射为节点标签（反引号转义），列名映射为节点属性，节点变量固定为 {@code n}。</p>
 *
 * <p>正向产物示例：</p>
 * <pre>
 *   SELECT * FROM user WHERE age &gt; 18 ORDER BY age DESC LIMIT 10
 *   → MATCH (n:`user`) WHERE n.age &gt; $p0 RETURN n ORDER BY n.age DESC LIMIT 10, params=[18]
 *
 *   INSERT INTO user (id, name) VALUES (1, 'tom')
 *   → CREATE (n:`user` {id: $p0, name: $p1}), params=[1, tom]
 *
 *   UPDATE user SET name = 'jerry' WHERE id = 1
 *   → MATCH (n:`user`) WHERE n.id = $p0 SET n.name = $p1, params=[1, jerry]
 *
 *   DELETE FROM user WHERE id = 1
 *   → MATCH (n:`user`) WHERE n.id = $p0 DETACH DELETE n, params=[1]
 * </pre>
 *
 * <p>反向解析只接受本类生成的四类形状（MATCH…RETURN / CREATE / MATCH…SET / MATCH…DETACH DELETE），
 * 其它 Cypher（MERGE、CALL、关系模式、多段 MATCH）显式拒绝而不是猜。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("cypher")
public class CypherTransferConnector implements SqlTransferConnector {

    /**
     * 语言标识。
     */
    private static final String LANGUAGE = "cypher";

    /**
     * 节点变量名。
     */
    private static final String VAR = "n";

    /**
     * 参数占位。
     */
    private static final Pattern PARAM = Pattern.compile("\\$p(\\d+)");

    /**
     * Cypher WHERE 表达式解析器。
     */
    private final CypherExpressionParser whereParser = new CypherExpressionParser();

    /**
     * SQL 表达式解析器（仅用于把 GROUP BY 文本还原成表达式树）。
     */
    private final com.chua.common.support.lang.ast.parser.SqlExpressionParser sqlParser =
            new com.chua.common.support.lang.ast.parser.SqlExpressionParser();

    @Override
    public String language() {
        return LANGUAGE;
    }

    @Override
    public SqlTransferCapability capability() {
        return SqlTransferCapability.all("字符串条件以 $pN 参数化；SKIP/LIMIT 原生支持");
    }

    @Override
    public SqlTransferResult translate(SqlTransferStatement statement) {
        capability().check(statement);
        return switch (statement.type()) {
            case SELECT -> select(statement);
            case INSERT -> insert(statement);
            case UPDATE -> update(statement);
            case DELETE -> delete(statement);
        };
    }

    /**
     * 只渲染 WHERE 片段（供引擎复用：引擎自己拼 MATCH / RETURN / SET 外壳）。
     *
     * @param where WHERE 表达式树
     * @return 片段文本（不含 WHERE 关键字）与按序参数
     */
    public SqlTransferResult filter(BTreeNode where) {
        Renderer renderer = new Renderer();
        String text = where == null ? "" : renderer.where(where);
        return SqlTransferResult.of(LANGUAGE, text, renderer.params);
    }

    @Override
    public SqlTransferResult translatePredicate(BTreeNode predicate) {
        return filter(predicate);
    }

    @Override
    public SqlTransferStatement reverse(SqlTransferResult result) {
        String text = result.statement().trim();
        List<Object> params = result.parameters();
        if (text.startsWith("CREATE") || text.startsWith("UNWIND")) {
            return reverseInsert(text, params);
        }
        if (!text.startsWith("MATCH")) {
            throw new IllegalArgumentException("无法识别的 Cypher 语句: " + abbreviate(text)
                    + "（支持 MATCH…RETURN / MATCH…SET / MATCH…DETACH DELETE / CREATE / UNWIND）");
        }
        int labelEnd = text.indexOf(')');
        if (!text.startsWith("MATCH (" + VAR + ":") || labelEnd < 0) {
            throw new IllegalArgumentException("只支持单节点 MATCH (n:`标签`) 形状: " + abbreviate(text));
        }
        String label = unquoteLabel(text.substring(("MATCH (" + VAR + ":").length(), labelEnd));
        String rest = text.substring(labelEnd + 1).trim();
        if (rest.startsWith("RETURN")) {
            return reverseSelect(label, null, rest.substring("RETURN".length()).trim(), 0, 0);
        }
        if (!rest.startsWith("WHERE")) {
            throw new IllegalArgumentException("MATCH 之后只支持 WHERE…: " + abbreviate(text));
        }
        int boundary = minIndex(rest, "RETURN", "SET", "DETACH DELETE");
        if (boundary < 0) {
            throw new IllegalArgumentException("MATCH…WHERE 之后缺少 RETURN/SET/DETACH DELETE: "
                    + abbreviate(text));
        }
        String whereText = rest.substring("WHERE".length(), boundary).trim();
        String tail = rest.substring(boundary).trim();
        BTreeNode where = parseWhere(whereText, params);
        if (tail.startsWith("RETURN")) {
            return reverseSelect(label, where, tail.substring("RETURN".length()).trim(), 0, 0);
        }
        if (tail.startsWith("SET")) {
            return reverseUpdate(label, where, tail.substring("SET".length()).trim(), params);
        }
        if (tail.startsWith("DETACH DELETE")) {
            String after = tail.substring("DETACH DELETE".length()).trim();
            if (!after.isEmpty() && !VAR.equals(after)) {
                throw new IllegalArgumentException("只支持 DETACH DELETE " + VAR + ": " + abbreviate(after));
            }
            return SqlTransferStatement.delete(label, where);
        }
        throw new IllegalArgumentException("无法识别的 MATCH 尾巴: " + abbreviate(tail));
    }

    // ==================== 正向 ====================

    /**
     * 生成 SELECT。
     *
     * @param statement 语句
     * @return 转换结果
     */
    private SqlTransferResult select(SqlTransferStatement statement) {
        Renderer renderer = new Renderer();
        StringBuilder sb = new StringBuilder("MATCH (").append(VAR).append(':')
                .append(label(statement.table())).append(')');
        if (statement.hasWhere()) {
            sb.append(" WHERE ").append(renderer.where(statement.where()));
        }
        if (statement.selectAll()) {
            sb.append(" RETURN ").append(VAR);
            appendOrderAndPaging(sb, statement, List.of());
            return SqlTransferResult.of(LANGUAGE, sb.toString(), renderer.params);
        }
        if (statement.hasExpressions()) {
            // 含表达式投影时必须有别名，才能回写 SELECT <expr> AS <alias>
            List<String> items = new ArrayList<>();
            Map<String, String> aliasByExpression = new LinkedHashMap<>();
            for (int i = 0; i < statement.projections().size(); i++) {
                SqlTransferStatement.Projection projection = statement.projections().get(i);
                String expression = renderer.where(projection.expression());
                if (projection.isPlainColumn()) {
                    items.add(expression);
                    aliasByExpression.put(expression, property(projection.expression().getOperator()));
                    continue;
                }
                String alias = projection.alias();
                if (alias == null) {
                    alias = deriveAlias(projection.expression(), i);
                }
                items.add(expression + " AS " + alias);
                aliasByExpression.put(expression, alias);
            }
            if (statement.hasGrouping()) {
                for (String group : statement.groupBy()) {
                    String rendered = renderer.where(sqlParser.parse(group));
                    if (!aliasByExpression.containsKey(rendered)) {
                        throw new UnsupportedOperationException(
                                "GROUP BY 表达式必须出现在投影中（Cypher 为隐式分组）: " + group);
                    }
                }
            }
            if (statement.having() != null) {
                String having = renderer.having(statement.having(), aliasByExpression);
                sb.append(" WITH ").append(String.join(", ", items))
                        .append(" WHERE ").append(having)
                        .append(" RETURN ").append(String.join(", ", aliasByExpression.values()));
            } else {
                sb.append(" RETURN ").append(String.join(", ", items));
            }
            appendOrderAndPaging(sb, statement, new ArrayList<>(aliasByExpression.values()));
            return SqlTransferResult.of(LANGUAGE, sb.toString(), renderer.params);
        }
        sb.append(" RETURN ");
        if (statement.selectAll() || statement.columns().isEmpty()) {
            sb.append(VAR);
        } else {
            sb.append(VAR).append('{');
            for (int i = 0; i < statement.columns().size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append('.').append(property(statement.columns().get(i)));
            }
            sb.append('}');
        }
        appendOrderAndPaging(sb, statement, List.of());
        return SqlTransferResult.of(LANGUAGE, sb.toString(), renderer.params);
    }

    /**
     * 为无别名表达式派生别名。
     *
     * @param expression 表达式
     * @param index      投影下标
     * @return 别名
     */
    private static String deriveAlias(BTreeNode expression, int index) {
        if (expression.getType() == BTreeNode.Type.COLUMN) {
            return property(expression.getOperator());
        }
        if (expression.getType() == BTreeNode.Type.FUNCTION) {
            return expression.getOperator().toLowerCase(Locale.ROOT) + "_" + index;
        }
        return "col_" + index;
    }

    /**
     * 生成 INSERT。
     *
     * @param statement 语句
     * @return 转换结果
     */
    private SqlTransferResult insert(SqlTransferStatement statement) {
        if (statement.rows().size() == 1) {
            List<Object> params = new ArrayList<>();
            StringBuilder sb = new StringBuilder("CREATE (").append(VAR).append(':')
                    .append(label(statement.table())).append(" {");
            List<Object> row = statement.rows().get(0);
            for (int i = 0; i < statement.columns().size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                params.add(row.get(i));
                sb.append(property(statement.columns().get(i)))
                        .append(": $p").append(params.size() - 1);
            }
            sb.append("})");
            return SqlTransferResult.of(LANGUAGE, sb.toString(), params);
        }
        List<Map<String, Object>> rows = new ArrayList<>(statement.rows().size());
        for (List<Object> row : statement.rows()) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (int i = 0; i < statement.columns().size(); i++) {
                map.put(property(statement.columns().get(i)), row.get(i));
            }
            rows.add(map);
        }
        String cypher = "UNWIND $p0 AS row CREATE (" + VAR + ':' + label(statement.table())
                + ") SET " + VAR + " = row";
        return SqlTransferResult.of(LANGUAGE, cypher, List.of(rows));
    }

    /**
     * 生成 UPDATE。
     *
     * @param statement 语句
     * @return 转换结果
     */
    private SqlTransferResult update(SqlTransferStatement statement) {
        Renderer renderer = new Renderer();
        StringBuilder sb = new StringBuilder("MATCH (").append(VAR).append(':')
                .append(label(statement.table())).append(')');
        if (statement.hasWhere()) {
            sb.append(" WHERE ").append(renderer.where(statement.where()));
        }
        sb.append(" SET ");
        int index = 0;
        for (Map.Entry<String, Object> entry : statement.values().entrySet()) {
            if (index++ > 0) {
                sb.append(", ");
            }
            sb.append(VAR).append('.').append(property(entry.getKey()))
                    .append(" = ").append(renderer.param(entry.getValue()));
        }
        return SqlTransferResult.of(LANGUAGE, sb.toString(), renderer.params);
    }

    /**
     * 生成 DELETE。
     *
     * @param statement 语句
     * @return 转换结果
     */
    private SqlTransferResult delete(SqlTransferStatement statement) {
        Renderer renderer = new Renderer();
        StringBuilder sb = new StringBuilder("MATCH (").append(VAR).append(':')
                .append(label(statement.table())).append(')');
        if (statement.hasWhere()) {
            sb.append(" WHERE ").append(renderer.where(statement.where()));
        }
        sb.append(" DETACH DELETE ").append(VAR);
        return SqlTransferResult.of(LANGUAGE, sb.toString(), renderer.params);
    }

    /**
     * 追加 ORDER BY / SKIP / LIMIT。
     *
     * @param sb        输出
     * @param statement 语句
     */
    private void appendOrderAndPaging(StringBuilder sb, SqlTransferStatement statement,
                                      List<String> aliases) {
        if (!statement.sorts().isEmpty()) {
            sb.append(" ORDER BY ");
            for (int i = 0; i < statement.sorts().size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                SqlTransferStatement.Sort sort = statement.sorts().get(i);
                if (aliases.contains(sort.column())) {
                    sb.append(sort.column());
                } else {
                    sb.append(VAR).append('.').append(property(sort.column()));
                }
                sb.append(sort.desc() ? " DESC" : " ASC");
            }
        }
        if (statement.offset() > 0) {
            sb.append(" SKIP ").append(statement.offset());
        }
        if (statement.limit() > 0) {
            sb.append(" LIMIT ").append(statement.limit());
        }
    }

    // ==================== 反向 ====================

    /**
     * 反向解析 MATCH…RETURN。
     *
     * @param label 节点标签
     * @param where WHERE 树，可为 null
     * @param tail  RETURN 之后的部分
     * @param skip  SKIP（0 表示未声明）
     * @param limit LIMIT（0 表示未声明）
     * @return 可移植语句
     */
    private SqlTransferStatement reverseSelect(String label, BTreeNode where, String tail,
                                               int skip, int limit) {
        int cut = minIndex(tail, "ORDER BY", "SKIP", "LIMIT");
        String projection = cut < 0 ? tail.trim() : tail.substring(0, cut).trim();
        String leftover = cut < 0 ? "" : tail.substring(cut).trim();
        List<SqlTransferStatement.Sort> sorts = new ArrayList<>();
        int offset = skip;
        int size = limit;
        if (leftover.startsWith("ORDER BY")) {
            String orderText = leftover.substring("ORDER BY".length()).trim();
            int next = minIndex(orderText, "SKIP", "LIMIT");
            String orderOnly = next < 0 ? orderText : orderText.substring(0, next).trim();
            leftover = next < 0 ? "" : orderText.substring(next).trim();
            for (String item : orderOnly.split(",")) {
                String[] parts = item.trim().split("\\s+");
                if (parts.length == 0 || parts[0].isBlank()) {
                    continue;
                }
                boolean desc = parts.length > 1 && "DESC".equalsIgnoreCase(parts[1]);
                sorts.add(new SqlTransferStatement.Sort(stripVar(parts[0]), desc));
            }
        }
        offset = keywordInt(leftover, "SKIP", offset);
        size = keywordInt(leftover, "LIMIT", size);
        List<SqlTransferStatement.Projection> projections = new ArrayList<>();
        boolean selectAll = VAR.equals(projection.trim());
        if (!selectAll) {
            if (projection.startsWith(VAR + "{") && projection.endsWith("}")) {
                String inner = projection.substring((VAR + "{").length(), projection.length() - 1);
                for (String item : inner.split(",")) {
                    String column = item.trim();
                    if (column.isEmpty()) {
                        continue;
                    }
                    projections.add(new SqlTransferStatement.Projection(
                            BTreeNode.column(stripVar(column)), null));
                }
            } else {
                for (String item : splitTopLevel(projection, ',')) {
                    String text = item.trim();
                    if (text.isEmpty()) {
                        continue;
                    }
                    String alias = null;
                    int asIdx = indexOfKeyword(text, "AS");
                    if (asIdx >= 0) {
                        alias = text.substring(asIdx + 2).trim();
                        text = text.substring(0, asIdx).trim();
                    }
                    if (!text.startsWith(VAR + ".")) {
                        throw new UnsupportedOperationException(
                                "无法反向解析投影（函数/聚合投影目前只支持正向转换）: " + text);
                    }
                    projections.add(new SqlTransferStatement.Projection(
                            BTreeNode.column(stripVar(text)), alias));
                }
            }
        }
        return SqlTransferStatement.select(label, projections, where, sorts, List.of(), null, size, offset);
    }

    /**
     * 反向解析 MATCH…SET。
     *
     * @param label  标签
     * @param where  WHERE 树
     * @param tail   SET 之后的部分
     * @param params 参数
     * @return 可移植语句
     */
    private SqlTransferStatement reverseUpdate(String label, BTreeNode where, String tail,
                                               List<Object> params) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (String item : splitTopLevel(tail, ',')) {
            int eq = item.indexOf('=');
            if (eq < 0) {
                throw new IllegalArgumentException("SET 赋值缺少 '=': " + item);
            }
            String column = stripVar(item.substring(0, eq).trim());
            values.put(column, parseValue(item.substring(eq + 1).trim(), params));
        }
        return SqlTransferStatement.update(label, values, where);
    }

    /**
     * 反向解析 CREATE / UNWIND…CREATE。
     *
     * @param text   Cypher 文本
     * @param params 参数
     * @return 可移植语句
     */
    @SuppressWarnings("unchecked")
    private SqlTransferStatement reverseInsert(String text, List<Object> params) {
        if (text.startsWith("UNWIND")) {
            int createAt = text.indexOf("CREATE");
            if (createAt < 0) {
                throw new IllegalArgumentException("UNWIND 之后缺少 CREATE: " + abbreviate(text));
            }
            String labelPart = text.substring(createAt);
            String label = parseLabelOnly(labelPart);
            Object rowsValue = params.isEmpty() ? null : params.get(0);
            if (!(rowsValue instanceof Collection<?> rows)) {
                throw new IllegalArgumentException("UNWIND 需要第 1 个参数是行集合");
            }
            List<String> columns = new ArrayList<>();
            List<List<Object>> values = new ArrayList<>();
            boolean first = true;
            for (Object row : rows) {
                if (!(row instanceof Map<?, ?> map)) {
                    throw new IllegalArgumentException("UNWIND 的行必须是 Map: " + row);
                }
                List<Object> line = new ArrayList<>();
                if (first) {
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        columns.add(String.valueOf(entry.getKey()));
                        line.add(entry.getValue());
                    }
                    first = false;
                } else {
                    for (String column : columns) {
                        line.add(map.get(column));
                    }
                }
                values.add(line);
            }
            return SqlTransferStatement.insert(label, columns, values);
        }
        String label = parseLabelOnly(text);
        int brace = text.indexOf('{');
        int endBrace = text.lastIndexOf('}');
        if (brace < 0 || endBrace < brace) {
            throw new IllegalArgumentException("CREATE 必须带属性映射: " + abbreviate(text));
        }
        List<String> columns = new ArrayList<>();
        List<Object> row = new ArrayList<>();
        for (String item : splitTopLevel(text.substring(brace + 1, endBrace), ',')) {
            int colon = item.indexOf(':');
            if (colon < 0) {
                throw new IllegalArgumentException("CREATE 属性缺少 ':': " + item);
            }
            columns.add(item.substring(0, colon).trim());
            row.add(parseValue(item.substring(colon + 1).trim(), params));
        }
        return SqlTransferStatement.insert(label, columns, List.of(row));
    }

    /**
     * 从 CREATE/UNWIND 文本中取标签。
     *
     * @param text 文本
     * @return 标签
     */
    private String parseLabelOnly(String text) {
        int open = text.indexOf('(');
        int colon = text.indexOf(':', open);
        if (open < 0 || colon < 0) {
            throw new IllegalArgumentException("无法解析节点标签: " + abbreviate(text));
        }
        int start = colon + 1;
        while (start < text.length() && Character.isWhitespace(text.charAt(start))) {
            start++;
        }
        if (start < text.length() && text.charAt(start) == '`') {
            int end = text.indexOf('`', start + 1);
            if (end < 0) {
                throw new IllegalArgumentException("节点标签未闭合: " + abbreviate(text));
            }
            return text.substring(start + 1, end).replace("``", "`");
        }
        int end = start;
        while (end < text.length() && (Character.isLetterOrDigit(text.charAt(end))
                || text.charAt(end) == '_')) {
            end++;
        }
        if (end == start) {
            throw new IllegalArgumentException("无法解析节点标签: " + abbreviate(text));
        }
        return text.substring(start, end);
    }

    /**
     * 解析 WHERE 文本（先把 {@code $pN} 换成字面量再交给 Cypher 表达式解析器）。
     *
     * @param text   WHERE 文本
     * @param params 参数
     * @return 条件树（列名已去掉 {@code n.} 前缀）
     */
    private BTreeNode parseWhere(String text, List<Object> params) {
        Matcher matcher = PARAM.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String literal = literalOf(Integer.parseInt(matcher.group(1)), params);
            matcher.appendReplacement(sb, Matcher.quoteReplacement(literal));
        }
        matcher.appendTail(sb);
        return normalizeLike(stripVar(whereParser.parse(sb.toString())));
    }

    /**
     * 把本类生成的 {@code =~} 正则还原成 LIKE 条件（反向解析用）。
     *
     * <p>正向把 LIKE 渲染成 `{@code =~ '(?s)^…$'}`，只认这一种形状；
     * 其它正则保持 {@code =~} 原样，不做猜测。</p>
     *
     * @param node 表达式树
     * @return 规范化后的表达式树
     */
    private BTreeNode normalizeLike(BTreeNode node) {
        if (node == null) {
            return null;
        }
        return switch (node.getType()) {
            case LOGIC -> BTreeNode.logic(node.getOperator(), normalizeLike(node.getLeft()),
                    normalizeLike(node.getRight()));
            case NOT -> BTreeNode.not(normalizeLike(node.getRight()));
            case COMPARE -> normalizeCompare(node);
            default -> node;
        };
    }

    /**
     * 单个比较节点的 LIKE 还原。
     *
     * @param node 比较节点
     * @return 规范化节点
     */
    private BTreeNode normalizeCompare(BTreeNode node) {
        BTreeNode left = normalizeLike(node.getLeft());
        BTreeNode right = normalizeLike(node.getRight());
        if ("=~".equals(node.getOperator()) && right != null && right.getValue() instanceof String regex
                && regex.startsWith("(?s)^") && regex.endsWith("$")) {
            return BTreeNode.compare("LIKE", left, BTreeNode.value(regexToLike(regex)));
        }
        return BTreeNode.compare(node.getOperator(), left, right);
    }

    /**
     * 把 {@code (?s)^…$} 正则还原成 SQL LIKE 模式。
     *
     * @param regex 正则
     * @return LIKE 模式
     */
    private static String regexToLike(String regex) {
        String body = regex.substring(5, regex.length() - 1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < body.length(); i++) {
            char ch = body.charAt(i);
            if (ch == '\\' && i + 1 < body.length()) {
                sb.append(body.charAt(++i));
                continue;
            }
            if (ch == '.') {
                if (i + 1 < body.length() && body.charAt(i + 1) == '*') {
                    sb.append('%');
                    i++;
                } else {
                    sb.append('_');
                }
                continue;
            }
            sb.append(ch);
        }
        return sb.toString();
    }

    /**
     * 递归去掉列名的 {@code n.} 前缀。
     *
     * @param node 节点
     * @return 新节点
     */
    private BTreeNode stripVar(BTreeNode node) {
        if (node == null) {
            return null;
        }
        return switch (node.getType()) {
            case LOGIC -> BTreeNode.logic(node.getOperator(), stripVar(node.getLeft()), stripVar(node.getRight()));
            case NOT -> BTreeNode.not(stripVar(node.getRight()));
            case COMPARE -> BTreeNode.compare(node.getOperator(), stripVar(node.getLeft()), stripVar(node.getRight()));
            case COLUMN -> BTreeNode.column(stripVar(node.getOperator()));
            case FUNCTION -> {
                List<BTreeNode> children = new ArrayList<>();
                for (BTreeNode child : node.getChildren()) {
                    children.add(stripVar(child));
                }
                // Cypher 函数名回映成 SQL（toLower → lower、size → length 等），
                // 与正向 cypherFunction 的映射一一对应
                yield BTreeNode.function(sqlFunction(node.getOperator()),
                        children.toArray(new BTreeNode[0]));
            }
            default -> node;
        };
    }

    /**
     * 去掉列名/排序列的 {@code n.} 前缀。
     *
     * @param name 列名
     * @return 裸列名
     */
    private static String stripVar(String name) {
        String trimmed = name.trim();
        if (trimmed.startsWith(VAR + ".")) {
            return trimmed.substring(2);
        }
        return trimmed;
    }

    /**
     * Cypher 函数名回映成 SQL 函数名（与 {@link #cypherFunction} 的映射一一对应）。
     * 不认识的函数保留原名：反向只承诺还原本转换器自己生成的形状，
     * 手工写的 Cypher 未知函数不做猜测。
     *
     * @param cypherName Cypher 函数名
     * @return SQL 函数名
     */
    static String sqlFunction(String cypherName) {
        return switch (cypherName.toLowerCase(Locale.ROOT)) {
            case "tolower" -> "lower";
            case "toupper" -> "upper";
            case "size" -> "length";
            case "trim" -> "trim";
            case "abs" -> "abs";
            case "round" -> "round";
            case "ceil" -> "ceil";
            case "floor" -> "floor";
            case "coalesce" -> "coalesce";
            case "datetime", "now" -> "now";
            case "count" -> "count";
            case "sum" -> "sum";
            case "avg" -> "avg";
            case "min" -> "min";
            case "max" -> "max";
            default -> cypherName;
        };
    }

    /**
     * 解析取值（字面量或 {@code $pN}）。
     *
     * @param text   取值文本
     * @param params 参数
     * @return 值
     */
    private static Object parseValue(String text, List<Object> params) {
        Matcher matcher = PARAM.matcher(text);
        if (matcher.matches()) {
            return paramOf(Integer.parseInt(matcher.group(1)), params);
        }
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
            // 继续尝试浮点
        }
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException ignored) {
            return text;
        }
    }

    /**
     * 按序号取参数。
     *
     * @param index  序号
     * @param params 参数
     * @return 参数值
     */
    private static Object paramOf(int index, List<Object> params) {
        if (index < 0 || index >= params.size()) {
            throw new IllegalArgumentException("缺少参数 $p" + index + "（已提供 " + params.size() + " 个）");
        }
        return params.get(index);
    }

    /**
     * 参数值的 Cypher 字面量（用于把 $pN 代回表达式文本）。
     *
     * <p>集合要展开成 Cypher 列表 {@code [a, b]}，否则 {@code IN $p0} 无法还原成列表条件。</p>
     *
     * @param index  序号
     * @param params 参数
     * @return 字面量文本
     */
    private static String literalOf(int index, List<Object> params) {
        Object value = paramOf(index, params);
        if (value instanceof java.util.Collection<?> collection) {
            StringBuilder sb = new StringBuilder("[");
            int i = 0;
            for (Object item : collection) {
                if (i++ > 0) {
                    sb.append(", ");
                }
                sb.append(SqlStatements.literal(item));
            }
            return sb.append(']').toString();
        }
        if (value != null && value.getClass().isArray()) {
            StringBuilder sb = new StringBuilder("[");
            int length = java.lang.reflect.Array.getLength(value);
            for (int i = 0; i < length; i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(SqlStatements.literal(java.lang.reflect.Array.get(value, i)));
            }
            return sb.append(']').toString();
        }
        return SqlStatements.literal(value);
    }

    /**
     * 解析 SKIP n。
     *
     * @param text     文本
     * @param fallback 缺省值
     * @return 偏移
     */
    private static int keywordInt(String text, String keyword, int fallback) {
        if (text == null || text.isBlank() || !text.startsWith(keyword)) {
            return fallback;
        }
        String rest = text.substring(keyword.length()).trim();
        int space = rest.indexOf(' ');
        String value = space < 0 ? rest : rest.substring(0, space);
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(keyword + " 需要整数，实际: " + value);
        }
    }

    /**
     * 在顶层（忽略引号与括号内）查找第一个命中的子句。
     *
     * @param text      文本
     * @param candidates 候选子句
     * @return 最小下标，未命中返回 -1
     */
    private static int minIndex(String text, String... candidates) {
        int best = -1;
        for (String candidate : candidates) {
            int index = indexOfKeyword(text, candidate);
            if (index >= 0 && (best < 0 || index < best)) {
                best = index;
            }
        }
        return best;
    }

    /**
     * 在顶层查找关键字（要求两侧为空白或边界）。
     *
     * @param text    文本
     * @param keyword 关键字
     * @return 下标，未命中返回 -1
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
                continue;
            }
            if (ch == ')' || ch == ']' || ch == '}') {
                depth--;
                continue;
            }
            if (depth != 0 || !text.regionMatches(true, i, keyword, 0, keyword.length())) {
                continue;
            }
            boolean beforeOk = i == 0 || Character.isWhitespace(text.charAt(i - 1));
            int end = i + keyword.length();
            boolean afterOk = end == text.length() || Character.isWhitespace(text.charAt(end));
            if (beforeOk && afterOk) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 按顶层逗号切分（忽略括号内的逗号）。
     *
     * @param text 文本
     * @param separator 分隔符
     * @return 片段
     */
    private static List<String> splitTopLevel(String text, char separator) {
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
            if (ch == '(' || ch == '[' || ch == '{') {
                depth++;
            } else if (ch == ')' || ch == ']' || ch == '}') {
                depth--;
            } else if (ch == separator && depth == 0) {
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
     * 渲染节点标签（反引号包裹，内部反引号加倍）。
     *
     * @param table 表名
     * @return 标签文本
     */
    static String label(String table) {
        if (table == null || table.isBlank()) {
            throw new IllegalArgumentException("节点标签不能为空");
        }
        if (!SqlName.isSimple(table)) {
            throw new IllegalArgumentException("非法标签名: " + table);
        }
        return "`" + table.replace("`", "``") + "`";
    }

    /**
     * 去掉标签的反引号。
     *
     * @param text 标签文本
     * @return 裸标签
     */
    static String unquoteLabel(String text) {
        String trimmed = text.trim();
        if (trimmed.startsWith("`") && trimmed.endsWith("`") && trimmed.length() >= 2) {
            return trimmed.substring(1, trimmed.length() - 1).replace("``", "`");
        }
        return trimmed;
    }

    /**
     * 校验属性名。
     *
     * @param name 属性名
     * @return 属性名
     */
    static String property(String name) {
        if (!SqlName.isSimple(name)) {
            throw new IllegalArgumentException("非法属性名: " + name);
        }
        return name;
    }

    /**
     * 截断长文本用于报错。
     *
     * @param text 文本
     * @return 截断文本
     */
    private static String abbreviate(String text) {
        String normalized = text.replace('\n', ' ').trim();
        return normalized.length() <= 120 ? normalized : normalized.substring(0, 117) + "...";
    }

    /**
     * WHERE 渲染器：收集参数并输出 {@code $pN} 占位。
     */
    private static final class Renderer {

        /**
         * 参数列表。
         */
        private final List<Object> params = new ArrayList<>();

        /**
         * 追加参数并返回占位。
         *
         * @param value 参数值
         * @return 占位文本
         */
        String param(Object value) {
            params.add(value);
            return "$p" + (params.size() - 1);
        }

        /**
         * 渲染条件树。
         *
         * @param node 条件树
         * @return Cypher WHERE 片段
         */
        String where(BTreeNode node) {
            if (node == null) {
                return "";
            }
            return switch (node.getType()) {
                case LOGIC -> "(" + where(node.getLeft()) + " " + node.getOperator() + " "
                        + where(node.getRight()) + ")";
                case NOT -> "(NOT " + where(node.getRight()) + ")";
                case COMPARE -> compare(node);
                case COLUMN -> VAR + "." + property(stripVar(node.getOperator()));
                case VALUE -> param(node.getValue());
                case FUNCTION -> function(node);
                case RAW -> node.getOperator();
            };
        }

        /**
         * 渲染比较。
         *
         * @param node 比较节点
         * @return 片段
         */
        private String compare(BTreeNode node) {
            String left = where(node.getLeft());
            String op = node.getOperator() == null ? "" : node.getOperator().trim();
            String upper = op.toUpperCase(Locale.ROOT);
            return switch (upper) {
                case "IS NULL", "IS NOT NULL" -> left + " " + upper;
                case "LIKE" -> left + " =~ " + param(SqlLike.toRegex(asText(node.getRight())));
                case "NOT LIKE" -> "NOT " + left + " =~ " + param(SqlLike.toRegex(asText(node.getRight())));
                case "IN" -> left + " IN " + param(asList(node.getRight()));
                case "NOT IN" -> "NOT " + left + " IN " + param(asList(node.getRight()));
                case "BETWEEN" -> between(left, node.getRight(), false);
                case "NOT BETWEEN" -> between(left, node.getRight(), true);
                case "CONTAINS", "STARTS WITH", "ENDS WITH", "=~" ->
                        left + " " + upper + " " + value(node.getRight());
                default -> left + " " + op + " " + value(node.getRight());
            };
        }

        /**
         * 渲染 BETWEEN。
         *
         * @param left 左值文本
         * @param range 区间节点
         * @param not 是否 NOT BETWEEN
         * @return 片段
         */
        private String between(String left, BTreeNode range, boolean not) {
            if (range == null || range.getLeft() == null || range.getRight() == null) {
                throw new IllegalArgumentException("BETWEEN 需要上下界");
            }
            String prefix = not ? "NOT (" : "(";
            return prefix + left + " >= " + value(range.getLeft())
                    + " AND " + left + " <= " + value(range.getRight()) + ")";
        }

        /**
         * 渲染右值：字面量直接内联，列引用走属性。
         *
         * @param node 节点
         * @return 片段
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
         * 取节点文本值（用于 LIKE 模式）。
         *
         * @param node 节点
         * @return 文本
         */
        private static String asText(BTreeNode node) {
            Object value = node == null ? null : node.getValue();
            return value == null ? null : String.valueOf(value);
        }

        /**
         * 取 IN 取值集合。
         *
         * @param node 节点
         * @return 集合
         */
        private static Collection<?> asList(BTreeNode node) {
            if (node == null) {
                throw new IllegalArgumentException("IN 缺少取值列表");
            }
            Object value = node.getValue();
            if (value instanceof Collection<?> collection) {
                return collection;
            }
            if (value instanceof String text) {
                return parseInlineList(text);
            }
            throw new IllegalArgumentException("IN 取值必须是集合: " + value);
        }

        /**
         * 解析 {@code (1, 'a')} 形式的列表文本。
         *
         * @param text 列表文本
         * @return 取值集合
         */
        private static List<Object> parseInlineList(String text) {
            String inner = text.trim();
            if (inner.startsWith("(") && inner.endsWith(")")) {
                inner = inner.substring(1, inner.length() - 1);
            }
            List<Object> values = new ArrayList<>();
            if (inner.isBlank()) {
                return values;
            }
            for (String item : splitTopLevel(inner, ',')) {
                values.add(parseValue(item, List.of()));
            }
            return values;
        }

        /**
         * 渲染函数调用。
         *
         * @param node 函数节点
         * @return 片段
         */
        private String function(BTreeNode node) {
            StringBuilder sb = new StringBuilder(cypherFunction(node.getOperator())).append('(');
            List<BTreeNode> children = node.getChildren();
            for (int i = 0; i < children.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(where(children.get(i)));
            }
            return sb.append(')').toString();
        }

        /**
         * 渲染 HAVING：聚合函数/列若命中投影别名，改写成别名。
         *
         * @param node    条件树
         * @param aliases 表达式文本 → 别名
         * @return 片段
         */
        String having(BTreeNode node, Map<String, String> aliases) {
            if (node == null) {
                return "";
            }
            if (node.getType() == BTreeNode.Type.FUNCTION || node.getType() == BTreeNode.Type.COLUMN) {
                String text = where(node);
                return aliases.getOrDefault(text, text);
            }
            if (node.getType() == BTreeNode.Type.LOGIC) {
                return "(" + having(node.getLeft(), aliases) + " " + node.getOperator() + " "
                        + having(node.getRight(), aliases) + ")";
            }
            if (node.getType() == BTreeNode.Type.NOT) {
                return "(NOT " + having(node.getRight(), aliases) + ")";
            }
            if (node.getType() == BTreeNode.Type.COMPARE) {
                String left = having(node.getLeft(), aliases);
                String op = node.getOperator() == null ? "=" : node.getOperator().trim();
                String upper = op.toUpperCase(Locale.ROOT);
                if ("IS NULL".equals(upper) || "IS NOT NULL".equals(upper)) {
                    return left + " " + upper;
                }
                if ("IN".equals(upper) || "NOT IN".equals(upper)
                        || "BETWEEN".equals(upper) || "NOT BETWEEN".equals(upper)) {
                    return where(node);
                }
                return left + " " + op + " " + having(node.getRight(), aliases);
            }
            return where(node);
        }
    }

    /**
     * SQL 函数名映射为 Cypher 函数名；不认识的函数显式拒绝。
     *
     * @param name SQL 函数名
     * @return Cypher 函数名
     */
    static String cypherFunction(String name) {
        return switch (name.toUpperCase(Locale.ROOT)) {
            case "LOWER" -> "toLower";
            case "UPPER" -> "toUpper";
            case "LENGTH" -> "size";
            case "TRIM" -> "trim";
            case "ABS" -> "abs";
            case "ROUND" -> "round";
            case "CEIL", "CEILING" -> "ceil";
            case "FLOOR" -> "floor";
            case "COALESCE" -> "coalesce";
            case "COUNT" -> "count";
            case "SUM" -> "sum";
            case "AVG" -> "avg";
            case "MIN" -> "min";
            case "MAX" -> "max";
            case "NOW" -> "datetime";
            default -> throw new UnsupportedOperationException("Cypher 转换器不支持函数: " + name);
        };
    }
}
