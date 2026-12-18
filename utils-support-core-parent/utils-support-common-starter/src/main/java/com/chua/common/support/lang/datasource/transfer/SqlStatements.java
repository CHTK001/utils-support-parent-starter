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
     * 聚合函数名：没有对应中间表示，遇到即拒绝。
     */
    private static final List<String> AGGREGATES = List.of("COUNT", "MAX", "MIN", "SUM", "AVG");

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
        Cursor c = new Cursor(tokenize(sql));
        if (c.eof()) {
            throw new IllegalArgumentException("SQL 不能为空");
        }
        String head = c.peek().toUpperCase(java.util.Locale.ROOT);
        return switch (head) {
            case "SELECT" -> parseSelect(c);
            case "INSERT" -> parseInsert(c);
            case "UPDATE" -> parseUpdate(c);
            case "DELETE" -> parseDelete(c);
            default -> throw new IllegalArgumentException("不支持的 SQL 类型: " + c.peek()
                    + "（只支持 SELECT / INSERT / UPDATE / DELETE）");
        };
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
            if (statement.columns().isEmpty()) {
                throw new IllegalArgumentException("SELECT 缺少投影列");
            }
            sb.append(String.join(", ", statement.columns()));
        }
        sb.append(" FROM ").append(statement.table());
        if (statement.hasWhere()) {
            sb.append(" WHERE ").append(writeNode(statement.where()));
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
     * 解析 SELECT。
     *
     * @param c 游标
     * @return 语句
     */
    private static SqlTransferStatement parseSelect(Cursor c) {
        c.expectKeyword("SELECT");
        if (c.matchKeyword("DISTINCT")) {
            throw new UnsupportedOperationException("SELECT DISTINCT 没有对应的可移植语句表示，暂不支持");
        }
        List<String> columns = new ArrayList<>();
        boolean selectAll = false;
        if (c.matchSymbol("*")) {
            selectAll = true;
        } else {
            rejectAggregate(c);
            do {
                columns.add(c.nextIdentifier("投影列"));
            } while (c.matchSymbol(","));
        }
        c.expectKeyword("FROM");
        String table = c.nextIdentifier("表名");
        BTreeNode where = null;
        if (c.matchKeyword("WHERE")) {
            where = parseWhere(c);
        }
        List<SqlTransferStatement.Sort> sorts = new ArrayList<>();
        if (c.matchKeyword("ORDER")) {
            c.expectKeyword("BY");
            do {
                String column = c.nextIdentifier("排序列");
                boolean desc = false;
                if (c.matchKeyword("DESC")) {
                    desc = true;
                } else {
                    c.matchKeyword("ASC");
                }
                sorts.add(new SqlTransferStatement.Sort(column, desc));
            } while (c.matchSymbol(","));
        }
        int limit = 0;
        int offset = 0;
        if (c.matchKeyword("LIMIT")) {
            limit = c.nextInt("LIMIT");
            if (c.matchKeyword("OFFSET")) {
                offset = c.nextInt("OFFSET");
            }
        }
        c.expectEnd();
        return SqlTransferStatement.select(table, columns, selectAll, where, sorts, limit, offset);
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
    private static void rejectAggregate(Cursor c) {
        if (c.eof()) {
            return;
        }
        String head = c.peek().toUpperCase(java.util.Locale.ROOT);
        if (AGGREGATES.contains(head) && c.peekAhead(1) != null && "(".equals(c.peekAhead(1))) {
            throw new UnsupportedOperationException("聚合函数 " + head
                    + " 没有对应的可移植语句表示，暂不支持");
        }
    }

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
        return Character.isLetterOrDigit(ch) || ch == '_' || ch == '$' || ch == '.';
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
