package com.chua.redis.support.transfer;

import com.chua.common.support.lang.ast.BTreeNode;
import com.chua.common.support.lang.ast.parser.SqlExpressionParser;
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
 * SQL ↔ RediSearch 转换器。
 *
 * <p>RediSearch 不是通用查询语言：检索是 {@code FT.SEARCH}/{@code FT.AGGREGATE} 命令，
 * 写入是文档哈希的 {@code HSET}，删除是按文档键 {@code DEL}。因此本转换器的产物是
 * <b>Redis 命令文本</b>（可按空白切分为参数直接下发），而不是表达式。</p>
 *
 * <p>正向产物示例：</p>
 * <pre>
 *   SELECT * FROM idx:user WHERE name = 'tom' AND age &gt;= 18 LIMIT 0 10
 *   → FT.SEARCH idx:user "(@name:{tom} @age:[18 +inf])" LIMIT 0 10
 *
 *   INSERT INTO user (id, name) VALUES (1, 'tom')
 *   → HSET user:1 id 1 name tom
 *
 *   UPDATE user SET name = 'jerry' WHERE id = 1
 *   → HSET user:1 name jerry
 *
 *   DELETE FROM user WHERE id = 1
 *   → DEL user:1
 *
 *   SELECT id, COUNT(*) AS c FROM user GROUP BY id
 *   → FT.AGGREGATE user "*" GROUPBY 1 @id REDUCE COUNT 0 AS c
 * </pre>
 *
 * <p>能力边界：UPDATE/DELETE 必须以主键等值条件定位文档键（{@code id = 值}），
 * 条件更新/条件删除在 RediSearch 里需要额外索引维护，本转换器显式拒绝而不是猜。
 * 排序通过 {@code FT.SEARCH … SORTBY} 表达，分页为 {@code LIMIT offset num}。</p>
 *
 * <p>聚合走 {@code FT.AGGREGATE}：GROUP BY 列 → {@code GROUPBY n @a …}，
 * COUNT/SUM/AVG/MIN/MAX → {@code REDUCE … AS 别名}，聚合别名排序 → {@code SORTBY @别名}；
 * RediSearch 没有 HAVING（后置聚合过滤），带 HAVING 的查询显式拒绝。
 * 标量函数（如 {@code LOWER}）的投影与条件在 RediSearch 里没有对应语法，同样显式拒绝。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("redisearch")
public class RediSearchTransferConnector implements SqlTransferConnector {

    /**
     * 语言标识。
     */
    private static final String LANGUAGE = "redisearch";

    /**
     * 主键列名。
     */
    private static final String ID = "id";

    /**
     * FT.SEARCH 命令片段。
     */
    private static final Pattern FT_SEARCH = Pattern.compile(
            "FT\\.SEARCH\\s+(\\S+)\\s+\"(.*)\"(?:\\s+SORTBY\\s+(\\S+)\\s+(ASC|DESC))?(?:\\s+LIMIT\\s+(\\d+)\\s+(\\d+))?",
            Pattern.CASE_INSENSITIVE);

    /**
     * FT.AGGREGATE 命令片段（尾段按 token 解析）。
     */
    private static final Pattern FT_AGGREGATE = Pattern.compile(
            "FT\\.AGGREGATE\\s+(\\S+)\\s+\"(.*)\"(.*)", Pattern.CASE_INSENSITIVE);

    /**
     * HSET 命令片段。
     */
    private static final Pattern HSET = Pattern.compile("HSET\\s+(\\S+)\\s+(.*)", Pattern.CASE_INSENSITIVE);

    /**
     * DEL 命令片段。
     */
    private static final Pattern DEL = Pattern.compile("DEL\\s+(\\S+)", Pattern.CASE_INSENSITIVE);

    /**
     * GROUP BY 文本解析器（只认裸列）。
     */
    private final SqlExpressionParser sqlParser = new SqlExpressionParser();

    @Override
    public String language() {
        return LANGUAGE;
    }

    @Override
    public SqlTransferCapability capability() {
        return new SqlTransferCapability(true, true, true, true, true, true, true,
                "UPDATE/DELETE 只支持按主键等值定位文档键；排序以 SORTBY 表达，分页以 LIMIT 表达");
    }

    @Override
    public SqlTransferResult translate(SqlTransferStatement statement) {
        capability().check(statement);
        if (statement.hasGrouping() || statement.hasAggregates()) {
            return aggregate(statement);
        }
        if (statement.hasExpressions()) {
            throw new UnsupportedOperationException(
                    "RediSearch 转换器不支持标量函数投影（仅支持 count/sum/avg/min/max 聚合与 GROUP BY，走 FT.AGGREGATE）");
        }
        return switch (statement.type()) {
            case SELECT -> select(statement);
            case INSERT -> insert(statement);
            case UPDATE -> update(statement);
            case DELETE -> delete(statement);
        };
    }

