package com.chua.common.support.lang.datasource.ast;

import com.chua.common.support.spi.annotations.Spi;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 简单 SQL AST 解析器（SPI 别名 {@code sql}）。
 *
 * <p>支持单表 SELECT / INSERT / UPDATE / DELETE，参数占位（{@code ?} / {@code $pN}）
 * 保留为 {@link AstExpr.Parameter}，不做字面量代回。复杂语法显式拒绝，不静默丢弃。</p>
 *
 * @author CH
 * @since 4.0.0.56
 */
@Spi("sql")
public class SqlAstParser implements AstParser {

    @Override
    public String language() {
        return "sql";
    }

    @Override
    public AstStatement parse(String statement, List<Object> parameters) {
        if (statement == null || statement.isBlank()) {
            throw new IllegalArgumentException("SQL 不能为空");
        }
        Lexer lexer = new Lexer(statement.trim(), parameters == null ? List.of() : parameters);
        String head = lexer.peekWord();
        AstStatement result = switch (head.toUpperCase(Locale.ROOT)) {
            case "SELECT" -> select(lexer);
            case "INSERT" -> insert(lexer);
            case "UPDATE" -> update(lexer);
            case "DELETE" -> delete(lexer);
            default -> throw new IllegalArgumentException("不支持的语句类型: " + head);
        };
        if (lexer.hasRemaining()) {
            throw new IllegalArgumentException("无法解析的尾部内容: " + lexer.remaining());
        }
        return result;
    }

    /**
     * 解析 SELECT。
     *
     * @param l 词法器
     * @return AST
     */
    private AstStatement.Select select(Lexer l) {
        l.expectWord("SELECT");
        List<AstStatement.Projection> projections = new ArrayList<>();
        if (l.consumeChar('*')) {
            projections.add(new AstStatement.Projection(new AstExpr.Star(), null));
        } else {
            do {
                AstExpr expr = expression(l);
                String alias = null;
                if (l.consumeWord("AS")) {
                    alias = l.nextIdentifier();
                } else if (l.isIdentifier() && !l.isClauseWord()) {
                    alias = l.nextIdentifier();
                }
                projections.add(new AstStatement.Projection(expr, alias));
            } while (l.consume(','));
        }
        l.expectWord("FROM");
        String table = l.nextIdentifier();
        String alias = l.isIdentifier() && !l.isClauseWord() && !l.isJoinWord() ? l.nextIdentifier() : null;
        List<AstStatement.Join> joins = new ArrayList<>();
        while (l.isJoinWord()) {
            String kind = l.nextJoinKind();
            String joinedTable = l.nextIdentifier();
            String joinedAlias = l.isIdentifier() && !l.isClauseWord() && !l.isJoinWord()
                    ? l.nextIdentifier() : null;
            AstPredicate on = l.consumeWord("ON") ? predicate(l) : null;
            joins.add(new AstStatement.Join(kind, joinedTable, joinedAlias, on));
        }
        AstPredicate where = l.consumeWord("WHERE") ? predicate(l) : null;
        List<AstExpr> groupBy = new ArrayList<>();
        if (l.consumeWord("GROUP")) {
            l.expectWord("BY");
            do {
                groupBy.add(expression(l));
            } while (l.consume(','));
        }
        AstPredicate having = l.consumeWord("HAVING") ? predicate(l) : null;
        List<AstStatement.Order> orderBy = new ArrayList<>();
        if (l.consumeWord("ORDER")) {
            l.expectWord("BY");
            do {
                AstExpr expr = expression(l);
                boolean desc = false;
                if (l.consumeWord("DESC")) {
                    desc = true;
                } else {
                    l.consumeWord("ASC");
                }
                orderBy.add(new AstStatement.Order(expr, desc));
            } while (l.consume(','));
        }
        int limit = 0;
        int offset = 0;
        if (l.consumeWord("LIMIT")) {
            limit = l.nextInt();
            if (l.consumeWord("OFFSET")) {
                offset = l.nextInt();
            }
        } else if (l.consumeWord("LIMIT")) {
            offset = l.nextInt();
            l.expect(',');
            limit = l.nextInt();
        }
        return new AstStatement.Select(table, alias,
                projections, joins, where, groupBy, having, orderBy, limit, offset);
    }

