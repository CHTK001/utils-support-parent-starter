package com.chua.lucene.support.transfer;

import com.chua.common.support.lang.ast.BTreeNode;
import com.chua.common.support.lang.datasource.transfer.SqlTransferCapability;
import com.chua.common.support.lang.datasource.transfer.SqlTransferConnector;
import com.chua.common.support.lang.datasource.transfer.SqlTransferResult;
import com.chua.common.support.lang.datasource.transfer.SqlTransferStatement;
import com.chua.common.support.spi.annotations.Spi;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.DocValuesFieldExistsQuery;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.BoostQuery;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.NormsFieldExistsQuery;
import org.apache.lucene.search.PhraseQuery;
import org.apache.lucene.search.PrefixQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TermRangeQuery;
import org.apache.lucene.search.WildcardQuery;
import org.apache.lucene.util.BytesRef;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * SQL ↔ Lucene 查询表达式转换器。
 *
 * <p>词表：表名不进入 Lucene 表达式（Lucene 的索引是单索引多文档，表和字段都在同一索引内），
 * 列名映射为字段名；{@code SELECT * FROM t WHERE ...} 只取 WHERE 部分。</p>
 *
 * <p>正向产物示例：</p>
 * <pre>
 *   WHERE name = 'tom' AND age &gt;= 18
 *   → +name:tom +age:[18 TO *]
 * </pre>
 *
 * <p>写语句（INSERT/UPDATE/DELETE）在 Lucene 里没有文本语言（只有 {@code IndexWriter} API），
 * 因此能力位为 false，转换时显式抛 {@link UnsupportedOperationException}。</p>
 *
 * <p>反向解析走 Lucene 自带的 {@code QueryParser} + 查询对象遍历，
 * 只保证还原本类生成的那几种查询（Term/Prefix/Wildcard/Range/Exists/Boolean），
 * 其它查询形态（函数查询、跨度查询等）显式拒绝。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("lucene")
public class LuceneTransferConnector implements SqlTransferConnector {

    /**
     * 语言标识。
     */
    private static final String LANGUAGE = "lucene";

    /**
     * 默认字段（仅用于反向解析，正向不产生该字段）。
     */
    private static final String DEFAULT_FIELD = "_all";

    @Override
    public String language() {
        return LANGUAGE;
    }

    @Override
    public SqlTransferCapability capability() {
        return SqlTransferCapability.readOnly(false, false,
                "Lucene 只有查询表达式；写入走 IndexWriter API，排序/分页由调用方在检索参数上设置");
    }

    @Override
    public SqlTransferResult translate(SqlTransferStatement statement) {
        capability().check(statement);
        if (statement.hasExpressions() || statement.hasGrouping()) {
            throw new UnsupportedOperationException(
                    "Lucene 查询表达式不支持表达式投影 / GROUP BY / HAVING，请改用 SELECT *");
        }
        if (!statement.selectAll() && !statement.columns().isEmpty()) {
            // 投影不进入查询表达式（Lucene 用 StoredFields 取列），不静默丢弃语义
            throw new UnsupportedOperationException("Lucene 查询表达式不支持投影列，请改用 SELECT *");
        }
        return SqlTransferResult.of(LANGUAGE, render(statement.where()));
    }

    @Override
    public SqlTransferStatement reverse(SqlTransferResult result) {
        String expression = result.statement() == null ? "" : result.statement().trim();
        if (expression.isEmpty() || "*:*".equals(expression)) {
            return SqlTransferStatement.select(DEFAULT_FIELD, List.of(), true, null, List.of(), 0, 0);
        }
        try (Analyzer analyzer = new StandardAnalyzer()) {
            Query query = new org.apache.lucene.queryparser.classic.QueryParser(DEFAULT_FIELD, analyzer)
                    .parse(expression);
            return SqlTransferStatement.select(DEFAULT_FIELD, List.of(), true,
                    toTree(query), List.of(), 0, 0);
        } catch (org.apache.lucene.queryparser.classic.ParseException e) {
            throw new IllegalArgumentException("Lucene 表达式无法解析: " + expression, e);
        }
    }

    // ==================== 正向 ====================

    /**
     * 渲染 WHERE 表达式。
     *
     * @param where 表达式树，可为 null
     * @return Lucene 表达式
     */
    private String render(BTreeNode where) {
        if (where == null) {
            return "*:*";
        }
        return renderNode(where);
    }