    @Override
    public SqlTransferStatement reverse(SqlTransferResult result) {
        String command = result.statement().trim();
        Matcher aggregate = FT_AGGREGATE.matcher(command);
        if (aggregate.matches()) {
            return reverseAggregate(aggregate);
        }
        Matcher search = FT_SEARCH.matcher(command);
        if (search.matches()) {
            return reverseSearch(search);
        }
        Matcher hset = HSET.matcher(command);
        if (hset.matches()) {
            return reverseHset(hset.group(1), hset.group(2));
        }
        Matcher del = DEL.matcher(command);
        if (del.matches()) {
            return reverseDel(del.group(1));
        }
        throw new IllegalArgumentException("无法识别的 RediSearch 命令: " + abbreviate(command)
                + "（支持 FT.SEARCH / FT.AGGREGATE / HSET / DEL）");
    }

    // ==================== 正向 ====================

    /**
     * 生成 SELECT（FT.SEARCH）。
     *
     * @param statement 语句
     * @return 转换结果
     */
    private SqlTransferResult select(SqlTransferStatement statement) {
        StringBuilder sb = new StringBuilder("FT.SEARCH ")
                .append(index(statement.table()))
                .append(" \"").append(filter(statement.where())).append('"');
        if (!statement.sorts().isEmpty()) {
            SqlTransferStatement.Sort sort = statement.sorts().get(0);
            if (statement.sorts().size() > 1) {
                throw new UnsupportedOperationException("FT.SEARCH 的 SORTBY 只接受一个字段");
            }
            sb.append(" SORTBY ").append(field(sort.column())).append(sort.desc() ? " DESC" : " ASC");
        }
        if (statement.hasPaging()) {
            int size = statement.limit() > 0 ? statement.limit() : 10;
            sb.append(" LIMIT ").append(statement.offset()).append(' ').append(size);
        }
        return SqlTransferResult.of(LANGUAGE, sb.toString());
    }

    /**
     * 生成 SELECT 聚合（FT.AGGREGATE）。
     *
     * @param statement 语句
     * @return 转换结果
     */
    private SqlTransferResult aggregate(SqlTransferStatement statement) {
        if (statement.having() != null) {
            throw new UnsupportedOperationException(
                    "RediSearch 的 FT.AGGREGATE 没有 HAVING（后置聚合过滤），请先取回结果再过滤");
        }
        if (statement.selectAll()) {
            throw new UnsupportedOperationException("聚合查询必须显式列出投影列");
        }
        StringBuilder sb = new StringBuilder("FT.AGGREGATE ")
                .append(index(statement.table()))
                .append(" \"").append(filter(statement.where())).append('"');
        List<String> groupColumns = groupColumns(statement);
        if (!groupColumns.isEmpty()) {
            sb.append(" GROUPBY ").append(groupColumns.size());
            for (String column : groupColumns) {
                sb.append(" @").append(field(column));
            }
        }
        for (int i = 0; i < statement.projections().size(); i++) {
            SqlTransferStatement.Projection projection = statement.projections().get(i);
            if (projection.isPlainColumn()) {
                String column = projection.expression().getOperator();
                if (!groupColumns.contains(column)) {
                    throw new UnsupportedOperationException(
                            "RediSearch 聚合查询中非聚合列必须出现在 GROUP BY: " + column);
                }
                continue;
            }
            BTreeNode expression = projection.expression();
            if (expression.getType() != BTreeNode.Type.FUNCTION) {
                throw new UnsupportedOperationException("RediSearch 聚合查询只支持列与聚合函数投影");
            }
            reduce(sb, expression, projection.alias(), i);
        }
        if (!statement.sorts().isEmpty()) {
            sb.append(" SORTBY ").append(statement.sorts().size());
            for (SqlTransferStatement.Sort sort : statement.sorts()) {
                sb.append(" @").append(sort.column()).append(sort.desc() ? " DESC" : " ASC");
            }
        }
        if (statement.hasPaging()) {
            int size = statement.limit() > 0 ? statement.limit() : 10;
            sb.append(" LIMIT ").append(statement.offset()).append(' ').append(size);
        }
        return SqlTransferResult.of(LANGUAGE, sb.toString());
    }

    /**
     * 解析 GROUP BY 列名（只允许裸列）。
     *
     * @param statement 语句
     * @return 列名列表
     */
    private List<String> groupColumns(SqlTransferStatement statement) {
        List<String> columns = new ArrayList<>();
        for (String group : statement.groupBy()) {
            BTreeNode node = sqlParser.parse(group);
            if (node.getType() != BTreeNode.Type.COLUMN) {
                throw new UnsupportedOperationException("RediSearch 的 GROUP BY 只支持列名: " + group);
            }
            columns.add(node.getOperator());
        }
        return columns;
    }