    /**
     * 解析 INSERT。
     *
     * @param l 词法器
     * @return AST
     */
    private AstStatement.Insert insert(Lexer l) {
        l.expectWord("INSERT");
        l.expectWord("INTO");
        String table = l.nextIdentifier();
        l.expect('(');
        List<String> columns = new ArrayList<>();
        do {
            columns.add(l.nextIdentifier());
        } while (l.consume(','));
        l.expect(')');
        l.expectWord("VALUES");
        List<List<AstExpr>> rows = new ArrayList<>();
        do {
            l.expect('(');
            List<AstExpr> row = new ArrayList<>();
            do {
                row.add(literalOrParam(l));
            } while (l.consume(','));
            l.expect(')');
            rows.add(row);
        } while (l.consume(','));
        if (rows.stream().anyMatch(row -> row.size() != columns.size())) {
            throw new IllegalArgumentException("INSERT 列数与值数不一致");
        }
        return new AstStatement.Insert(table, columns, rows);
    }

    /**
     * 解析 UPDATE。
     *
     * @param l 词法器
     * @return AST
     */
    private AstStatement.Update update(Lexer l) {
        l.expectWord("UPDATE");
        String table = l.nextIdentifier();
        l.expectWord("SET");
        Map<String, AstExpr> assignments = new LinkedHashMap<>();
        do {
            String column = l.nextIdentifier();
            l.expect('=');
            assignments.put(column, literalOrParam(l));
        } while (l.consume(','));
        AstPredicate where = l.consumeWord("WHERE") ? predicate(l) : null;
        return new AstStatement.Update(table, assignments, where);
    }

    /**
     * 解析 DELETE。
     *
     * @param l 词法器
     * @return AST
     */
    private AstStatement.Delete delete(Lexer l) {
        l.expectWord("DELETE");
        l.expectWord("FROM");
        String table = l.nextIdentifier();
        AstPredicate where = l.consumeWord("WHERE") ? predicate(l) : null;
        return new AstStatement.Delete(table, where);
    }

    /**
     * 解析 OR / AND / NOT / 比较。
     *
     * @param l 词法器
     * @return 条件节点
     */
    private AstPredicate predicate(Lexer l) {
        List<AstPredicate> orItems = new ArrayList<>();
        orItems.add(andPredicate(l));
        while (l.consumeWord("OR")) {
            orItems.add(andPredicate(l));
        }
        return orItems.size() == 1 ? orItems.get(0) : new AstPredicate.Logic("OR", orItems);
    }

    /**
     * 解析 AND 与比较。
     *
     * @param l 词法器
     * @return 条件节点
     */
    private AstPredicate andPredicate(Lexer l) {
        List<AstPredicate> andItems = new ArrayList<>();
        andItems.add(atomPredicate(l));
        while (l.consumeWord("AND")) {
            andItems.add(atomPredicate(l));
        }
        return andItems.size() == 1 ? andItems.get(0) : new AstPredicate.Logic("AND", andItems);
    }

