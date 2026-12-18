package com.chua.common.support.lang.datasource.transfer;

import com.chua.common.support.lang.ast.BTreeNode;
import com.chua.common.support.lang.ast.parser.SqlExpressionParser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单表 SQL 文本与 {@link SqlTransferStatement} 之间的互转。
 *
 * <p>支持范围（与各转换器的能力声明一致）：</p>
 * <pre>
 *   SELECT [DISTINCT 不支持] 列清单|* FROM 表 [WHERE 条件] [ORDER BY 列 [ASC|DESC], ...]
 *          [LIMIT n [OFFSET m]]
 *   INSERT INTO 表 (列清单) VALUES (值, ...) [, (...)]
 *   UPDATE 表 SET 列 = 值, ... [WHERE 条件]
 *   DELETE FROM 表 [WHERE 条件]
 * </pre>
 *
 * <p>限制（fail-closed，不静默丢语义）：</p>
 * <ul>
 *   <li>只支持单表，JOIN / 子查询 / 别名 / 聚合函数 / GROUP BY / HAVING 一律抛异常；</li>
 *   <li>{@code ?} 占位参数解析期抛异常；需要参数化请直接构造 {@link SqlTransferStatement}，
 *       由目标语言转换器按序产出参数；</li>
 *   <li>{@code DISTINCT} 无对应中间表示，抛异常而不是静默去掉。</li>
 * </ul>
 *
 * <p>WHERE 表达式复用 {@link SqlExpressionParser} 的解析结果（{@link BTreeNode}），
 * 生成侧由本类负责，因为通用解析器的 {@code generate} 无法正确还原 IN 列表。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class SqlStatements {

    /**
     * 表达式解析器（无状态，可共享）。
     */
    private static final SqlExpressionParser WHERE_PARSER = new SqlExpressionParser();

    /**
     * {@code COUNT(*)} 形态（通用表达式解析器不接受 {@code *} 参数）。
     */
    private static final java.util.regex.Pattern COUNT_STAR =
            java.util.regex.Pattern.compile("(?i)^COUNT\\s*\\(\\s*\\*\\s*\\)$");

    /**
     * LIMIT [OFFSET] 语法。
     */
    private static final java.util.regex.Pattern LIMIT_PATTERN =
            java.util.regex.Pattern.compile("(?i)^(\\d+)(?:\\s+OFFSET\\s+(\\d+))?$");

    /**
     * 工具类，禁止实例化。
     */
    private SqlStatements() {
    }

    /**
     * 解析单表 SQL。
     *
     * @param sql SQL 文本
     * @return 可移植语句
     * @throws IllegalArgumentException 语法不支持或无法解析
     */
    public static SqlTransferStatement parse(String sql) {
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("SQL 不能为空");
        }
        String trimmed = sql.trim();
        String head = firstWord(trimmed).toUpperCase(java.util.Locale.ROOT);
        if ("SELECT".equals(head)) {
            return parseSelect(trimmed);
        }
        Cursor c = new Cursor(tokenize(trimmed));
        return switch (head) {
            case "INSERT" -> parseInsert(c);
            case "UPDATE" -> parseUpdate(c);
            case "DELETE" -> parseDelete(c);
            default -> throw new IllegalArgumentException("不支持的 SQL 类型: " + head
                    + "（只支持 SELECT / INSERT / UPDATE / DELETE）");
        };
    }

    /**
     * 取文本首词。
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
     * 生成单表 SQL。
     *
     * @param statement 可移植语句
     * @return SQL 文本
     */
    public static String write(SqlTransferStatement statement) {
        return switch (statement.type()) {
            case SELECT -> writeSelect(statement);
            case INSERT -> writeInsert(statement);
            case UPDATE -> writeUpdate(statement);
            case DELETE -> writeDelete(statement);
        };
    }

    /**
     * 生成 WHERE 条件文本（不含 WHERE 关键字）。
     *
     * @param where 条件表达式树
     * @return SQL 条件文本；{@code where} 为 null 时返回空串
     */
    public static String writeWhere(BTreeNode where) {
        return where == null ? "" : writeNode(where);
    }

    /**
     * 解析 {@code (1, 'a', TRUE)} 形式的 IN 列表文本。
     *
     * <p>规范化的 IN 取值在表达式树里是一段带括号的文本（由 SQL/Cypher 解析器产出），
     * 各目标语言转换器都要把它拆成取值集合，因此解析只在这里做一份。</p>
     *
     * @param text 列表文本
     * @return 取值集合
     */
    public static List<Object> parseInlineList(String text) {
        List<Object> values = new ArrayList<>();
        if (text == null) {
            return values;
        }
        String inner = text.trim();
        if (inner.startsWith("(") && inner.endsWith(")") || inner.startsWith("[") && inner.endsWith("]")) {
            inner = inner.substring(1, inner.length() - 1);
        }
        if (inner.isBlank()) {
            return values;
        }
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < inner.length(); i++) {
            char ch = inner.charAt(i);
            if (ch == '\'') {
                quoted = !quoted;
                current.append(ch);
                continue;
            }
            if (!quoted && ch == ',') {
                values.add(parseInlineItem(current.toString()));
                current.setLength(0);
                continue;
            }
            current.append(ch);
        }
        if (current.length() > 0) {
            values.add(parseInlineItem(current.toString()));
        }
        return values;
    }

    /**
     * 解析单个列表元素。
     *
     * @param item 元素文本
     * @return 取值
     */
    private static Object parseInlineItem(String item) {
        String text = item.trim();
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
     * 渲染字面量（字符串加单引号并把内部单引号加倍）。
     *
     * @param value 值，允许 null
     * @return SQL 字面量文本
     */
    public static String literal(Object value) {
        if (value == null) {
            return "NULL";
        }
        if (value instanceof Boolean b) {
            return b ? "TRUE" : "FALSE";
        }
        if (value instanceof Number number) {
            // 反向解析会把 "18" 读成 18.0，落成 SQL 前还原整数形态（18.0 与 18 在 SQL 里等价，
            // 但 18.0 会污染回读结果并让相等断言失败）。
            double decimal = number.doubleValue();
            if ((number instanceof Double || number instanceof Float)
                    && !Double.isNaN(decimal) && !Double.isInfinite(decimal)
                    && decimal == Math.rint(decimal) && Math.abs(decimal) < 1e15) {
                return String.valueOf((long) decimal);
            }
            return String.valueOf(number);
        }
        return "'" + String.valueOf(value).replace("'", "''") + "'";
    }

    // ==================== 生成 ====================

    /**
     * 生成 SELECT。
     *
     * @param statement 语句
     * @return SQL 文本
     */
    private static String writeSelect(SqlTransferStatement statement) {
        StringBuilder sb = new StringBuilder("SELECT ");
        if (statement.selectAll()) {
            sb.append('*');
        } else {
            if (statement.projections().isEmpty()) {
                throw new IllegalArgumentException("SELECT 缺少投影列");
            }
            for (int i = 0; i < statement.projections().size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                SqlTransferStatement.Projection projection = statement.projections().get(i);
                sb.append(writeNode(projection.expression()));
                if (projection.alias() != null) {
                    sb.append(" AS ").append(projection.alias());
                }
            }
        }
        sb.append(" FROM ").append(statement.table());
        if (statement.hasWhere()) {
            sb.append(" WHERE ").append(writeNode(statement.where()));
        }
        if (!statement.groupBy().isEmpty()) {
            sb.append(" GROUP BY ").append(String.join(", ", statement.groupBy()));
        }
        if (statement.having() != null) {
            sb.append(" HAVING ").append(writeNode(statement.having()));
        }
        if (!statement.sorts().isEmpty()) {
            sb.append(" ORDER BY ");
            for (int i = 0; i < statement.sorts().size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                SqlTransferStatement.Sort sort = statement.sorts().get(i);
                sb.append(sort.column()).append(sort.desc() ? " DESC" : " ASC");
            }
        }
        if (statement.limit() > 0) {
            sb.append(" LIMIT ").append(statement.limit());
        } else if (statement.offset() > 0) {
            throw new IllegalArgumentException("OFFSET 不能脱离 LIMIT 使用");
        }
        if (statement.offset() > 0) {
            sb.append(" OFFSET ").append(statement.offset());
        }
        return sb.toString();
    }

    /**
     * 生成单条表达式文本（含函数、逻辑、比较）。
     *
     * @param expression 表达式
     * @return 文本
     */
    public static String writeExpression(BTreeNode expression) {
        return writeNode(expression);
    }

    /**
     * 生成 INSERT。
     *
     * @param statement 语句
     * @return SQL 文本
     */
    private static String writeInsert(SqlTransferStatement statement) {
        StringBuilder sb = new StringBuilder("INSERT INTO ")
                .append(statement.table())
                .append(" (")
                .append(String.join(", ", statement.columns()))
                .append(") VALUES ");
        for (int i = 0; i < statement.rows().size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append('(');
            List<Object> row = statement.rows().get(i);
            for (int j = 0; j < row.size(); j++) {
                if (j > 0) {
                    sb.append(", ");
                }
                sb.append(literal(row.get(j)));
            }
            sb.append(')');
        }
        return sb.toString();
    }

    /**
     * 生成 UPDATE。
     *
     * @param statement 语句
     * @return SQL 文本
     */
    private static String writeUpdate(SqlTransferStatement statement) {
        StringBuilder sb = new StringBuilder("UPDATE ").append(statement.table()).append(" SET ");
        int index = 0;
        for (Map.Entry<String, Object> entry : statement.values().entrySet()) {
            if (index++ > 0) {
                sb.append(", ");
            }
            sb.append(entry.getKey()).append(" = ").append(literal(entry.getValue()));
        }
        if (statement.hasWhere()) {
            sb.append(" WHERE ").append(writeNode(statement.where()));
        }
        return sb.toString();
    }

    /**
     * 生成 DELETE。
     *
     * @param statement 语句
     * @return SQL 文本
     */
    private static String writeDelete(SqlTransferStatement statement) {
        StringBuilder sb = new StringBuilder("DELETE FROM ").append(statement.table());
        if (statement.hasWhere()) {
            sb.append(" WHERE ").append(writeNode(statement.where()));
        }
        return sb.toString();
    }

    /**
     * 递归生成表达式树文本。
     *
     * @param node 表达式节点
     * @return 表达式文本
     */
    private static String writeNode(BTreeNode node) {
        if (node == null) {
            return "";
        }
        switch (node.getType()) {
            case LOGIC:
                return "(" + writeNode(node.getLeft()) + " " + node.getOperator() + " "
                        + writeNode(node.getRight()) + ")";
            case NOT:
                return "(NOT " + writeNode(node.getRight()) + ")";
            case COMPARE:
                return writeCompare(node);
            case COLUMN:
                return node.getOperator();
            case VALUE:
                return writeValueNode(node);
            case FUNCTION:
                return writeFunction(node);
            case RAW:
                return node.getOperator();
            default:
                throw new IllegalStateException("未知表达式节点类型: " + node.getType());
        }
    }

    /**
     * 生成比较表达式。
     *
     * @param node 比较节点
     * @return 表达式文本
     */
    private static String writeCompare(BTreeNode node) {
        String left = writeNode(node.getLeft());
        String op = node.getOperator() == null ? "" : node.getOperator().trim();
        String upper = op.toUpperCase(java.util.Locale.ROOT);
        if ("IS NULL".equals(upper) || "IS NOT NULL".equals(upper)) {
            return left + " " + upper;
        }
        if ("IN".equals(upper) || "NOT IN".equals(upper)) {
            return left + " " + upper + " " + writeInList(node.getRight());
        }
        if ("BETWEEN".equals(upper) || "NOT BETWEEN".equals(upper)) {
            BTreeNode range = node.getRight();
            if (range == null || range.getLeft() == null || range.getRight() == null) {
                throw new IllegalArgumentException("BETWEEN 需要上下界");
            }
            return left + " " + upper + " " + writeNode(range.getLeft())
                    + " AND " + writeNode(range.getRight());
        }
        return left + " " + op + " " + writeNode(node.getRight());
    }

    /**
     * 生成 IN 列表文本。
     *
     * @param node IN 右侧节点
     * @return 列表文本，形如 {@code (1, 2, 3)}
     */
    private static String writeInList(BTreeNode node) {
        if (node == null) {
            throw new IllegalArgumentException("IN 缺少取值列表");
        }
        Object value = node.getValue();
        if (value instanceof List<?> values) {
            StringBuilder sb = new StringBuilder("(");
            for (int i = 0; i < values.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(literal(values.get(i)));
            }
            return sb.append(')').toString();
        }
        if (value != null) {
            String raw = String.valueOf(value).trim();
            if (raw.startsWith("(") && raw.endsWith(")")) {
                return raw;
            }
            return "(" + literal(value) + ")";
        }
        String generated = writeNode(node);
        if (generated.startsWith("(") || generated.startsWith("[")) {
            return generated.replace('[', '(').replace(']', ')');
        }
        return "(" + generated + ")";
    }

    /**
     * 生成取值节点文本。
     *
     * @param node 值节点
     * @return 字面量文本
     */
    private static String writeValueNode(BTreeNode node) {
        Object value = node.getValue();
        if (value instanceof List<?> values) {
            StringBuilder sb = new StringBuilder("(");
            for (int i = 0; i < values.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(literal(values.get(i)));
            }
            return sb.append(')').toString();
        }
        if (value instanceof String text && text.startsWith("(") && text.endsWith(")")) {
            return text;
        }
        return literal(value);
    }

    /**
     * 生成函数调用文本。
     *
     * @param node 函数节点
     * @return 函数文本
     */
    private static String writeFunction(BTreeNode node) {
        StringBuilder sb = new StringBuilder(node.getOperator()).append('(');
        List<BTreeNode> children = node.getChildren();
        for (int i = 0; i < children.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(writeNode(children.get(i)));
        }
        return sb.append(')').toString();
    }

    // ==================== 解析 ====================

    /**
     * 解析 SELECT（原文切片，保留函数调用的 `func(` 形态）。
     *
     * <p>投影支持列、{@code *}、函数调用（含 {@code COUNT(*)}）与 {@code AS 别名}；
     * 子句支持 WHERE / GROUP BY / HAVING / ORDER BY / LIMIT [OFFSET]。
     * 算术表达式（{@code a + b}）暂不支持，会由表达式解析器显式拒绝。</p>
     *
     * @param sql 已 trim 的 SELECT 文本
     * @return 语句
     */
    private static SqlTransferStatement parseSelect(String sql) {
        if (!sql.regionMatches(true, 0, "SELECT", 0, 6)) {
            throw new IllegalArgumentException("不是 SELECT 语句: " + abbreviate(sql));
        }
        String rest = sql.substring(6).trim();
        if (startsWithKeyword(rest, "DISTINCT")) {
            throw new UnsupportedOperationException("SELECT DISTINCT 没有对应的可移植语句表示，暂不支持");
        }
        int fromIdx = indexOfTopLevelKeyword(rest, "FROM", 0);
        if (fromIdx < 0) {
            throw new IllegalArgumentException("SELECT 缺少 FROM: " + abbreviate(sql));
        }
        String projectionText = rest.substring(0, fromIdx).trim();
        String tail = rest.substring(fromIdx + 4).trim();
        int tableEnd = 0;
        while (tableEnd < tail.length() && !Character.isWhitespace(tail.charAt(tableEnd))) {
            tableEnd++;
        }
        String table = tail.substring(0, tableEnd);
        if (table.isEmpty()) {
            throw new IllegalArgumentException("SELECT 缺少表名");
        }
        String clauses = tail.substring(tableEnd);

        int whereIdx = indexOfTopLevelKeyword(clauses, "WHERE", 0);
        int groupIdx = indexOfTopLevelKeyword(clauses, "GROUP BY", 0);
        int havingIdx = indexOfTopLevelKeyword(clauses, "HAVING", 0);
        int orderIdx = indexOfTopLevelKeyword(clauses, "ORDER BY", 0);
        int limitIdx = indexOfTopLevelKeyword(clauses, "LIMIT", 0);
        int[] marks = new int[]{whereIdx, groupIdx, havingIdx, orderIdx, limitIdx};

        BTreeNode where = null;
        if (whereIdx >= 0) {
            where = WHERE_PARSER.parse(clause(clauses, whereIdx, "WHERE".length(), marks));
        }
        List<BTreeNode> groupBy = new ArrayList<>();
        if (groupIdx >= 0) {
            for (String item : splitTopLevel(clause(clauses, groupIdx, "GROUP BY".length(), marks), ',')) {
                if (!item.isBlank()) {
                    groupBy.add(WHERE_PARSER.parse(item.trim()));
                }
            }
        }
        BTreeNode having = null;
        if (havingIdx >= 0) {
            having = WHERE_PARSER.parse(clause(clauses, havingIdx, "HAVING".length(), marks));
        }
        List<SqlTransferStatement.Sort> sorts = new ArrayList<>();
        if (orderIdx >= 0) {
            for (String item : splitTopLevel(clause(clauses, orderIdx, "ORDER BY".length(), marks), ',')) {
                String text = item.trim();
                if (text.isEmpty()) {
                    continue;
                }
                String[] parts = text.split("\\s+");
                boolean desc = parts.length > 1 && "DESC".equalsIgnoreCase(parts[1]);
                sorts.add(new SqlTransferStatement.Sort(parts[0], desc));
            }
        }
        int limit = 0;
        int offset = 0;
        if (limitIdx >= 0) {
            java.util.regex.Matcher matcher = LIMIT_PATTERN.matcher(
                    clause(clauses, limitIdx, "LIMIT".length(), marks));
            if (!matcher.matches()) {
                throw new IllegalArgumentException("LIMIT 语法不正确: "
                        + clause(clauses, limitIdx, "LIMIT".length(), marks));
            }
            limit = Integer.parseInt(matcher.group(1));
            offset = matcher.group(2) == null ? 0 : Integer.parseInt(matcher.group(2));
        }

        List<SqlTransferStatement.Projection> projections = new ArrayList<>();
        if (!"*".equals(projectionText)) {
            for (String rawItem : splitTopLevel(projectionText, ',')) {
                String item = rawItem.trim();
                if (item.isEmpty()) {
                    throw new IllegalArgumentException("SELECT 投影存在空项");
                }
                String alias = null;
                int asIdx = indexOfTopLevelKeyword(item, "AS", 0);
                if (asIdx >= 0) {
                    alias = item.substring(asIdx + 2).trim();
                    item = item.substring(0, asIdx).trim();
                }
                projections.add(new SqlTransferStatement.Projection(parseExpression(item), alias));
            }
        }
        return SqlTransferStatement.select(table, projections, where, sorts, groupBy, having, limit, offset);
    }

    /**
     * 解析单个表达式（含 {@code COUNT(*)} 特殊形态）。
     *
     * @param text 表达式文本
     * @return 表达式树
     */
    private static BTreeNode parseExpression(String text) {
        if (COUNT_STAR.matcher(text.trim()).matches()) {
            return BTreeNode.function("COUNT", BTreeNode.raw("*"));
        }
        return WHERE_PARSER.parse(text);
    }

    /**
     * 取子句正文（到下一个子句标记为止）。
     *
     * @param clauses  子句区文本
     * @param start    子句关键字起点
     * @param skip     关键字长度
     * @param marks    全部子句起点
     * @return 子句正文
     */
    private static String clause(String clauses, int start, int skip, int[] marks) {
        int end = clauses.length();
        for (int mark : marks) {
            if (mark > start && mark < end) {
                end = mark;
            }
        }
        return clauses.substring(start + skip, end).trim();
    }

    /**
     * 判断文本是否以关键字开头（忽略大小写，要求词边界）。
     *
     * @param text    文本
     * @param keyword 关键字
     * @return 命中返回 true
     */
    private static boolean startsWithKeyword(String text, String keyword) {
        if (text.length() < keyword.length() || !text.regionMatches(true, 0, keyword, 0, keyword.length())) {
            return false;
        }
        return text.length() == keyword.length()
                || !Character.isLetterOrDigit(text.charAt(keyword.length()));
    }

    /**
     * 在顶层（忽略引号与括号内）查找关键字。
     *
     * @param text    文本
     * @param keyword 关键字（可含空格，如 {@code GROUP BY}）
     * @param from    起始位置
     * @return 下标，未命中返回 -1
     */
    private static int indexOfTopLevelKeyword(String text, String keyword, int from) {
        int depth = 0;
        boolean quoted = false;
        for (int i = Math.max(0, from); i + keyword.length() <= text.length(); i++) {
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
                continue;
            }
            if (ch == ')') {
                depth--;
                continue;
            }
            if (depth != 0 || !text.regionMatches(true, i, keyword, 0, keyword.length())) {
                continue;
            }
            boolean beforeOk = i == 0 || !Character.isLetterOrDigit(text.charAt(i - 1));
            int end = i + keyword.length();
            boolean afterOk = end == text.length() || !Character.isLetterOrDigit(text.charAt(end));
            if (beforeOk && afterOk) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 按顶层分隔符切分（忽略引号与括号内）。
     *
     * @param text 文本
     * @param sep  分隔符
     * @return 片段
     */
    private static List<String> splitTopLevel(String text, char sep) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        boolean quoted = false;
        int start = 0;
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
            } else if (ch == sep && depth == 0) {
                parts.add(text.substring(start, i));
                start = i + 1;
            }
        }
        String last = text.substring(start);
        if (!last.isBlank()) {
            parts.add(last);
        }
        return parts;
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
     * 解析 INSERT。
     *
     * @param c 游标
     * @return 语句
     */
    private static SqlTransferStatement parseInsert(Cursor c) {
        c.expectKeyword("INSERT");
        c.expectKeyword("INTO");
        String table = c.nextIdentifier("表名");
        if (!c.matchSymbol("(")) {
            throw new IllegalArgumentException("INSERT 必须显式给出列清单");
        }
        List<String> columns = new ArrayList<>();
        do {
            columns.add(c.nextIdentifier("列名"));
        } while (c.matchSymbol(","));
        c.expectSymbol(")");
        c.expectKeyword("VALUES");
        List<List<Object>> rows = new ArrayList<>();
        do {
            c.expectSymbol("(");
            List<Object> row = new ArrayList<>();
            do {
                row.add(parseValue(c));
            } while (c.matchSymbol(","));
            c.expectSymbol(")");
            rows.add(row);
        } while (c.matchSymbol(","));
        c.expectEnd();
        return SqlTransferStatement.insert(table, columns, rows);
    }

    /**
     * 解析 UPDATE。
     *
     * @param c 游标
     * @return 语句
     */
    private static SqlTransferStatement parseUpdate(Cursor c) {
        c.expectKeyword("UPDATE");
        String table = c.nextIdentifier("表名");
        c.expectKeyword("SET");
        Map<String, Object> values = new LinkedHashMap<>();
        do {
            String column = c.nextIdentifier("SET 列名");
            c.expectSymbol("=");
            values.put(column, parseValue(c));
        } while (c.matchSymbol(","));
        BTreeNode where = null;
        if (c.matchKeyword("WHERE")) {
            where = parseWhere(c);
        }
        c.expectEnd();
        return SqlTransferStatement.update(table, values, where);
    }

    /**
     * 解析 DELETE。
     *
     * @param c 游标
     * @return 语句
     */
    private static SqlTransferStatement parseDelete(Cursor c) {
        c.expectKeyword("DELETE");
        c.expectKeyword("FROM");
        String table = c.nextIdentifier("表名");
        BTreeNode where = null;
        if (c.matchKeyword("WHERE")) {
            where = parseWhere(c);
        }
        c.expectEnd();
        return SqlTransferStatement.delete(table, where);
    }

    /**
     * 解析 WHERE 条件：吃到 ORDER/LIMIT 之前，交给 SQL 表达式解析器。
     *
     * @param c 游标
     * @return 条件表达式树
     */
    private static BTreeNode parseWhere(Cursor c) {
        List<String> tokens = new ArrayList<>();
        int depth = 0;
        while (!c.eof()) {
            String token = c.peek();
            if (depth == 0 && ("ORDER".equalsIgnoreCase(token) || "LIMIT".equalsIgnoreCase(token))) {
                break;
            }
            if ("(".equals(token)) {
                depth++;
            } else if (")".equals(token)) {
                depth--;
                if (depth < 0) {
                    throw new IllegalArgumentException("WHERE 条件括号不匹配");
                }
            }
            tokens.add(c.next());
        }
        if (tokens.isEmpty()) {
            throw new IllegalArgumentException("WHERE 条件不能为空");
        }
        if (depth != 0) {
            throw new IllegalArgumentException("WHERE 条件括号不匹配");
        }
        return WHERE_PARSER.parse(String.join(" ", tokens));
    }

    /**
     * 拒绝聚合函数（没有可移植语句表示）。
     *
     * @param c 游标
     */
    /**
     * 解析一个值（字面量）。
     *
     * @param c 游标
     * @return 值对象，允许 null（SQL NULL）
     */
    private static Object parseValue(Cursor c) {
        if (c.eof()) {
            throw new IllegalArgumentException("缺少值");
        }
        String token = c.peek();
        if ("?".equals(token)) {
            throw new IllegalArgumentException("暂不支持 ? 占位参数，请直接构造 SqlTransferStatement");
        }
        if (token.startsWith("'")) {
            c.next();
            return unquoteLiteral(token);
        }
        if ("TRUE".equalsIgnoreCase(token)) {
            c.next();
            return Boolean.TRUE;
        }
        if ("FALSE".equalsIgnoreCase(token)) {
            c.next();
            return Boolean.FALSE;
        }
        if ("NULL".equalsIgnoreCase(token)) {
            c.next();
            return null;
        }
        c.next();
        try {
            return Integer.parseInt(token);
        } catch (NumberFormatException ignored) {
            // 继续尝试更大范围
        }
        try {
            return Long.parseLong(token);
        } catch (NumberFormatException ignored) {
            // 继续尝试浮点
        }
        try {
            return Double.parseDouble(token);
        } catch (NumberFormatException ignored) {
            throw new IllegalArgumentException("无法解析的值: " + token + "（字符串请用单引号）");
        }
    }

    // ==================== 词法 ====================

    /**
     * 词法切分：保留字符串字面量的引号，运算符/标点各成一个 token。
     *
     * @param sql SQL 文本
     * @return token 列表
     */
    private static List<String> tokenize(String sql) {
        List<String> tokens = new ArrayList<>();
        int i = 0;
        int n = sql.length();
        while (i < n) {
            char ch = sql.charAt(i);
            if (Character.isWhitespace(ch)) {
                i++;
                continue;
            }
            if (ch == '\'') {
                int start = i++;
                boolean closed = false;
                while (i < n) {
                    if (sql.charAt(i) == '\'') {
                        if (i + 1 < n && sql.charAt(i + 1) == '\'') {
                            i += 2;
                            continue;
                        }
                        i++;
                        closed = true;
                        break;
                    }
                    i++;
                }
                if (!closed) {
                    throw new IllegalArgumentException("字符串字面量未闭合: " + sql.substring(start));
                }
                tokens.add(sql.substring(start, i));
                continue;
            }
            if (ch == '"' || ch == '`') {
                char quote = ch;
                int start = i++;
                boolean closed = false;
                while (i < n) {
                    if (sql.charAt(i) == quote) {
                        i++;
                        closed = true;
                        break;
                    }
                    i++;
                }
                if (!closed) {
                    throw new IllegalArgumentException("标识符未闭合: " + sql.substring(start));
                }
                tokens.add(sql.substring(start, i));
                continue;
            }
            if (Character.isDigit(ch) || (ch == '-' && isNegativeNumber(tokens, sql, i))) {
                int start = i;
                if (ch == '-') {
                    i++;
                }
                while (i < n && Character.isDigit(sql.charAt(i))) {
                    i++;
                }
                if (i < n && sql.charAt(i) == '.') {
                    i++;
                    while (i < n && Character.isDigit(sql.charAt(i))) {
                        i++;
                    }
                }
                tokens.add(sql.substring(start, i));
                continue;
            }
            if (isIdentifierStart(ch)) {
                int start = i++;
                while (i < n && isIdentifierPart(sql.charAt(i))) {
                    i++;
                }
                tokens.add(sql.substring(start, i));
                continue;
            }
            if (i + 1 < n) {
                String two = sql.substring(i, i + 2);
                if (">=".equals(two) || "<=".equals(two) || "<>".equals(two) || "!=".equals(two)) {
                    tokens.add(two);
                    i += 2;
                    continue;
                }
            }
            if ("=><(),*?".indexOf(ch) >= 0) {
                tokens.add(String.valueOf(ch));
                i++;
                continue;
            }
            throw new IllegalArgumentException("无法识别的 SQL 字符: '" + ch + "'，位置 " + i);
        }
        return tokens;
    }

    /**
     * 判断 '-' 是否属于负数字面量（前一个 token 为运算符/括号/逗号）。
     *
     * @param tokens 已切分的 token
     * @param sql    SQL 文本
     * @param i      当前位置（指向 '-'）
     * @return 负数返回 true
     */
    private static boolean isNegativeNumber(List<String> tokens, String sql, int i) {
        if (i + 1 >= sql.length() || !Character.isDigit(sql.charAt(i + 1))) {
            return false;
        }
        if (tokens.isEmpty()) {
            return true;
        }
        String previous = tokens.get(tokens.size() - 1);
        return "(".equals(previous) || ",".equals(previous) || "=".equals(previous)
                || ">".equals(previous) || "<".equals(previous) || ">=".equals(previous)
                || "<=".equals(previous) || "<>".equals(previous) || "!=".equals(previous);
    }

    /**
     * 标识符首字符。
     *
     * @param ch 字符
     * @return 可作首字符返回 true
     */
    private static boolean isIdentifierStart(char ch) {
        return Character.isLetter(ch) || ch == '_' || ch == '$';
    }

    /**
     * 标识符后续字符。
     *
     * @param ch 字符
     * @return 可作后续字符返回 true
     */
    private static boolean isIdentifierPart(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_' || ch == '$' || ch == '.' || ch == ':';
    }

    /**
     * 去掉标识符引号。
     *
     * @param token 标识符 token
     * @return 裸标识符
     */
    private static String unquoteIdentifier(String token) {
        if (token == null || token.isEmpty()) {
            return token;
        }
        char first = token.charAt(0);
        if (first == '"' || first == '`') {
            return token.substring(1, token.length() - 1);
        }
        return token;
    }

    /**
     * 去掉字符串字面量引号并还原双写单引号。
     *
     * @param token 字面量 token（含引号）
     * @return 字符串内容
     */
    private static String unquoteLiteral(String token) {
        return token.substring(1, token.length() - 1).replace("''", "'");
    }

    /**
     * 位置型游标。
     */
    private static final class Cursor {

        /**
         * token 列表。
         */
        private final List<String> tokens;

        /**
         * 当前位置。
         */
        private int pos;

        /**
         * 构造游标。
         *
         * @param tokens token 列表
         */
        private Cursor(List<String> tokens) {
            this.tokens = tokens;
        }

        /**
         * 是否到末尾。
         *
         * @return 到末尾返回 true
         */
        boolean eof() {
            return pos >= tokens.size();
        }

        /**
         * 查看当前 token。
         *
         * @return token，末尾时为 null
         */
        String peek() {
            return eof() ? null : tokens.get(pos);
        }

        /**
         * 查看向前第 n 个 token。
         *
         * @param n 偏移
         * @return token，越界时为 null
         */
        String peekAhead(int n) {
            int index = pos + n;
            return index < tokens.size() ? tokens.get(index) : null;
        }

        /**
         * 消费当前 token。
         *
         * @return token
         */
        String next() {
            if (eof()) {
                throw new IllegalArgumentException("意外的语句结尾");
            }
            return tokens.get(pos++);
        }

        /**
         * 尝试匹配关键字。
         *
         * @param keyword 关键字
         * @return 命中并消费返回 true
         */
        boolean matchKeyword(String keyword) {
            if (!eof() && tokens.get(pos).equalsIgnoreCase(keyword)) {
                pos++;
                return true;
            }
            return false;
        }

        /**
         * 尝试匹配符号。
         *
         * @param symbol 符号
         * @return 命中并消费返回 true
         */
        boolean matchSymbol(String symbol) {
            if (!eof() && tokens.get(pos).equals(symbol)) {
                pos++;
                return true;
            }
            return false;
        }

        /**
         * 期望关键字。
         *
         * @param keyword 关键字
         */
        void expectKeyword(String keyword) {
            if (!matchKeyword(keyword)) {
                throw new IllegalArgumentException("期望 " + keyword + "，实际: " + (eof() ? "<EOF>" : peek()));
            }
        }

        /**
         * 期望符号。
         *
         * @param symbol 符号
         */
        void expectSymbol(String symbol) {
            if (!matchSymbol(symbol)) {
                throw new IllegalArgumentException("期望 " + symbol + "，实际: " + (eof() ? "<EOF>" : peek()));
            }
        }

        /**
         * 读取标识符。
         *
         * @param label 语义标签（报错用）
         * @return 去引号的标识符
         */
        String nextIdentifier(String label) {
            if (eof()) {
                throw new IllegalArgumentException("缺少" + label);
            }
            String token = next();
            if (token.startsWith("'")) {
                throw new IllegalArgumentException(label + " 不能是字符串字面量: " + token);
            }
            String name = unquoteIdentifier(token);
            if (name.isEmpty()) {
                throw new IllegalArgumentException("缺少" + label);
            }
            return name;
        }

        /**
         * 读取非负整数。
         *
         * @param label 语义标签（报错用）
         * @return 整数
         */
        int nextInt(String label) {
            String token = next();
            try {
                int value = Integer.parseInt(token);
                if (value < 0) {
                    throw new IllegalArgumentException(label + " 不能为负数: " + token);
                }
                return value;
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(label + " 需要整数，实际: " + token);
            }
        }

        /**
         * 断言已到末尾。
         */
        void expectEnd() {
            if (!eof()) {
                throw new IllegalArgumentException("无法解析的 SQL 尾部: " + peek());
            }
        }
    }
}