    /**
     * 渲染一个聚合投影为 REDUCE。
     *
     * @param sb         缓冲区
     * @param expression 聚合函数节点
     * @param alias      别名（可为 null）
     * @param index      投影下标（派生别名用）
     */
    private void reduce(StringBuilder sb, BTreeNode expression, String alias, int index) {
        String name = expression.getOperator();
        if (!SqlTransferStatement.isAggregateName(name)) {
            throw new UnsupportedOperationException("RediSearch 聚合查询不支持函数: " + name);
        }
        String reduce = name.toUpperCase(Locale.ROOT);
        String outAlias = alias != null ? alias : deriveAlias(name, index);
        List<BTreeNode> args = expression.getChildren();
        if ("COUNT".equals(reduce)) {
            sb.append(" REDUCE COUNT 0 AS ").append(outAlias);
            return;
        }
        if (args.size() != 1 || args.get(0).getType() != BTreeNode.Type.COLUMN) {
            throw new UnsupportedOperationException("RediSearch 的 " + reduce + " 需要单个列参数");
        }
        sb.append(" REDUCE ").append(reduce).append(" 1 @")
                .append(field(args.get(0).getOperator()))
                .append(" AS ").append(outAlias);
    }

    /**
     * 为无别名聚合派生别名。
     *
     * @param function 函数名
     * @param index    下标
     * @return 别名
     */
    private static String deriveAlias(String function, int index) {
        return function.toLowerCase(Locale.ROOT) + "_" + index;
    }

    /**
     * 生成 INSERT（HSET）。
     *
     * @param statement 语句
     * @return 转换结果
     */
    private SqlTransferResult insert(SqlTransferStatement statement) {
        List<List<Object>> rows = statement.rows();
        if (rows.size() != 1) {
            throw new UnsupportedOperationException("RediSearch 的插入一次只能写一个文档，请逐行调用");
        }
        List<Object> row = rows.get(0);
        int idIndex = statement.columns().indexOf(ID);
        if (idIndex < 0) {
            throw new IllegalArgumentException("RediSearch 插入必须包含 " + ID + " 列（文档键的一部分）");
        }
        Object id = row.get(idIndex);
        if (id == null) {
            throw new IllegalArgumentException("RediSearch 插入的 " + ID + " 不能为空");
        }
        StringBuilder sb = new StringBuilder("HSET ")
                .append(documentKey(statement.table(), id));
        for (int i = 0; i < statement.columns().size(); i++) {
            if (i == idIndex) {
                continue;
            }
            sb.append(' ').append(field(statement.columns().get(i)))
                    .append(' ').append(scalar(row.get(i)));
        }
        return SqlTransferResult.of(LANGUAGE, sb.toString());
    }

    /**
     * 生成 UPDATE（按主键 HSET）。
     *
     * @param statement 语句
     * @return 转换结果
     */
    private SqlTransferResult update(SqlTransferStatement statement) {
        Object id = idFromWhere(statement.where());
        StringBuilder sb = new StringBuilder("HSET ")
                .append(documentKey(statement.table(), id));
        for (Map.Entry<String, Object> entry : statement.values().entrySet()) {
            if (ID.equalsIgnoreCase(entry.getKey())) {
                continue;
            }
            sb.append(' ').append(field(entry.getKey()))
                    .append(' ').append(scalar(entry.getValue()));
        }
        return SqlTransferResult.of(LANGUAGE, sb.toString());
    }

    /**
     * 生成 DELETE（按主键 DEL）。
     *
     * @param statement 语句
     * @return 转换结果
     */
    private SqlTransferResult delete(SqlTransferStatement statement) {
        Object id = idFromWhere(statement.where());
        return SqlTransferResult.of(LANGUAGE, "DEL " + documentKey(statement.table(), id));
    }

    /**
     * 从 WHERE 中取主键等值。
     *
     * @param where WHERE 树
     * @return 主键值
     */
    private Object idFromWhere(BTreeNode where) {
        Object id = findId(where);
        if (id == null) {
            throw new UnsupportedOperationException("RediSearch 的更新/删除必须带 " + ID + " = 值 条件");
        }
        return id;
    }

    /**
     * 递归查找 {@code id = 值}。
     *
     * @param node 节点
     * @return 主键值，找不到返回 null
     */
    private Object findId(BTreeNode node) {
        if (node == null) {
            return null;
        }
        if (node.getType() == BTreeNode.Type.LOGIC) {
            Object left = findId(node.getLeft());
            return left != null ? left : findId(node.getRight());
        }
        if (node.getType() != BTreeNode.Type.COMPARE) {
            return null;
        }
        if (!"=".equals(node.getOperator())) {
            return null;
        }
        BTreeNode left = node.getLeft();
        if (left == null || left.getType() != BTreeNode.Type.COLUMN || !ID.equalsIgnoreCase(left.getOperator())) {
            return null;
        }
        BTreeNode right = node.getRight();
        return right == null ? null : right.getValue();
    }