    /**
     * 解析单个条件（支持括号、NOT、IS NULL、IN、BETWEEN、比较）。
     *
     * @param l 词法器
     * @return 条件节点
     */
    private AstPredicate atomPredicate(Lexer l) {
        if (l.consumeWord("EXISTS")) {
            l.expect('(');
            AstStatement sub = select(l);
            l.expect(')');
            return new AstPredicate.Exists(sub, false);
        }
        if (l.consume('(')) {
            AstPredicate nested = predicate(l);
            l.expect(')');
            return nested;
        }
        if (l.consumeWord("NOT")) {
            if (l.consumeWord("EXISTS")) {
                l.expect('(');
                AstStatement sub = select(l);
                l.expect(')');
                return new AstPredicate.Exists(sub, true);
            }
            return new AstPredicate.Logic("NOT", List.of(atomPredicate(l)));
        }
        AstExpr left = expression(l);
        if (l.consumeWord("IS")) {
            boolean negated = l.consumeWord("NOT");
            l.expectWord("NULL");
            return new AstPredicate.IsNull(left, negated);
        }
        boolean negated = false;
        if (l.consumeWord("NOT")) {
            negated = true;
        }
        if (l.consumeWord("IN")) {
            l.expect('(');
            if (l.peekWord().equalsIgnoreCase("SELECT")) {
                AstStatement sub = select(l);
                l.expect(')');
                return new AstPredicate.In(left, new AstExpr.SubQuery(sub), negated);
            }
            List<AstExpr> values = new ArrayList<>();
            if (!l.consume(')')) {
                do {
                    values.add(literalOrParam(l));
                } while (l.consume(','));
                l.expect(')');
            }
            return new AstPredicate.In(left, new AstExpr.Function("IN_LIST", values), negated);
        }
        if (l.consumeWord("BETWEEN")) {
            AstExpr lower = literalOrParam(l);
            l.expectWord("AND");
            AstExpr upper = literalOrParam(l);
            return new AstPredicate.Between(left, lower, upper, true, true, negated);
        }
        if (l.consumeWord("LIKE")) {
            return new AstPredicate.Compare(negated ? "NOT LIKE" : "LIKE", left, literalOrParam(l));
        }
        String op = l.nextOperator();
        return new AstPredicate.Compare(op, left, literalOrParam(l));
    }

    /**
     * 解析列或函数表达式。
     *
     * @param l 词法器
     * @return 表达式
     */
    private AstExpr expression(Lexer l) {
        String name = l.nextIdentifier();
        if (l.consume('.')) {
            String table = name;
            name = l.nextIdentifier();
            if (l.consume('(')) {
                return function(table + "." + name, l);
            }
            return new AstExpr.Column(table, name);
        }
        if (l.consume('(')) {
            return function(name, l);
        }
        return new AstExpr.Column(name);
    }

    /**
     * 解析函数参数列表。
     *
     * @param name 函数名
     * @param l    词法器
     * @return 函数表达式
     */
    private AstExpr function(String name, Lexer l) {
        List<AstExpr> args = new ArrayList<>();
        if (l.consumeChar('*')) {
            args.add(new AstExpr.Star());
            l.expect(')');
        } else if (!l.consume(')')) {
            do {
                args.add(argument(l));
            } while (l.consume(','));
            l.expect(')');
        }
        return new AstExpr.Function(name.toUpperCase(Locale.ROOT), args);
    }

    /**
     * 解析函数参数（列、字面量、参数或嵌套函数）。
     *
     * @param l 词法器
     * @return 参数表达式
     */
    private AstExpr argument(Lexer l) {
        AstExpr left = argumentAtom(l);
        while (l.peekArithmetic() != null) {
            String op = l.peekArithmetic();
            l.consumeArithmetic();
            left = new AstExpr.Binary(op, left, argumentAtom(l));
        }
        return left;
    }

    /**
     * 解析函数参数原子。
     *
     * @param l 词法器
     * @return 原子表达式
     */
    private AstExpr argumentAtom(Lexer l) {
        String word = l.peekWord();
        if ("NULL".equalsIgnoreCase(word) || "TRUE".equalsIgnoreCase(word) || "FALSE".equalsIgnoreCase(word)) {
            l.nextIdentifier();
            return new AstExpr.Literal("NULL".equalsIgnoreCase(word) ? null
                    : Boolean.valueOf("TRUE".equalsIgnoreCase(word)));
        }
        if (l.consume('?') || l.consumeDollarP()) {
            int explicit = l.peekDigits();
            if (explicit >= 0) {
                l.consumeDigits();
                l.checkParamIndex(explicit);
                return new AstExpr.Parameter(explicit);
            }
            return new AstExpr.Parameter(l.nextParamIndex());
        }
        String token = l.peekWord();
        if (token.startsWith("'")) {
            String raw = l.nextToken();
            return new AstExpr.Literal(raw.substring(1, raw.length() - 1).replace("''", "'"));
        }
        if (token.matches("[+-]?\\d+(\\.\\d+)?")) {
            l.nextToken();
            return new AstExpr.Literal(token.contains(".") ? Double.parseDouble(token) : Long.parseLong(token));
        }
        return expression(l);
    }