    /**
     * 渲染单个节点。
     *
     * @param node 节点
     * @return 表达式
     */
    private String renderNode(BTreeNode node) {
        return switch (node.getType()) {
            case LOGIC -> "(" + renderNode(node.getLeft())
                    + ("OR".equalsIgnoreCase(node.getOperator()) ? " OR " : " AND ")
                    + renderNode(node.getRight()) + ")";
            case NOT -> "(*:* AND NOT " + renderNode(node.getRight()) + ")";
            case COMPARE -> renderCompare(node);
            case COLUMN -> field(node.getOperator()) + ":*";
            case VALUE -> escapeValue(node.getValue());
            case FUNCTION -> throw new UnsupportedOperationException("Lucene 表达式不支持函数: "
                    + node.getOperator());
            case RAW -> node.getOperator();
        };
    }

    /**
     * 渲染比较。
     *
     * @param node 比较节点
     * @return 表达式
     */
    private String renderCompare(BTreeNode node) {
        String name = field(node.getLeft().getOperator());
        String op = node.getOperator() == null ? "=" : node.getOperator().trim().toUpperCase(Locale.ROOT);
        return switch (op) {
            case "=" -> name + ":" + escapeValue(value(node.getRight()));
            case "!=", "<>" -> "(*:* AND NOT " + name + ":" + escapeValue(value(node.getRight())) + ")";
            case ">" -> name + ":{" + escapeValue(value(node.getRight())) + " TO *]";
            case ">=" -> name + ":[" + escapeValue(value(node.getRight())) + " TO *]";
            case "<" -> name + ":[* TO " + escapeValue(value(node.getRight())) + "}";
            case "<=" -> name + ":[* TO " + escapeValue(value(node.getRight())) + "]";
            case "LIKE" -> name + ":" + wildcard(value(node.getRight()));
            case "NOT LIKE" -> "(*:* AND NOT " + name + ":" + wildcard(value(node.getRight())) + ")";
            case "IN" -> inList(name, node.getRight(), false);
            case "NOT IN" -> inList(name, node.getRight(), true);
            case "BETWEEN" -> name + ":[" + escapeValue(value(node.getRight().getLeft()))
                    + " TO " + escapeValue(value(node.getRight().getRight())) + "]";
            case "NOT BETWEEN" -> "(*:* AND NOT " + name + ":[" + escapeValue(value(node.getRight().getLeft()))
                    + " TO " + escapeValue(value(node.getRight().getRight())) + "])";
            case "IS NULL" -> "(*:* AND NOT " + name + ":*)";
            case "IS NOT NULL" -> name + ":*";
            default -> throw new UnsupportedOperationException("Lucene 不支持操作符: " + op);
        };
    }