    /**
     * 渲染条件（RediSearch 语法，值内联）。
     *
     * @param where WHERE 树
     * @return 查询文本；无条件时为 {@code *}
     */
    public String filter(BTreeNode where) {
        if (where == null) {
            return "*";
        }
        return render(where);
    }

    @Override
    public SqlTransferResult translatePredicate(BTreeNode predicate) {
        return SqlTransferResult.of(LANGUAGE, filter(predicate));
    }

    /**
     * 渲染节点。
     *
     * @param node 节点
     * @return 片段
     */
    private String render(BTreeNode node) {
        return switch (node.getType()) {
            case LOGIC -> "OR".equalsIgnoreCase(node.getOperator())
                    ? "(" + render(node.getLeft()) + "|" + render(node.getRight()) + ")"
                    : "(" + render(node.getLeft()) + " " + render(node.getRight()) + ")";
            case NOT -> "-(" + render(node.getRight()) + ")";
            case COMPARE -> renderCompare(node);
            case COLUMN -> "@" + field(node.getOperator()) + ":*";
            default -> throw new UnsupportedOperationException("RediSearch 不支持的条件节点: " + node.getType());
        };
    }

    /**
     * 渲染比较。
     *
     * @param node 比较节点
     * @return 片段
     */
    private String renderCompare(BTreeNode node) {
        BTreeNode leftNode = node.getLeft();
        if (leftNode == null || leftNode.getType() != BTreeNode.Type.COLUMN) {
            throw new UnsupportedOperationException("RediSearch 不支持函数条件，只支持字段名比较");
        }
        String name = "@" + field(leftNode.getOperator());
        String op = node.getOperator() == null ? "=" : node.getOperator().trim().toUpperCase(Locale.ROOT);
        BTreeNode right = node.getRight();
        return switch (op) {
            case "=" -> name + ":" + value(right);
            case "!=", "<>" -> "-" + name + ":" + value(right);
            case ">" -> name + ":[(" + scalar(rawValue(right)) + " +inf]";
            case ">=" -> name + ":[" + scalar(rawValue(right)) + " +inf]";
            case "<" -> name + ":[-inf (" + scalar(rawValue(right)) + "]";
            case "<=" -> name + ":[-inf " + scalar(rawValue(right)) + "]";
            case "LIKE" -> name + ":w'" + wildcard(rawValue(right), false) + "'";
            case "NOT LIKE" -> "-" + name + ":w'" + wildcard(rawValue(right), false) + "'";
            case "IN" -> inList(name, right, false);
            case "NOT IN" -> inList(name, right, true);
            case "BETWEEN" -> name + ":[" + scalar(rawValue(right.getLeft()))
                    + " " + scalar(rawValue(right.getRight())) + "]";
            case "NOT BETWEEN" -> "-" + name + ":[" + scalar(rawValue(right.getLeft()))
                    + " " + scalar(rawValue(right.getRight())) + "]";
            case "IS NULL" -> "-" + name + ":*";
            case "IS NOT NULL" -> name + ":*";
            case "CONTAINS" -> name + ":" + text(rawValue(right));
            default -> throw new UnsupportedOperationException("RediSearch 不支持操作符: " + op);
        };
    }

