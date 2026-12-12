package com.chua.datasource.support.engine;
import com.chua.common.support.collection.wrap.Wraps;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import com.chua.datasource.support.engine.MemorySqlAst.BetweenNode;
import com.chua.datasource.support.engine.MemorySqlAst.BinaryNode;
import com.chua.datasource.support.engine.MemorySqlAst.ColumnNode;
import com.chua.datasource.support.engine.MemorySqlAst.DeletePlan;
import com.chua.datasource.support.engine.MemorySqlAst.DmlPlan;
import com.chua.datasource.support.engine.MemorySqlAst.InNode;
import com.chua.datasource.support.engine.MemorySqlAst.InsertPlan;
import com.chua.datasource.support.engine.MemorySqlAst.IsNullNode;
import com.chua.datasource.support.engine.MemorySqlAst.LikeNode;
import com.chua.datasource.support.engine.MemorySqlAst.LiteralNode;
import com.chua.datasource.support.engine.MemorySqlAst.Node;
import com.chua.datasource.support.engine.MemorySqlAst.NotNode;
import com.chua.datasource.support.engine.MemorySqlAst.OrderItem;
import com.chua.datasource.support.engine.MemorySqlAst.ParamMarker;
import com.chua.datasource.support.engine.MemorySqlAst.SelectStmt;
import com.chua.datasource.support.engine.MemorySqlAst.UpdatePlan;
import com.chua.datasource.support.engine.MemorySqlLex.TokenStream;

