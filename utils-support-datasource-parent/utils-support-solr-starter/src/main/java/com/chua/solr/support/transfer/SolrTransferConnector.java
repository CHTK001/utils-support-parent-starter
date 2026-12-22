package com.chua.solr.support.transfer;

import com.chua.common.support.lang.ast.BTreeNode;
import com.chua.common.support.lang.datasource.transfer.JsonText;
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
 * SQL ↔ Solr 转换器。
 *
 * <p>Solr 的两类「语言」分别对应：</p>
 * <ul>
 *   <li>检索 — 查询参数串 {@code q=...&sort=...&start=...&rows=...&fl=...}，
 *       可直接拆成 {@code SolrQuery} 的 setter 参数；</li>
 *   <li>写入 — 更新文档 JSON（{@code {"add":{"doc":{...}}}}、{@code {"delete":{"query":"..."}}}）。</li>
 * </ul>
 *
 * <p>正向产物示例：</p>
 * <pre>
 *   SELECT * FROM user WHERE name = 'tom' ORDER BY age DESC LIMIT 10
 *   → q=name:tom&amp;sort=age desc&amp;start=0&amp;rows=10
 *
 *   INSERT INTO user (id, name) VALUES (1, 'tom')
 *   → {"add":{"doc":{"id":1,"name":"tom"}}}
 *
 *   UPDATE user SET name = 'jerry' WHERE id = 1
 *   → {"add":{"doc":{"id":1,"name":{"set":"jerry"}}}}
 *
 *   DELETE FROM user WHERE id = 1
 *   → {"delete":{"query":"id:1"}}
 * </pre>
 *
 * <p>UPDATE 必须以主键等值定位（Solr 原子更新要求 doc 带唯一键），
 * 否则显式拒绝而不是把条件丢掉。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("solr")
public class SolrTransferConnector implements SqlTransferConnector {

    /**
     * 语言标识。
     */
    private static final String LANGUAGE = "solr";

    /**
     * 主键列名。
     */
    private static final String ID = "id";

    @Override
    public String language() {
        return LANGUAGE;
    }

    @Override
    public SqlTransferCapability capability() {
        return new SqlTransferCapability(true, true, true, true, true, true, true,
                "UPDATE 以 Solr 原子更新表达，必须带 id = 值 条件");
    }