    /**
     * 渲染 IN 列表。
     *
     * @param name   字段
     * @param node   取值节点
     * @param negate 是否取反
     * @return 片段
     */
    private String inList(String name, BTreeNode node, boolean negate) {
        List<Object> values = values(node);
        if (values.isEmpty()) {
            // SQL 空集合语义：x IN () 恒假，x NOT IN () 恒真。
            return negate ? "*" : "(@" + name.substring(1) + ":* -" + name + ":*)";
        }
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append('|');
            }
            sb.append(name).append(':').append(scalarValue(values.get(i)));
        }
        sb.append(')');
        return negate ? "-" + sb : sb.toString();
    }

    /**
     * 按取值类型选择精确/TAG 或数值区间写法。
     *
     * @param node 取值节点
     * @return 片段
     */
    private String value(BTreeNode node) {
        return scalarValue(rawValue(node));
    }

    /**
     * 按取值类型选择精确/TAG 或数值区间写法。
     *
     * @param value 取值
     * @return 片段
     */
    private String scalarValue(Object value) {
        if (value instanceof Number) {
            return "[" + scalar(value) + " " + scalar(value) + "]";
        }
        return "{" + escapeTag(text(value)) + "}";
    }

    /**
     * 取节点原始值。
     *
     * @param node 节点
     * @return 值
     */
    private Object rawValue(BTreeNode node) {
        if (node == null) {
            throw new IllegalArgumentException("比较右侧缺少取值");
        }
        if (node.getType() == BTreeNode.Type.COLUMN) {
            throw new UnsupportedOperationException("RediSearch 不支持列对列比较");
        }
        return node.getValue();
    }

    /**
     * 取 IN 取值。
     *
     * @param node 取值节点
     * @return 取值
     */
    private List<Object> values(BTreeNode node) {
        Object value = node == null ? null : node.getValue();
        if (value instanceof Collection<?> collection) {
            return new ArrayList<>(collection);
        }
        if (value instanceof Object[] array) {
            return new ArrayList<>(java.util.Arrays.asList(array));
        }
        if (value instanceof String text) {
            return SqlStatements.parseInlineList(text);
        }
        throw new IllegalArgumentException("IN 取值必须是集合: " + value);
    }

    /**
     * 全文本取值（含空格时加引号）。
     *
     * @param value 值
     * @return 文本
     */
    private String text(Object value) {
        String text = value == null ? "" : String.valueOf(value);
        if (text.indexOf(' ') >= 0) {
            return "\"" + text.replace("\"", "\\\"") + "\"";
        }
        return escapeTag(text);
    }

    /**
     * LIKE 模式转 RediSearch 通配。
     *
     * @param value 值
     * @param keep   保留原样标志（当前未使用）
     * @return 通配文本
     */
    private String wildcard(Object value, boolean keep) {
        String text = value == null ? "" : String.valueOf(value);
        return text.replace("%", "*").replace("_", "?").replace("'", "\\'");
    }

    /**
     * 标量渲染（数字原样，字符串按需加引号）。
     *
     * @param value 值
     * @return 文本
     */
    private String scalar(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        String text = String.valueOf(value);
        if (text.isEmpty() || text.indexOf(' ') >= 0) {
            return "\"" + text.replace("\"", "\\\"") + "\"";
        }
        return text;
    }

    /**
     * TAG 值转义。
     *
     * @param text 文本
     * @return 转义文本
     */
    private String escapeTag(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (",.<>{}[]\"':;!@#$%^&*()-+=~|/\\ ".indexOf(ch) >= 0) {
                sb.append('\\');
            }
            sb.append(ch);
        }
        return sb.toString();
    }

    /**
     * 校验字段名。
     *
     * @param name 字段名
     * @return 字段名
     */
    private String field(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("字段名不能为空");
        }
        return name.trim();
    }

    /**
     * 索引名（表名即索引名）。
     *
     * @param table 表名
     * @return 索引名
     */
    private String index(String table) {
        if (table == null || table.isBlank()) {
            throw new IllegalArgumentException("索引名不能为空");
        }
        return table.trim();
    }

    /**
     * 文档键。
     *
     * @param table 表名
     * @param id    主键
     * @return 文档键
     */
    private String documentKey(String table, Object id) {
        return index(table) + ":" + id;
    }

    // ==================== 反向 ====================

    /**
     * 反向解析 FT.SEARCH。
     *
     * @param matcher 正则匹配结果
     * @return 可移植语句
     */
    private SqlTransferStatement reverseSearch(Matcher matcher) {
        String index = matcher.group(1);
        BTreeNode where = new RedisFilterParser(matcher.group(2)).parse();
        List<SqlTransferStatement.Sort> sorts = new ArrayList<>();
        if (matcher.group(3) != null) {
            sorts.add(new SqlTransferStatement.Sort(matcher.group(3),
                    "DESC".equalsIgnoreCase(matcher.group(4))));
        }
        int offset = matcher.group(5) == null ? 0 : Integer.parseInt(matcher.group(5));
        int limit = matcher.group(6) == null ? 0 : Integer.parseInt(matcher.group(6));
        return SqlTransferStatement.select(index, List.of(), true, where, sorts, limit, offset);
    }

    /**
     * 反向解析 FT.AGGREGATE。
     *
     * @param matcher 正则匹配结果
     * @return 可移植语句
     */
    private SqlTransferStatement reverseAggregate(Matcher matcher) {
        String index = matcher.group(1);
        BTreeNode where = new RedisFilterParser(matcher.group(2)).parse();
        List<String> tokens = tokenize(matcher.group(3));
        List<String> groupColumns = new ArrayList<>();
        List<SqlTransferStatement.Projection> aggregateProjections = new ArrayList<>();
        List<SqlTransferStatement.Sort> sorts = new ArrayList<>();
        int i = 0;
        if (i < tokens.size() && "GROUPBY".equalsIgnoreCase(tokens.get(i))) {
            i++;
            int columns = Integer.parseInt(tokens.get(i++));
            for (int k = 0; k < columns; k++) {
                groupColumns.add(stripAt(tokens.get(i++)));
            }
        }
        while (i < tokens.size() && "REDUCE".equalsIgnoreCase(tokens.get(i))) {
            i++;
            String function = tokens.get(i++).toUpperCase(Locale.ROOT);
            int argCount = Integer.parseInt(tokens.get(i++));
            List<String> args = new ArrayList<>();
            for (int k = 0; k < argCount; k++) {
                args.add(stripAt(tokens.get(i++)));
            }
            String alias = null;
            if (i < tokens.size() && "AS".equalsIgnoreCase(tokens.get(i))) {
                i++;
                alias = tokens.get(i++);
            }
            aggregateProjections.add(aggregateProjection(function, args, alias));
        }
        if (i < tokens.size() && "SORTBY".equalsIgnoreCase(tokens.get(i))) {
            i++;
            int count = Integer.parseInt(tokens.get(i++));
            for (int k = 0; k < count; k++) {
                String key = stripAt(tokens.get(i++));
                boolean desc = false;
                if (i < tokens.size() && ("ASC".equalsIgnoreCase(tokens.get(i))
                        || "DESC".equalsIgnoreCase(tokens.get(i)))) {
                    desc = "DESC".equalsIgnoreCase(tokens.get(i));
                    i++;
                }
                sorts.add(new SqlTransferStatement.Sort(key, desc));
            }
        }
        int offset = 0;
        int limit = 0;
        if (i < tokens.size() && "LIMIT".equalsIgnoreCase(tokens.get(i))) {
            i++;
            if (i + 1 < tokens.size()) {
                offset = Integer.parseInt(tokens.get(i++));
                limit = Integer.parseInt(tokens.get(i++));
            }
        }
        if (i != tokens.size()) {
            throw new IllegalArgumentException("FT.AGGREGATE 尾段无法解析: " + matcher.group(3));
        }
        List<SqlTransferStatement.Projection> projections = new ArrayList<>();
        for (String column : groupColumns) {
            projections.add(new SqlTransferStatement.Projection(BTreeNode.column(column), null));
        }
        projections.addAll(aggregateProjections);
        List<BTreeNode> groupNodes = new ArrayList<>();
        for (String column : groupColumns) {
            groupNodes.add(BTreeNode.column(column));
        }
        return SqlTransferStatement.select(index, projections, where, sorts, groupNodes, null, limit, offset);
    }

    /**
     * 反向构造聚合投影。
     *
     * @param function 聚合函数名
     * @param args     参数（已去 {@code @}）
     * @param alias    别名（可为 null）
     * @return 投影
     */
    private static SqlTransferStatement.Projection aggregateProjection(String function,
                                                                       List<String> args, String alias) {
        if ("COUNT".equals(function)) {
            return new SqlTransferStatement.Projection(BTreeNode.function("COUNT", BTreeNode.raw("*")), alias);
        }
        if (args.size() != 1) {
            throw new IllegalArgumentException("RediSearch 聚合 " + function + " 反向需要单个列参数");
        }
        // SUM/AVG/MIN/MAX 用 SQL 习惯的小写，与 SqlStatements.parse 还原的名字一致
        return new SqlTransferStatement.Projection(
                BTreeNode.function(function.toLowerCase(Locale.ROOT), BTreeNode.column(args.get(0))), alias);
    }

    /**
     * 按空白切出命令令牌。
     *
     * @param text 文本
     * @return 令牌
     */
    private static List<String> tokenize(String text) {
        List<String> tokens = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return tokens;
        }
        for (String token : text.trim().split("\\s+")) {
            if (!token.isEmpty()) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    /**
     * 去掉字段前缀 {@code @}。
     *
     * @param token 令牌
     * @return 字段名
     */
    private static String stripAt(String token) {
        return token.startsWith("@") ? token.substring(1) : token;
    }

    /**
     * 反向解析 HSET。
     *
     * @param key    文档键
     * @param fields 字段与值
     * @return 可移植语句
     */
    private SqlTransferStatement reverseHset(String key, String fields) {
        String table = key;
        String id = null;
        int colon = key.lastIndexOf(':');
        if (colon > 0) {
            table = key.substring(0, colon);
            id = key.substring(colon + 1);
        }
        List<String> tokens = splitFields(fields);
        Map<String, Object> values = new LinkedHashMap<>();
        for (int i = 0; i + 1 < tokens.size(); i += 2) {
            values.put(tokens.get(i), parseScalar(unquote(tokens.get(i + 1))));
        }
        if (id != null) {
            values.put(ID, parseScalar(id));
        }
        List<String> columns = new ArrayList<>(values.keySet());
        List<Object> row = new ArrayList<>(values.values());
        return SqlTransferStatement.insert(table, columns, List.of(row));
    }

    /**
     * 反向解析 DEL。
     *
     * @param key 文档键
     * @return 可移植语句
     */
    private SqlTransferStatement reverseDel(String key) {
        int colon = key.lastIndexOf(':');
        if (colon <= 0) {
            throw new IllegalArgumentException("DEL 键缺少 表:主键 形式: " + key);
        }
        String table = key.substring(0, colon);
        Object id = parseScalar(key.substring(colon + 1));
        BTreeNode where = BTreeNode.compare("=", BTreeNode.column(ID), BTreeNode.value(id));
        return SqlTransferStatement.delete(table, where);
    }

    /**
     * 切分 HSET 的字段/值（支持双引号包裹）。
     *
     * @param text 文本
     * @return token
     */
    private List<String> splitFields(String text) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '"') {
                quoted = !quoted;
                continue;
            }
            if (!quoted && Character.isWhitespace(ch)) {
                if (current.length() > 0) {
                    tokens.add(current.toString());
                    current.setLength(0);
                }
                continue;
            }
            current.append(ch);
        }
        if (current.length() > 0) {
            tokens.add(current.toString());
        }
        if (tokens.size() % 2 != 0) {
            throw new IllegalArgumentException("HSET 字段与值数量不一致: " + text);
        }
        return tokens;
    }

    /**
     * 去掉引号。
     *
     * @param text 文本
     * @return 文本
     */
    private String unquote(String text) {
        if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            return text.substring(1, text.length() - 1);
        }
        return text;
    }

    /**
     * 把命令里的字面量还原成取值（数字还原为数字，布尔/空值还原为对应常量）。
     *
     * @param text 字面量文本
     * @return 取值
     */
    private static Object parseScalar(String text) {
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.startsWith("'") && trimmed.endsWith("'") && trimmed.length() >= 2) {
            return trimmed.substring(1, trimmed.length() - 1).replace("''", "'");
        }
        if ("TRUE".equalsIgnoreCase(trimmed)) {
            return Boolean.TRUE;
        }
        if ("FALSE".equalsIgnoreCase(trimmed)) {
            return Boolean.FALSE;
        }
        if ("NULL".equalsIgnoreCase(trimmed)) {
            return null;
        }
        try {
            return Long.parseLong(trimmed);
        } catch (NumberFormatException ignored) {
            // 继续尝试浮点
        }
        try {
            return Double.parseDouble(trimmed);
        } catch (NumberFormatException ignored) {
            return trimmed;
        }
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
     * RediSearch 过滤器解析器：把本类生成的过滤器还原成表达式树。
     */
    private static final class RedisFilterParser {

        /**
         * 输入。
         */
        private final String input;

        /**
         * 位置。
         */
        private int pos;

        /**
         * 构造解析器。
         *
         * @param input 过滤器文本
         */
        RedisFilterParser(String input) {
            this.input = input == null ? "" : input.trim();
        }

        /**
         * 解析。
         *
         * @return 表达式树；{@code *} 返回 null
         */
        BTreeNode parse() {
            if (input.isEmpty() || "*".equals(input)) {
                return null;
            }
            BTreeNode node = parseUnion();
            skipSpace();
            if (pos < input.length()) {
                throw new IllegalArgumentException("RediSearch 过滤器解析不完整: " + input.substring(pos));
            }
            return node;
        }

        /**
         * 解析 OR（{@code |}）。
         *
         * @return 表达式树
         */
        private BTreeNode parseUnion() {
            BTreeNode left = parseIntersection();
            while (true) {
                skipSpace();
                if (pos < input.length() && input.charAt(pos) == '|') {
                    pos++;
                    left = BTreeNode.or(left, parseIntersection());
                } else {
                    return left;
                }
            }
        }

        /**
         * 解析 AND（空白连接）。
         *
         * @return 表达式树
         */
        private BTreeNode parseIntersection() {
            BTreeNode left = parseTerm();
            while (true) {
                skipSpace();
                if (pos >= input.length() || input.charAt(pos) == ')' || input.charAt(pos) == '|') {
                    return left;
                }
                left = BTreeNode.and(left, parseTerm());
            }
        }

        /**
         * 解析单个项。
         *
         * @return 表达式树
         */
        private BTreeNode parseTerm() {
            skipSpace();
            boolean negate = false;
            if (pos < input.length() && input.charAt(pos) == '-') {
                negate = true;
                pos++;
            }
            BTreeNode node;
            if (pos < input.length() && input.charAt(pos) == '(') {
                pos++;
                node = parseUnion();
                skipSpace();
                expect(')');
            } else {
                node = parseAtom();
            }
            return negate ? BTreeNode.not(node) : node;
        }

        /**
         * 解析 {@code @field:value}。
         *
         * @return 表达式树
         */
        private BTreeNode parseAtom() {
            skipSpace();
            expect('@');
            int start = pos;
            while (pos < input.length() && input.charAt(pos) != ':') {
                pos++;
            }
            String field = input.substring(start, pos);
            expect(':');
            skipSpace();
            char ch = pos < input.length() ? input.charAt(pos) : '\0';
            if (ch == '{') {
                String value = readUntil('}', '{');
                return BTreeNode.compare("=", BTreeNode.column(field), BTreeNode.value(unescape(value)));
            }
            if (ch == '[') {
                return range(field);
            }
            if (ch == 'w' && pos + 1 < input.length() && input.charAt(pos + 1) == '\'') {
                pos += 2;
                String pattern = readUntil('\'', '\0');
                return BTreeNode.compare("LIKE", BTreeNode.column(field),
                        BTreeNode.value(pattern.replace("*", "%").replace("?", "_")));
            }
            String token = readToken();
            if ("null".equals(token)) {
                return BTreeNode.compare("IS NULL", BTreeNode.column(field), null);
            }
            return BTreeNode.compare("=", BTreeNode.column(field), BTreeNode.value(token));
        }

        /**
         * 解析数值区间 {@code [a b]} / {@code [(a +inf]}。
         *
         * @param field 字段
         * @return 表达式树
         */
        private BTreeNode range(String field) {
            int close = input.indexOf(']', pos);
            if (close < 0) {
                throw new IllegalArgumentException("RediSearch 区间未闭合: " + input.substring(pos));
            }
            String inner = input.substring(pos + 1, close).trim();
            pos = close + 1;
            boolean lowerExclusive = inner.startsWith("(");
            if (lowerExclusive) {
                inner = inner.substring(1).trim();
            }
            int space = inner.lastIndexOf(' ');
            String low = space < 0 ? inner : inner.substring(0, space).trim();
            String high = space < 0 ? "" : inner.substring(space + 1).trim();
            boolean highExclusive = high.endsWith(")");
            if (highExclusive) {
                high = high.substring(0, high.length() - 1).trim();
            }
            // RediSearch 的排他下界写法也用于上界：[-inf (60]
            if (high.startsWith("(")) {
                highExclusive = true;
                high = high.substring(1).trim();
            }
            low = low.replace("(", "").replace(")", "");
            boolean lowOpen = "-inf".equalsIgnoreCase(low);
            boolean highOpen = "+inf".equalsIgnoreCase(high);
            BTreeNode column = BTreeNode.column(field);
            if (lowOpen && highOpen) {
                return BTreeNode.compare("IS NOT NULL", column, null);
            }
            if (highOpen) {
                return BTreeNode.compare(lowerExclusive ? ">" : ">=", column, BTreeNode.value(number(low)));
            }
            if (lowOpen) {
                return BTreeNode.compare(highExclusive ? "<" : "<=", column, BTreeNode.value(number(high)));
            }
            if (low.equals(high)) {
                return BTreeNode.compare("=", column, BTreeNode.value(number(low)));
            }
            return BTreeNode.compare("BETWEEN", column,
                    BTreeNode.compare("AND", BTreeNode.value(number(low)), BTreeNode.value(number(high))));
        }

        /**
         * 文本转数字（能转就转）。
         *
         * @param text 文本
         * @return 数字或原文本
         */
        private Object number(String text) {
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException ignored) {
                try {
                    return Double.parseDouble(text);
                } catch (NumberFormatException ignoredAgain) {
                    return text;
                }
            }
        }

        /**
         * 读到指定字符。
         *
         * @param terminator 终止字符
         * @param skip       开头的跳过字符（未使用时传 {@code \0}）
         * @return 内容
         */
        private String readUntil(char terminator, char skip) {
            int start = pos;
            while (pos < input.length() && input.charAt(pos) != terminator) {
                if (input.charAt(pos) == '\\') {
                    pos++;
                }
                pos++;
            }
            String text = input.substring(start, pos);
            if (pos < input.length()) {
                pos++;
            }
            return text;
        }

        /**
         * 读取裸 token。
         *
         * @return token
         */
        private String readToken() {
            int start = pos;
            while (pos < input.length() && !Character.isWhitespace(input.charAt(pos))
                    && input.charAt(pos) != ')') {
                pos++;
            }
            return input.substring(start, pos);
        }

        /**
         * 去转义。
         *
         * @param text 文本
         * @return 文本
         */
        private String unescape(String text) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < text.length(); i++) {
                char ch = text.charAt(i);
                if (ch == '\\' && i + 1 < text.length()) {
                    sb.append(text.charAt(++i));
                } else {
                    sb.append(ch);
                }
            }
            return sb.toString();
        }

        /**
         * 跳过空白。
         */
        private void skipSpace() {
            while (pos < input.length() && Character.isWhitespace(input.charAt(pos))) {
                pos++;
            }
        }

        /**
         * 断言字符。
         *
         * @param expected 期望字符
         */
        private void expect(char expected) {
            skipSpace();
            if (pos >= input.length() || input.charAt(pos) != expected) {
                throw new IllegalArgumentException("期望 '" + expected + "'，位置 " + pos
                        + "，剩余: " + input.substring(pos));
            }
            pos++;
        }
    }
}