    /**
     * 渲染 IN / NOT IN。
     *
     * @param name   字段名
     * @param list   取值节点
     * @param negate 是否取反
     * @return 表达式
     */
    private String inList(String name, BTreeNode list, boolean negate) {
        List<Object> values = values(list);
        if (values.isEmpty()) {
            throw new IllegalArgumentException("IN 取值不能为空");
        }
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(" OR ");
            }
            sb.append(name).append(':').append(escapeValue(values.get(i)));
        }
        sb.append(')');
        return negate ? "(*:* AND NOT " + sb + ")" : sb.toString();
    }

    /**
     * 取 IN 列表值。
     *
     * @param node 取值节点
     * @return 取值
     */
    private List<Object> values(BTreeNode node) {
        Object value = node == null ? null : node.getValue();
        if (value instanceof java.util.Collection<?> collection) {
            return new ArrayList<>(collection);
        }
        if (value instanceof Object[] array) {
            return new ArrayList<>(java.util.Arrays.asList(array));
        }
        if (value instanceof String text) {
            return com.chua.common.support.lang.datasource.transfer.SqlStatements.parseInlineList(text);
        }
        throw new IllegalArgumentException("IN 取值必须是集合: " + value);
    }

    /**
     * 取右值原始对象。
     *
     * @param node 节点
     * @return 值
     */
    private Object value(BTreeNode node) {
        if (node == null) {
            throw new IllegalArgumentException("比较右侧缺少取值");
        }
        if (node.getType() == BTreeNode.Type.COLUMN) {
            return node.getOperator();
        }
        return node.getValue();
    }

    /**
     * 值转 Lucene 字面量（含特殊字符时加引号）。
     *
     * @param value 值
     * @return 字面量
     */
    private String escapeValue(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        String text = String.valueOf(value);
        boolean special = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if ("+-&|!(){}[]^\"~*?:\\/".indexOf(ch) >= 0 || Character.isWhitespace(ch)) {
                special = true;
                break;
            }
        }
        if (!special) {
            return text;
        }
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /**
     * LIKE 模式转 Lucene 通配（{@code %} → {@code *}、{@code _} → {@code ?}）。
     *
     * @param value 原始值
     * @return 通配字面量
     */
    private String wildcard(Object value) {
        String text = value == null ? "" : String.valueOf(value);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '%') {
                sb.append('*');
            } else if (ch == '_') {
                sb.append('?');
            } else if ("+-&|!(){}[]^\"~:\\/".indexOf(ch) >= 0) {
                sb.append('\\').append(ch);
            } else {
                sb.append(ch);
            }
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
        String trimmed = name.trim();
        if (trimmed.indexOf(':') >= 0 || trimmed.indexOf(' ') >= 0) {
            throw new IllegalArgumentException("非法字段名: " + name);
        }
        return trimmed;
    }

    // ==================== 反向 ====================

    /**
     * Lucene 查询对象转表达式树。
     *
     * @param query 查询
     * @return 表达式树，{@code MatchAllDocs} 返回 null
     */
    private BTreeNode toTree(Query query) {
        if (query instanceof BoostQuery boost) {
            return toTree(boost.getQuery());
        }
        if (query instanceof MatchAllDocsQuery) {
            return null;
        }
        if (query instanceof TermQuery term) {
            return compare("=", term.getTerm().field(), term.getTerm().text());
        }
        if (query instanceof PhraseQuery phrase) {
            StringBuilder sb = new StringBuilder();
            for (Term term : phrase.getTerms()) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(term.text());
            }
            return compare("=", phrase.getTerms()[0].field(), sb.toString());
        }
        if (query instanceof PrefixQuery prefix) {
            return compare("LIKE", prefix.getPrefix().field(), prefix.getPrefix().text() + "%");
        }
        if (query instanceof WildcardQuery wildcard) {
            String text = wildcard.getTerm().text().replace("*", "%").replace("?", "_");
            return compare("LIKE", wildcard.getTerm().field(), text);
        }
        if (query instanceof TermRangeQuery range) {
            return rangeToTree(range);
        }
        if (query instanceof DocValuesFieldExistsQuery exists) {
            return BTreeNode.compare("IS NOT NULL", BTreeNode.column(exists.getField()), null);
        }
        if (query instanceof NormsFieldExistsQuery exists) {
            return BTreeNode.compare("IS NOT NULL", BTreeNode.column(exists.getField()), null);
        }
        if (query instanceof BooleanQuery booleanQuery) {
            return booleanToTree(booleanQuery);
        }
        throw new UnsupportedOperationException("无法反向解析 Lucene 查询: "
                + query.getClass().getSimpleName());
    }

    /**
     * 范围查询转表达式树。
     *
     * @param range 范围查询
     * @return 表达式树
     */
    private BTreeNode rangeToTree(TermRangeQuery range) {
        Object lower = number(text(range.getLowerTerm()));
        Object upper = number(text(range.getUpperTerm()));
        boolean includeLower = range.includesLower();
        boolean includeUpper = range.includesUpper();
        if (lower == null && upper == null) {
            return compare("IS NOT NULL", range.getField(), null);
        }
        if (upper == null) {
            return compare(includeLower ? ">=" : ">", range.getField(), lower);
        }
        if (lower == null) {
            return compare(includeUpper ? "<=" : "<", range.getField(), upper);
        }
        return BTreeNode.compare("BETWEEN", BTreeNode.column(range.getField()),
                BTreeNode.compare("AND", BTreeNode.value(lower), BTreeNode.value(upper)));
    }

    /**
     * 文本能转数字就转（Lucene 范围端点是字符串，回写成 SQL 时不带引号）。
     *
     * @param text 文本
     * @return 数字或原文本；null 原样返回
     */
    private Object number(String text) {
        if (text == null) {
            return null;
        }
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
     * 布尔查询转表达式树。
     *
     * @param query 布尔查询
     * @return 表达式树
     */
    private BTreeNode booleanToTree(BooleanQuery query) {
        BTreeNode result = null;
        List<BTreeNode> negatives = new ArrayList<>();
        for (BooleanClause clause : query) {
            BTreeNode node = toTree(clause.getQuery());
            if (node == null) {
                continue;
            }
            if (clause.getOccur() == BooleanClause.Occur.MUST_NOT) {
                negatives.add(node);
                continue;
            }
            result = result == null ? node : BTreeNode.and(result, node);
        }
        for (BTreeNode negative : negatives) {
            BTreeNode not = BTreeNode.not(negative);
            result = result == null ? not : BTreeNode.and(result, not);
        }
        return result;
    }

    /**
     * 组装比较。
     *
     * @param operator 运算符
     * @param field    字段
     * @param value    值
     * @return 表达式树
     */
    private BTreeNode compare(String operator, String field, Object value) {
        return BTreeNode.compare(operator, BTreeNode.column(field), BTreeNode.value(value));
    }

    /**
     * 读取范围端点文本。
     *
     * @param term 端点
     * @return 文本，{@code *} 或空时返回 null
     */
    private String text(BytesRef term) {
        if (term == null) {
            return null;
        }
        String text = term.utf8ToString();
        return "*".equals(text) || text.isEmpty() ? null : text;
    }
}