    /**
     * 解析字面量或参数占位。
     *
     * @param l 词法器
     * @return 表达式
     */
    private AstExpr literalOrParam(Lexer l) {
        String word = l.peekWord();
        if ("NULL".equalsIgnoreCase(word) || "TRUE".equalsIgnoreCase(word) || "FALSE".equalsIgnoreCase(word)) {
            l.nextIdentifier();
            return new AstExpr.Literal("NULL".equalsIgnoreCase(word) ? null
                    : Boolean.valueOf("TRUE".equalsIgnoreCase(word)));
        }
        if (l.consume('?') || l.consumeDollarP()) {
            int explicit = l.peekDigits();
            if (explicit >= 0) {
                l.consumeDigits();
                l.checkParamIndex(explicit);
                return new AstExpr.Parameter(explicit);
            }
            return new AstExpr.Parameter(l.nextParamIndex());
        }
        if (l.isIdentifier() && !l.isClauseWord() && !l.isJoinWord()) {
            return expression(l);
        }
        String token = l.nextToken();
        if (token.startsWith("'") && token.endsWith("'") && token.length() >= 2) {
            return new AstExpr.Literal(token.substring(1, token.length() - 1).replace("''", "'"));
        }
        try {
            return new AstExpr.Literal(Long.valueOf(token));
        } catch (NumberFormatException ignored) {
            // 浮点
        }
        try {
            return new AstExpr.Literal(Double.parseDouble(token));
        } catch (NumberFormatException ignored) {
            throw new IllegalArgumentException("无法解析的取值: " + token);
        }
    }

    /**
     * 轻量词法器。
     */
    private static final class Lexer {

        private final String text;
        private final List<Object> parameters;
        private int pos;
        private int paramIndex;

        private Lexer(String text, List<Object> parameters) {
            this.text = text;
            this.parameters = parameters;
        }

        private boolean hasRemaining() {
            skipSpace();
            return pos < text.length();
        }

        private String remaining() {
            return text.substring(pos);
        }

        private void skipSpace() {
            while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
                pos++;
            }
        }

        private boolean consumeChar(char c) {
            skipSpace();
            if (pos < text.length() && text.charAt(pos) == c) {
                pos++;
                return true;
            }
            return false;
        }

        private boolean consume(char c) {
            return consumeChar(c);
        }

        private void expect(char c) {
            if (!consumeChar(c)) {
                throw new IllegalArgumentException("期望字符 '" + c + "'，实际: " + remaining());
            }
        }

        private boolean consumeDollarP() {
            skipSpace();
            if (pos + 2 <= text.length() && text.charAt(pos) == '$'
                    && Character.toLowerCase(text.charAt(pos + 1)) == 'p') {
                pos += 2;
                return true;
            }
            return false;
        }

        private boolean consumeWord(String word) {
            skipSpace();
            if (pos + word.length() <= text.length()
                    && text.regionMatches(true, pos, word, 0, word.length())
                    && (pos + word.length() == text.length()
                    || !isWordChar(text.charAt(pos + word.length())))) {
                pos += word.length();
                return true;
            }
            return false;
        }

        private void expectWord(String word) {
            if (!consumeWord(word)) {
                throw new IllegalArgumentException("期望关键字 " + word + "，实际: " + remaining());
            }
        }

        private String peekWord() {
            skipSpace();
            int start = pos;
            while (pos < text.length() && isWordChar(text.charAt(pos))) {
                pos++;
            }
            String word = text.substring(start, pos);
            pos = start;
            return word;
        }

        private boolean isIdentifier() {
            skipSpace();
            return pos < text.length() && (Character.isLetter(text.charAt(pos)) || text.charAt(pos) == '_');
        }

        private boolean isClauseWord() {
            String word = peekWord().toUpperCase(Locale.ROOT);
            return word.equals("FROM") || word.equals("WHERE") || word.equals("GROUP")
                    || word.equals("HAVING") || word.equals("ORDER") || word.equals("LIMIT")
                    || word.equals("OFFSET") || word.equals("SET") || word.equals("VALUES")
                    || word.equals("AND") || word.equals("OR") || word.equals("AS")
                    || word.equals("ON") || word.equals("INNER") || word.equals("LEFT")
                    || word.equals("RIGHT") || word.equals("FULL") || word.equals("OUTER")
                    || word.equals("JOIN");
        }