/**
 * 内存引擎原生 SQL 解析器：将单表 SQL 编译为二叉表达式树（AST），
 * 求值时以内存 列表 行引用为输入执行过滤 / 投影 / 排序 / 截断管道。
 *
 * <p>支持：SELECT 列清单 / * / COUNT(*) / 标量聚合 MAX|MIN|SUM|AVG|COUNT(列)、WHERE、ORDER BY、LIMIT [OFFSET]、
 * 插入 多值、更新 设置、删除，运算符 = != &lt;&gt; &lt; &lt;= &gt; &gt;=
 * LIKE 入 BETWEEN 是否 [NOT] 空 及 和 / 或 / 括号 / NOT，支持 ? 参数绑定。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public class MemorySqlParser {

    /**
     * 支持的标量聚合函数名（大写）。COUNT 允许 {@code *} 参数，其余只接受列名。
     */
    private static final Set<String> AGGREGATES = Set.of("COUNT", "MAX", "MIN", "SUM", "AVG");

    /**
     * 解析并执行查询。
     *
     * @param sql    选择 语句
     * @param rows   从 表对应的行引用列表
     * @param params 绑定参数
     * @return 结果行集合
     */
    public List<java.util.Map<String, Object>> executeQuery(String sql, List<?> rows, Object[] params) {
        SelectStmt stmt = parseSelect(sql);
        stmt.bind(params == null ? List.of() : java.util.Arrays.asList(params));
        return stmt.evaluate(rows);
    }

    /**
     * 解析 DML 为执行计划（不执行），由引擎对行引用应用变更。
     *
     * @param sql DML 语句
     * @return 计划
     */
    public DmlPlan parseDml(String sql) {
        TokenStream ts = new TokenStream(sql);
        switch (ts.peek().toUpperCase(Locale.ROOT)) {
            case "INSERT":
                return parseInsert(ts);
            case "UPDATE":
                return parseUpdate(ts);
            case "DELETE":
                return parseDelete(ts);
            default:
                throw new IllegalArgumentException("不支持的 SQL 类型: " + ts.peek());
        }
    }

    /**
     * 解析语句的目标表名（SELECT 与 DML 都支持）。
     *
     * <p>供没有 JDBC 执行器、但有自己的存储通道的引擎定位数据文件：它们需要
     * 表名才能读出整表行引用，再交给 {@link #executeQuery} / {@link #executeDml}。
     * DML 计划类型是包级私有的，跨包只能通过本入口取表名，避免把内部结构暴露出去。</p>
     *
     * @param sql SELECT 或 DML 语句
     * @return 表名
     */
    public String targetTable(String sql) {
        TokenStream ts = new TokenStream(sql);
        String head = ts.peek().toUpperCase(Locale.ROOT);
        if ("SELECT".equals(head)) {
            return parseSelect(sql).table;
        }
        return parseDml(sql).table();
    }

    /**
     * 解析并执行 DML：把变更直接应用到调用方给出的行引用列表。
     *
     * <p>供没有 JDBC 执行器、但有自己的存储通道的引擎使用（如 Parquet 文件引擎）——
     * 它们拿到行引用后自行落盘，解析与求值仍复用本类，避免另写一套 SQL 语义。</p>
     *
     * @param sql    DML 语句
     * @param rows   目标表的行引用（就地变更）
     * @param params 绑定参数
     * @return 影响行数
     */
    public int executeDml(String sql, List<Object> rows, Object... params) {
        java.util.Objects.requireNonNull(rows, "rows 不能为空");
        return MemorySqlAst.executeDml(parseDml(sql),
                params == null ? List.of() : java.util.Arrays.asList(params),
                () -> rows);
    }

    /**
     * 解析 选择 文本为语句树。
     *
     * @param sql 选择 语句
     * @return 语句对象
     */
    public SelectStmt parseSelect(String sql) {
        TokenStream ts = new TokenStream(sql);
        expectKeyword(ts, "SELECT");
        SelectStmt stmt = new SelectStmt();
        if (matchKeyword(ts, "DISTINCT")) {
            stmt.distinct = true;
        }
        selectColumnList(ts, stmt);       // 填充 selectColumns/selectAll/聚合
        expectKeyword(ts, "FROM");
        stmt.table = consumeIdentifier(ts);
        if (matchKeyword(ts, "WHERE")) {
            stmt.where = parseOr(ts);
        }
        if (matchKeyword(ts, "ORDER")) {
            expectKeyword(ts, "BY");
            do {
                String col = consumeIdentifier(ts);
                boolean desc = matchKeyword(ts, "DESC");
                if (!desc) {
                    matchKeyword(ts, "ASC");
                }
                stmt.orderBys.add(new OrderItem(col, desc));
            } while (match(ts, ","));
        }
        if (matchKeyword(ts, "LIMIT")) {
            if (match(ts, "?")) {
                stmt.limitParam = true;
            } else {
                stmt.limit = consumeNonNegativeInt(ts, "LIMIT");
            }
            if (matchKeyword(ts, "OFFSET")) {
                if (match(ts, "?")) {
                    stmt.offsetParam = true;
                } else {
                    stmt.offset = consumeNonNegativeInt(ts, "OFFSET");
                }
            }
        }
        expectEnd(ts);
        return stmt;
    }

    /**
     * 投影、聚合解析：{@code *} / 列清单 / DISTINCT / 单聚合。
     *
     * @param ts   词法流
     * @param stmt 填充目标
     */
    private static void selectColumnList(TokenStream ts, SelectStmt stmt) {
        // Engine 接口的 queryValue 明确以 SELECT max(id) 为适用场景，
        // 内存/文件引擎必须支持，否则能力声明与该文档冲突。
        String aggregate = peekAggregate(ts);
        if (aggregate != null) {
            matchKeyword(ts, aggregate);
            consume(ts, "(");
            if (match(ts, "*")) {
                if (!"COUNT".equals(aggregate)) {
                    throw new IllegalArgumentException(aggregate + " 不接受 * 参数，请写成 " + aggregate + "(列名)");
                }
                stmt.countStar = true;
            } else {
                stmt.aggFunc = aggregate;
                stmt.aggColumn = consumeIdentifier(ts);
            }
            consume(ts, ")");
            String alias = parseOptionalAsAlias(ts);
            if (stmt.countStar) {
                stmt.countAlias = alias;
            } else {
                stmt.aggAlias = alias;
            }
        } else if (match(ts, "*")) {
            stmt.selectAll = true;
        } else {
            do {
                stmt.selectColumns.add(consumeIdentifier(ts));
                stmt.selectAliases.add(parseOptionalAsAlias(ts));
            } while (match(ts, ","));
        }
    }

    /**
     * 期望语句已到末尾：尾随未识别内容必须拒绝（静默忽略会悄悄漏语义）。
     *
     * @param ts 词法流
     * @throws IllegalArgumentException 还有未消费令牌时抛出
     */
    private static void expectEnd(TokenStream ts) {
        if (!ts.eof()) {
            throw new IllegalArgumentException("无法解析的 SQL 尾部: " + ts.peek());
        }
    }

    /**
     * 读取非负整数（LIMIT / OFFSET 专用）：负数在标准 SQL 里非法，
     * 若放行会被 evaluate 截断逻辑误算成全表。
     *
     * @param ts     词法流
     * @param clause 条款名（用于报错）
     * @return 非负整数
     */
    private static int consumeNonNegativeInt(TokenStream ts, String clause) {
        int value = consumeInt(ts);
        if (value < 0) {
            throw new IllegalArgumentException(clause + " 不能为负数: " + value);
        }
        return value;
    }

    /* ==================== 表达式树：优先级递归下降 ==================== */

    /**
     * 解析 或 层级表达式（最低优先级）。
     *
     * @param ts 词法流
     * @return 表达式树节点
     */
    private Node parseOr(TokenStream ts) {
        Node left = parseAnd(ts);
        while (matchKeyword(ts, "OR")) {
            left = new BinaryNode("OR", left, parseAnd(ts));
        }
        return left;
    }

    /**
     * 解析 和 层级表达式（中优先级）。
     *
     * @param ts 词法流
     * @return 表达式树节点
     */
    private Node parseAnd(TokenStream ts) {
        Node left = parseSimple(ts);
        while (matchKeyword(ts, "AND")) {
            left = new BinaryNode("AND", left, parseSimple(ts));
        }
        return left;
    }

    /**
     * 解析单个谓词：括号分组 / NOT / 是否 空 / BETWEEN / 入 / LIKE / 比较运算。
     *
     * @param ts 词法流
     * @return 谓词节点
     */
    private Node parseSimple(TokenStream ts) {
        if (match(ts, "(")) {
            Node inner = parseOr(ts);
            consume(ts, ")");
            return inner;
        }
        if (matchKeyword(ts, "NOT")) {
            // 两种 NOT 形态按其后令牌区分：
            // NOT (expr)：标准 SQL 的括号取反，括号已消费则直接取反内层；
            // NOT <列名> ...：列级否定（NOT BETWEEN / NOT IN / NOT LIKE / NOT 比较），
            // 词法流不支持回退，故先窥探下一令牌是 '(' 才走括号分支。
            if ("(".equals(ts.peek())) {
                ts.next();
                Node inner = parseOr(ts);
                consume(ts, ")");
                return new NotNode(inner);
            }
            ColumnNode notCol = new ColumnNode(consumeIdentifier(ts));
            return new NotNode(parseColumnPredicate(ts, notCol));
        }
        ColumnNode col = new ColumnNode(consumeIdentifier(ts));
        return parseColumnPredicate(ts, col);
    }

    /**
     * 解析单个列谓词：IS [NOT] NULL / [NOT] BETWEEN / [NOT] IN / [NOT] LIKE / 比较运算。
     *
     * @param ts  词法流
     * @param col 列节点
     * @return 谓词节点
     */
    private Node parseColumnPredicate(TokenStream ts, ColumnNode col) {
        Node result;
        if (matchKeyword(ts, "IS")) {
            boolean notNull = matchKeyword(ts, "NOT");
            expectKeyword(ts, "NULL");
            result = new IsNullNode(col, notNull);
        } else if (matchKeyword(ts, "BETWEEN")) {
            Object lo = consumeValueOrParam(ts);
            expectKeyword(ts, "AND");
            Object hi = consumeValueOrParam(ts);
            result = new BetweenNode(col, lo, hi);
        } else if (matchKeyword(ts, "NOT")) {
            result = parseNotPredicate(ts, col);
        } else if (matchKeyword(ts, "IN")) {
            consume(ts, "(");
            List<Object> values = Wraps.list();
            do {
                values.add(consumeValueOrParam(ts));
            } while (match(ts, ","));
            consume(ts, ")");
            result = new InNode(col, values);
        } else if (matchKeyword(ts, "LIKE")) {
            result = new LikeNode(col, consumeValueOrParam(ts));
        } else {
            String op = consumeOperator(ts);
            Object rhs = consumeValueOrParam(ts);
            result = new BinaryNode(op, col, new LiteralNode(rhs));
        }
        return result;
    }

    /**
     * 解析 {@code 列 NOT IN / NOT LIKE / NOT BETWEEN}（标准 SQL 的否定谓词形态）。
     *
     * <p>此时前面已消费列名与第一个 NOT；取反在求值层实现（{@link NotNode}），
     * NULL 行的取反语义与正向谓词一致：正向为 unknown（不命中）时，标准 SQL 中
     * {@code NOT (unknown)} 仍为 unknown，因此 NULL 行不会被否定谓词命中。</p>
     *
     * @param ts  词法流
     * @param col 列节点
     * @return 取反后的谓词
     */
    private Node parseNotPredicate(TokenStream ts, ColumnNode col) {
        if (matchKeyword(ts, "IN")) {
            consume(ts, "(");
            List<Object> values = Wraps.list();
            if (!match(ts, ")")) {
                do {
                    values.add(consumeValueOrParam(ts));
                } while (match(ts, ","));
                consume(ts, ")");
            }
            return new NotNode(new InNode(col, values));
        }
        if (matchKeyword(ts, "LIKE")) {
            return new NotNode(new LikeNode(col, consumeValueOrParam(ts)));
        }
        if (matchKeyword(ts, "BETWEEN")) {
            Object lo = consumeValueOrParam(ts);
            expectKeyword(ts, "AND");
            Object hi = consumeValueOrParam(ts);
            return new NotNode(new BetweenNode(col, lo, hi));
        }
        throw new IllegalArgumentException("不支持的 NOT 谓词，后接: " + (ts.eof() ? "<EOF>" : ts.peek()));
    }

    /* ==================== DML ==================== */

    /**
     * 解析 插入 语句为计划。
     *
     * @param ts 词法流
     * @return 插入计划
     */
    private DmlPlan parseInsert(TokenStream ts) {
        expectKeyword(ts, "INSERT");
        expectKeyword(ts, "INTO");
        InsertPlan plan = new InsertPlan();
        plan.table = consumeIdentifier(ts);
        if (match(ts, "(")) {
            do {
                plan.columns.add(consumeIdentifier(ts));
            } while (match(ts, ","));
            consume(ts, ")");
        }
        expectKeyword(ts, "VALUES");
        do {
            consume(ts, "(");
            List<Object> row = Wraps.list();
            do {
                row.add(consumeValueOrParam(ts));
            } while (match(ts, ","));
            consume(ts, ")");
            plan.rows.add(row);
        } while (match(ts, ","));
        return plan;
    }

    /**
     * 解析 更新 语句为计划。
     *
     * @param ts 词法流
     * @return 更新计划
     */
    private DmlPlan parseUpdate(TokenStream ts) {
        expectKeyword(ts, "UPDATE");
        UpdatePlan plan = new UpdatePlan();
        plan.table = consumeIdentifier(ts);
        expectKeyword(ts, "SET");
        do {
            String col = consumeIdentifier(ts);
            consume(ts, "=");
            plan.sets.put(col, consumeValueOrParam(ts));
        } while (match(ts, ","));
        if (matchKeyword(ts, "WHERE")) {
            plan.where = parseOr(ts);
        }
        return plan;
    }

    /**
     * 解析 删除 语句为计划。
     *
     * @param ts 词法流
     * @return 删除计划
     */
    private DmlPlan parseDelete(TokenStream ts) {
        expectKeyword(ts, "DELETE");
        expectKeyword(ts, "FROM");
        DeletePlan plan = new DeletePlan();
        plan.table = consumeIdentifier(ts);
        if (matchKeyword(ts, "WHERE")) {
            plan.where = parseOr(ts);
        }
        return plan;
    }

    /* ==================== 词法辅助 ==================== */

    /**
     * 断言下一个 令牌 为指定关键字，否则抛出解析异常。
     *
     * @param ts 词法流
     * @param kw 期望关键字
     */
    private static void expectKeyword(TokenStream ts, String kw) {
        if (!matchKeyword(ts, kw)) {
            throw new IllegalArgumentException("期望 " + kw + " 但得到: "
                    + (ts.eof() ? "<EOF>" : ts.peek()));
        }
    }

    /**
     * 若词法流当前位置是受支持的聚合函数名则返回其大写名（不消费），否则返回 null。
     *
     * <p>独立于 {@link #matchKeyword} 是因为需要在「决定走聚合分支还是普通列分支」时
     * 先窥视再决定是否消费。</p>
     *
     * @param ts 词法流
     * @return 聚合函数名（大写）或 null
     */
    private static String peekAggregate(TokenStream ts) {
        if (ts.eof()) {
            return null;
        }
        String head = ts.peek().toUpperCase(Locale.ROOT);
        return AGGREGATES.contains(head) ? head : null;
    }

    /**
     * 尝试匹配关键字，命中则消费。
     *
     * @param ts 词法流
     * @param kw 关键字（忽略大小写）
     * @return 是否命中
     */
    private static boolean matchKeyword(TokenStream ts, String kw) {
        if (!ts.eof() && ts.peek().equalsIgnoreCase(kw)) {
            ts.next();
            return true;
        }
        return false;
    }

    /**
     * 尝试匹配符号，命中则消费。
     *
     * @param ts     词法流
     * @param symbol 符号字面量
     * @return 是否命中
     */
    private static boolean match(TokenStream ts, String symbol) {
        if (!ts.eof() && ts.peek().equals(symbol)) {
            ts.next();
            return true;
        }
        return false;
    }

    /**
     * 强制消费指定符号，未命中抛出解析异常。
     *
     * @param ts     词法流
     * @param symbol 期望符号
     */
    private static void consume(TokenStream ts, String symbol) {
        if (!match(ts, symbol)) {
            throw new IllegalArgumentException("期望 " + symbol + " 但得到: "
                    + (ts.eof() ? "<EOF>" : ts.peek()));
        }
    }

    /**
     * 消费一个合法标识符（表名/列名）。
     *
     * @param ts 词法流
     * @return 标识符
     */
    private static String consumeIdentifier(TokenStream ts) {
        if (ts.eof()) {
            throw new IllegalArgumentException("意外的语句结尾");
        }
        String t = ts.next();
        if (!Character.isJavaIdentifierStart(t.charAt(0))) {
            throw new IllegalArgumentException("期望标识符但得到: " + t);
        }
        return t;
    }

    /**
     * 解析可选的 {@code AS 别名}；未声明别名时返回 {@code null}。
     *
     * @param ts 词法流
     * @return 别名，或 {@code null}
     */
    private static String parseOptionalAsAlias(TokenStream ts) {
        if (!matchKeyword(ts, "AS")) {
            return null;
        }
        return consumeIdentifier(ts);
    }

    /**
     * 消费一个整数字面量（限制/偏移量）。
     *
     * @param ts 词法流
     * @return 整数值
     */
    private static int consumeInt(TokenStream ts) {
        String t = ts.next();
        try {
            return Integer.parseInt(t);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("期望数字但得到: " + t);
        }
    }

    /**
     * 消费一个比较运算符。
     *
     * @param ts 词法流
     * @return 运算符字面量
     */
    private static String consumeOperator(TokenStream ts) {
        String t = ts.next();
        switch (t) {
            case "=":
            case "!=":
            case "<>":
            case "<":
            case "<=":
            case ">":
            case ">=":
                return t;
            default:
                throw new IllegalArgumentException("不支持的运算符: " + t);
        }
    }

    /**
     * 消费一个值：? 占位 / '字符串' / 空 / 数值 / 裸标识符。
     *
     * @param ts 词法流
     * @return 值对象或 参数记号笔 占位
     */
    private Object consumeValueOrParam(TokenStream ts) {
        if (match(ts, "?")) {
            return new ParamMarker();
        }
        String t = ts.next();
        if (t.startsWith("'")) {
            return t.substring(1, t.length() - 1);
        }
        try {
            return Integer.parseInt(t);
        } catch (NumberFormatException e) {
            // 非整数继续尝试其他类型
        }
        try {
            return Long.parseLong(t);
        } catch (NumberFormatException e) {
            // 非长整型继续尝试浮点
        }
        try {
            return Double.parseDouble(t);
        } catch (NumberFormatException e) {
            return t;
        }
    }
}