    @Override
    public SqlTransferResult translate(SqlTransferStatement statement) {
        capability().check(statement);
        if (statement.hasExpressions() || statement.hasGrouping()) {
            throw new UnsupportedOperationException(
                    "Solr 转换器暂不支持表达式投影 / GROUP BY / HAVING（需 facet/stats 语义）");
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
        String text = result.statement().trim();
        if (text.startsWith("{")) {
            return reverseJson(text);
        }
        return reverseParams(text);
    }

    // ==================== 正向 ====================

    /**
     * 生成 SELECT 参数串。
     *
     * @param statement 语句
     * @return 转换结果
     */
    private SqlTransferResult select(SqlTransferStatement statement) {
        StringBuilder sb = new StringBuilder("q=").append(encode(filter(statement.where())));
        if (!statement.sorts().isEmpty()) {
            sb.append("&sort=");
            for (int i = 0; i < statement.sorts().size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                SqlTransferStatement.Sort sort = statement.sorts().get(i);
                sb.append(sort.column()).append(sort.desc() ? " desc" : " asc");
            }
        }
        if (statement.offset() > 0) {
            sb.append("&start=").append(statement.offset());
        }
        if (statement.limit() > 0) {
            sb.append("&rows=").append(statement.limit());
        }
        if (!statement.selectAll() && !statement.columns().isEmpty()) {
            sb.append("&fl=").append(String.join(",", statement.columns()));
        }
        return SqlTransferResult.of(LANGUAGE, sb.toString());
    }

    /**
     * 生成 INSERT 文档。
     *
     * @param statement 语句
     * @return 转换结果
     */
    private SqlTransferResult insert(SqlTransferStatement statement) {
        List<Map<String, Object>> docs = new ArrayList<>();
        for (List<Object> row : statement.rows()) {
            Map<String, Object> doc = new LinkedHashMap<>();
            for (int i = 0; i < statement.columns().size(); i++) {
                doc.put(statement.columns().get(i), row.get(i));
            }
            docs.add(Map.of("doc", doc));
        }
        Object add = docs.size() == 1 ? docs.get(0) : docs;
        return SqlTransferResult.of(LANGUAGE, JsonText.write(Map.of("add", add)));
    }

    /**
     * 生成 UPDATE 原子更新文档。
     *
     * @param statement 语句
     * @return 转换结果
     */
    private SqlTransferResult update(SqlTransferStatement statement) {
        Object id = idFromWhere(statement.where());
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put(ID, id);
        for (Map.Entry<String, Object> entry : statement.values().entrySet()) {
            if (ID.equalsIgnoreCase(entry.getKey())) {
                continue;
            }
            doc.put(entry.getKey(), java.util.Collections.singletonMap("set", entry.getValue()));
        }
        return SqlTransferResult.of(LANGUAGE, JsonText.write(Map.of("add", Map.of("doc", doc))));
    }

    /**
     * 生成 DELETE 文档。
     *
     * @param statement 语句
     * @return 转换结果
     */
    private SqlTransferResult delete(SqlTransferStatement statement) {
        String query = filter(statement.where());
        return SqlTransferResult.of(LANGUAGE, JsonText.write(Map.of("delete", Map.of("query", query))));
    }

    /**
     * 渲染条件（Solr/Lucene 语法）。
     *
     * @param where WHERE 树
     * @return 查询文本；无条件时为 {@code *:*}
     */
    public String filter(BTreeNode where) {
        if (where == null) {
            return "*:*";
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
            case LOGIC -> "(" + render(node.getLeft())
                    + ("OR".equalsIgnoreCase(node.getOperator()) ? " OR " : " AND ")
                    + render(node.getRight()) + ")";
            case NOT -> "(*:* AND NOT " + render(node.getRight()) + ")";
            case COMPARE -> renderCompare(node);
            case COLUMN -> field(node.getOperator()) + ":*";
            default -> throw new UnsupportedOperationException("Solr 不支持的条件节点: " + node.getType());
        };
    }

    /**
     * 渲染比较。
     *
     * @param node 比较节点
     * @return 片段
     */
    private String renderCompare(BTreeNode node) {
        String name = field(node.getLeft().getOperator());
        String op = node.getOperator() == null ? "=" : node.getOperator().trim().toUpperCase(Locale.ROOT);
        BTreeNode right = node.getRight();
        return switch (op) {
            case "=" -> name + ":" + term(right);
            case "!=", "<>" -> "(*:* AND NOT " + name + ":" + term(right) + ")";
            case ">" -> name + ":{" + raw(right) + " TO *]";
            case ">=" -> name + ":[" + raw(right) + " TO *]";
            case "<" -> name + ":[* TO " + raw(right) + "}";
            case "<=" -> name + ":[* TO " + raw(right) + "]";
            case "LIKE" -> name + ":" + wildcard(raw(right));
            case "NOT LIKE" -> "(*:* AND NOT " + name + ":" + wildcard(raw(right)) + ")";
            case "IN" -> inList(name, right, false);
            case "NOT IN" -> inList(name, right, true);
            case "BETWEEN" -> name + ":[" + raw(right.getLeft()) + " TO " + raw(right.getRight()) + "]";
            case "NOT BETWEEN" -> "(*:* AND NOT " + name + ":["
                    + raw(right.getLeft()) + " TO " + raw(right.getRight()) + "])";
            case "IS NULL" -> "(*:* AND NOT " + name + ":*)";
            case "IS NOT NULL" -> name + ":*";
            default -> throw new UnsupportedOperationException("Solr 不支持操作符: " + op);
        };
    }

    /**
     * 渲染 IN。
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
            return negate ? "*:*" : "(*:* AND NOT *:*)";
        }
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(" OR ");
            }
            sb.append(name).append(':').append(literal(values.get(i)));
        }
        sb.append(')');
        return negate ? "(*:* AND NOT " + sb + ")" : sb.toString();
    }

    /**
     * 渲染词项（字符串含空格时加引号）。
     *
     * @param node 取值节点
     * @return 片段
     */
    private String term(BTreeNode node) {
        Object value = rawValue(node);
        if (value instanceof Number || value instanceof Boolean || value == null) {
            return String.valueOf(value);
        }
        String text = String.valueOf(value);
        if (text.indexOf(' ') >= 0 || text.indexOf(':') >= 0) {
            return "\"" + text.replace("\"", "\\\"") + "\"";
        }
        return escape(text);
    }

    /**
     * 取值渲染。
     *
     * @param node 节点
     * @return 文本
     */
    private String raw(BTreeNode node) {
        Object value = rawValue(node);
        return value == null ? "null" : String.valueOf(value);
    }

    /**
     * 取 IN 列表取值。
     *
     * @param node 取值节点
     * @return 取值集合
     */
    private List<Object> values(BTreeNode node) {
        Object value = rawValue(node);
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
     * 取值渲染。
     *
     * @param node 节点
     * @return 取值
     */
    private Object rawValue(BTreeNode node) {
        if (node == null) {
            throw new IllegalArgumentException("比较右侧缺少取值");
        }
        if (node.getType() == BTreeNode.Type.COLUMN) {
            throw new UnsupportedOperationException("Solr 不支持列对列比较");
        }
        return node.getValue();
    }

    /**
     * 字面量渲染。
     *
     * @param value 值
     * @return 文本
     */
    private String literal(Object value) {
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        String text = value == null ? "" : String.valueOf(value);
        if (text.indexOf(' ') >= 0) {
            return "\"" + text.replace("\"", "\\\"") + "\"";
        }
        return escape(text);
    }

    /**
     * LIKE 转通配。
     *
     * @param value 值
     * @return 通配文本
     */
    private String wildcard(Object value) {
        String text = value == null ? "" : String.valueOf(value);
        return escape(text.replace("%", "*").replace("_", "?"));
    }

    /**
     * 转义 Solr 查询特殊字符。
     *
     * @param text 文本
     * @return 转义文本
     */
    private String escape(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if ("+-&|!(){}[]^\"~*?:\\/".indexOf(ch) >= 0 && ch != '*' && ch != '?') {
                sb.append('\\');
            }
            sb.append(ch);
        }
        return sb.toString();
    }

    /**
     * 参数值 URL 编码（只处理 `&`、`=`、空格与 `#`）。
     *
     * @param text 文本
     * @return 编码文本
     */
    private String encode(String text) {
        return text.replace("%", "%25").replace("&", "%26").replace("=", "%3D")
                .replace("#", "%23").replace(" ", "%20");
    }

    /**
     * 参数值 URL 解码。
     *
     * @param text 文本
     * @return 解码文本
     */
    private String decode(String text) {
        return text.replace("%20", " ").replace("%23", "#").replace("%3D", "=")
                .replace("%26", "&").replace("%25", "%");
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
     * 从 WHERE 取主键等值。
     *
     * @param where WHERE 树
     * @return 主键
     */
    private Object idFromWhere(BTreeNode where) {
        Object id = findId(where);
        if (id == null) {
            throw new UnsupportedOperationException("Solr 原子更新必须带 " + ID + " = 值 条件");
        }
        return id;
    }

    /**
     * 递归查找 {@code id = 值}。
     *
     * @param node 节点
     * @return 值，找不到返回 null
     */
    private Object findId(BTreeNode node) {
        if (node == null) {
            return null;
        }
        if (node.getType() == BTreeNode.Type.LOGIC) {
            Object left = findId(node.getLeft());
            return left != null ? left : findId(node.getRight());
        }
        if (node.getType() != BTreeNode.Type.COMPARE || !"=".equals(node.getOperator())) {
            return null;
        }
        BTreeNode left = node.getLeft();
        if (left == null || left.getType() != BTreeNode.Type.COLUMN || !ID.equalsIgnoreCase(left.getOperator())) {
            return null;
        }
        return node.getRight() == null ? null : node.getRight().getValue();
    }

    // ==================== 反向 ====================

    /**
     * 反向解析参数串。
     *
     * @param text 参数串
     * @return 可移植语句
     */
    private SqlTransferStatement reverseParams(String text) {
        Map<String, String> params = new LinkedHashMap<>();
        for (String pair : text.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            params.put(pair.substring(0, eq), decode(pair.substring(eq + 1)));
        }
        String query = params.getOrDefault("q", "*:*");
        BTreeNode where = new SolrFilterParser(query).parse();
        List<SqlTransferStatement.Sort> sorts = new ArrayList<>();
        String sort = params.get("sort");
        if (sort != null && !sort.isBlank()) {
            for (String item : sort.split(",")) {
                String[] parts = item.trim().split("\\s+");
                if (parts.length == 0 || parts[0].isBlank()) {
                    continue;
                }
                sorts.add(new SqlTransferStatement.Sort(parts[0],
                        parts.length > 1 && "desc".equalsIgnoreCase(parts[1])));
            }
        }
        int offset = parseInt(params.get("start"), 0);
        int limit = parseInt(params.get("rows"), 0);
        List<String> columns = new ArrayList<>();
        String fl = params.get("fl");
        if (fl != null && !fl.isBlank()) {
            for (String column : fl.split(",")) {
                columns.add(column.trim());
            }
        }
        return SqlTransferStatement.select("_", columns, columns.isEmpty(), where, sorts, limit, offset);
    }

    /**
     * 反向解析更新文档 JSON。
     *
     * @param text JSON 文本
     * @return 可移植语句
     */
    @SuppressWarnings("unchecked")
    private SqlTransferStatement reverseJson(String text) {
        Map<String, Object> root = JsonText.parseObject(text);
        if (root.containsKey("delete")) {
            Object delete = root.get("delete");
            String query = delete instanceof Map<?, ?> map
                    ? String.valueOf(((Map<String, Object>) map).get("query")) : String.valueOf(delete);
            return SqlTransferStatement.delete("_", new SolrFilterParser(query).parse());
        }
        if (!root.containsKey("add")) {
            throw new IllegalArgumentException("无法识别的 Solr 更新文档: " + abbreviate(text));
        }
        Object add = root.get("add");
        List<Map<String, Object>> operations = new ArrayList<>();
        if (add instanceof List<?> list) {
            for (Object item : list) {
                operations.add((Map<String, Object>) item);
            }
        } else {
            operations.add((Map<String, Object>) add);
        }
        List<Map<String, Object>> docs = new ArrayList<>();
        for (Map<String, Object> operation : operations) {
            docs.add((Map<String, Object>) operation.get("doc"));
        }
        if (docs.isEmpty()) {
            throw new IllegalArgumentException("Solr add 缺少 doc: " + abbreviate(text));
        }
        boolean atomic = docs.get(0).values().stream()
                .anyMatch(value -> value instanceof Map<?, ?> map && map.containsKey("set"));
        if (atomic) {
            Map<String, Object> doc = docs.get(0);
            Map<String, Object> values = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : doc.entrySet()) {
                if (entry.getValue() instanceof Map<?, ?> map) {
                    values.put(entry.getKey(), map.get("set"));
                }
            }
            Object id = doc.get(ID);
            BTreeNode where = id == null ? null
                    : BTreeNode.compare("=", BTreeNode.column(ID), BTreeNode.value(id));
            return SqlTransferStatement.update("_", values, where);
        }
        List<String> columns = new ArrayList<>(docs.get(0).keySet());
        List<List<Object>> rows = new ArrayList<>();
        for (Map<String, Object> doc : docs) {
            List<Object> row = new ArrayList<>();
            for (String column : columns) {
                row.add(doc.get(column));
            }
            rows.add(row);
        }
        return SqlTransferStatement.insert("_", columns, rows);
    }

    /**
     * 解析整数。
     *
     * @param text     文本
     * @param fallback 缺省值
     * @return 整数
     */
    private int parseInt(String text, int fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("需要整数，实际: " + text);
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
     * Solr 查询表达式解析器：把本类生成的查询串还原成表达式树。
     */
    private static final class SolrFilterParser {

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
         * @param input 查询文本
         */
        SolrFilterParser(String input) {
            this.input = input == null ? "" : input.trim();
        }

        /**
         * 解析。
         *
         * @return 表达式树；{@code *:*} 返回 null
         */
        BTreeNode parse() {
            if (input.isEmpty() || "*:*".equals(input)) {
                return null;
            }
            BTreeNode node = parseOr();
            skipSpace();
            if (pos < input.length()) {
                throw new IllegalArgumentException("Solr 查询解析不完整: " + input.substring(pos));
            }
            return node;
        }

        /**
         * 解析 OR。
         *
         * @return 表达式树
         */
        private BTreeNode parseOr() {
            BTreeNode left = parseAnd();
            while (true) {
                skipSpace();
                if (matchKeyword("OR")) {
                    left = BTreeNode.or(left, parseAnd());
                } else {
                    return left;
                }
            }
        }

        /**
         * 解析 AND。
         *
         * @return 表达式树
         */
        private BTreeNode parseAnd() {
            BTreeNode left = parseTerm();
            while (true) {
                skipSpace();
                if (pos >= input.length() || input.charAt(pos) == ')') {
                    return left;
                }
                if (peekKeyword("OR")) {
                    return left;
                }
                matchKeyword("AND");
                left = BTreeNode.and(left, parseTerm());
            }
        }

        /**
         * 预检关键字（不消费）。
         *
         * @param keyword 关键字
         * @return 命中返回 true
         */
        private boolean peekKeyword(String keyword) {
            int saved = pos;
            boolean hit = matchKeyword(keyword);
            pos = saved;
            return hit;
        }

        /**
         * 解析单个项。
         *
         * @return 表达式树
         */
        private BTreeNode parseTerm() {
            skipSpace();
            if (matchKeyword("NOT")) {
                return BTreeNode.not(parseTerm());
            }
            if (pos < input.length() && input.charAt(pos) == '(') {
                pos++;
                BTreeNode node = parseOr();
                skipSpace();
                expect(')');
                return node;
            }
            return parseAtom();
        }

        /**
         * 解析 {@code field:value}。
         *
         * @return 表达式树
         */
        private BTreeNode parseAtom() {
            skipSpace();
            int start = pos;
            while (pos < input.length() && input.charAt(pos) != ':') {
                pos++;
            }
            if (pos >= input.length()) {
                throw new IllegalArgumentException("Solr 条件缺少 ':'，位置 " + start);
            }
            String field = input.substring(start, pos);
            expect(':');
            skipSpace();
            char ch = pos < input.length() ? input.charAt(pos) : '\0';
            if (ch == '[' || ch == '{') {
                return range(field, ch == '{');
            }
            if (ch == '"') {
                return BTreeNode.compare("=", BTreeNode.column(field), BTreeNode.value(readQuoted()));
            }
            String token = readToken();
            if ("*".equals(token)) {
                return BTreeNode.compare("IS NOT NULL", BTreeNode.column(field), null);
            }
            String translated = token.replace("*", "%").replace("?", "_");
            if (translated.indexOf('%') >= 0 || translated.indexOf('_') >= 0) {
                return BTreeNode.compare("LIKE", BTreeNode.column(field), BTreeNode.value(translated));
            }
            return BTreeNode.compare("=", BTreeNode.column(field), BTreeNode.value(number(token)));
        }

        /**
         * 解析区间。
         *
         * @param field     字段
         * @param exclusive 是否开区间
         * @return 表达式树
         */
        private BTreeNode range(String field, boolean exclusive) {
            char open = input.charAt(pos);
            pos++;
            char close = open == '[' ? ']' : '}';
            int end = input.indexOf(close, pos);
            if (end < 0) {
                throw new IllegalArgumentException("Solr 区间未闭合: " + input.substring(pos));
            }
            String inner = input.substring(pos, end).trim();
            pos = end + 1;
            int space = inner.indexOf(" TO ");
            if (space < 0) {
                throw new IllegalArgumentException("Solr 区间缺少 TO: " + inner);
            }
            String low = inner.substring(0, space).trim();
            String high = inner.substring(space + 4).trim();
            BTreeNode column = BTreeNode.column(field);
            boolean lowOpen = "*".equals(low);
            boolean highOpen = "*".equals(high);
            if (lowOpen && highOpen) {
                return BTreeNode.compare("IS NOT NULL", column, null);
            }
            if (highOpen) {
                return BTreeNode.compare(exclusive ? ">" : ">=", column, BTreeNode.value(number(low)));
            }
            if (lowOpen) {
                return BTreeNode.compare(exclusive ? "<" : "<=", column, BTreeNode.value(number(high)));
            }
            return BTreeNode.compare("BETWEEN", column,
                    BTreeNode.compare("AND", BTreeNode.value(number(low)), BTreeNode.value(number(high))));
        }

        /**
         * 读取引号字符串。
         *
         * @return 内容
         */
        private String readQuoted() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < input.length()) {
                char ch = input.charAt(pos++);
                if (ch == '\\' && pos < input.length()) {
                    sb.append(input.charAt(pos++));
                } else if (ch == '"') {
                    return sb.toString();
                } else {
                    sb.append(ch);
                }
            }
            throw new IllegalArgumentException("Solr 引号未闭合");
        }

        /**
         * 读取裸 token（到空白或括号为止）。
         *
         * @return token
         */
        private String readToken() {
            int start = pos;
            while (pos < input.length() && !Character.isWhitespace(input.charAt(pos))
                    && input.charAt(pos) != ')' && input.charAt(pos) != '(') {
                pos++;
            }
            String token = input.substring(start, pos);
            return token.replace("\\", "");
        }

        /**
         * 匹配关键字（要求两侧为边界）。
         *
         * @param keyword 关键字
         * @return 命中并消费返回 true
         */
        private boolean matchKeyword(String keyword) {
            skipSpace();
            if (pos + keyword.length() > input.length()
                    || !input.regionMatches(true, pos, keyword, 0, keyword.length())) {
                return false;
            }
            int end = pos + keyword.length();
            if (end < input.length() && !Character.isWhitespace(input.charAt(end))) {
                return false;
            }
            pos = end;
            return true;
        }

        /**
         * 文本转数字（能转则转）。
         *
         * @param text 文本
         * @return 数字或文本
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
                throw new IllegalArgumentException("期望 '" + expected + "'，位置 " + pos);
            }
            pos++;
        }
    }
}