        private boolean isJoinWord() {
            String word = peekWord().toUpperCase(Locale.ROOT);
            return word.equals("JOIN") || word.equals("INNER") || word.equals("LEFT")
                    || word.equals("RIGHT") || word.equals("FULL");
        }

        private String nextJoinKind() {
            String word = peekWord().toUpperCase(Locale.ROOT);
            if (word.equals("LEFT") || word.equals("RIGHT") || word.equals("FULL")) {
                consumeWord(word);
                consumeWord("OUTER");
                consumeWord("JOIN");
                return word.equals("LEFT") ? ">" : word.equals("RIGHT") ? "<" : "><";
            }
            if (word.equals("INNER")) {
                consumeWord("INNER");
                consumeWord("JOIN");
                return "<>";
            }
            consumeWord("JOIN");
            return "<>";
        }

        private String nextIdentifier() {
            skipSpace();
            int start = pos;
            while (pos < text.length() && isWordChar(text.charAt(pos))) {
                pos++;
            }
            if (start == pos) {
                throw new IllegalArgumentException("期望标识符，实际: " + remaining());
            }
            return text.substring(start, pos);
        }

        private int peekDigits() {
            skipSpace();
            int start = pos;
            while (pos < text.length() && Character.isDigit(text.charAt(pos))) {
                pos++;
            }
            if (start == pos) {
                return -1;
            }
            int value = Integer.parseInt(text.substring(start, pos));
            pos = start;
            return value;
        }

        private void consumeDigits() {
            while (pos < text.length() && Character.isDigit(text.charAt(pos))) {
                pos++;
            }
        }

        private int nextInt() {
            skipSpace();
            int start = pos;
            while (pos < text.length() && Character.isDigit(text.charAt(pos))) {
                pos++;
            }
            if (start == pos) {
                throw new IllegalArgumentException("期望整数，实际: " + remaining());
            }
            return Integer.parseInt(text.substring(start, pos));
        }

        private String peekArithmetic() {
            skipSpace();
            for (String op : List.of("+", "-", "*", "/")) {
                if (text.startsWith(op, pos)) {
                    return op;
                }
            }
            return null;
        }

        private void consumeArithmetic() {
            skipSpace();
            pos++;
        }

        private String nextOperator() {
            skipSpace();
            for (String op : List.of("<>", "!=", ">=", "<=", "=", ">", "<")) {
                if (text.startsWith(op, pos)) {
                    pos += op.length();
                    return op;
                }
            }
            throw new IllegalArgumentException("期望比较运算符，实际: " + remaining());
        }

        private String nextToken() {
            skipSpace();
            int start = pos;
            if (pos < text.length() && text.charAt(pos) == '\'') {
                pos++;
                while (pos < text.length()) {
                    if (text.charAt(pos) == '\'' && pos + 1 < text.length() && text.charAt(pos + 1) == '\'') {
                        pos += 2;
                        continue;
                    }
                    if (text.charAt(pos) == '\'') {
                        pos++;
                        break;
                    }
                    pos++;
                }
                return text.substring(start, pos);
            }
            while (pos < text.length() && !Character.isWhitespace(text.charAt(pos))
                    && "(),".indexOf(text.charAt(pos)) < 0) {
                pos++;
            }
            if (start == pos) {
                throw new IllegalArgumentException("期望取值，实际: " + remaining());
            }
            return text.substring(start, pos);
        }

        private int nextParamIndex() {
            checkParamIndex(paramIndex);
            return paramIndex++;
        }

        private void checkParamIndex(int index) {
            if (index >= parameters.size()) {
                throw new IllegalArgumentException("缺少参数 #" + index + "（共 " + parameters.size() + " 个）");
            }
        }

        private static boolean isWordChar(char c) {
            return Character.isLetterOrDigit(c) || c == '_' || c == '$' || c == '?';
        }
    }
}
