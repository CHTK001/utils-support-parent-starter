package com.chua.datasource.support.engine;
import com.chua.common.support.collection.wrap.Wraps;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import com.chua.datasource.support.engine.MemorySqlLex.RowAccessor;

/**
 * SQL AST 节点与执行计划定义。
 * <p>表达式以二叉树组织：逻辑节点（AND/OR/NOT）为分支，
 * 比较节点（=/LIKE/入/BETWEEN 等）为叶子谓词，求值自顶向下递归。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
final class MemorySqlAst {

    /**
     * 内存sqlast。
     */
    private MemorySqlAst() {
    }

    /* ==================== 表达式节点 ==================== */

    /**
     * 表达式基类
    */
    abstract static class Node {

        /**
         * 对行求值。
         *
         * @param row 行对象（映射 或 Bean）
         * @param p   参数游标
         * @return 布真结果
         */
        abstract boolean eval(Object row, ParamProvider p);
    }

    /**
     * 二元逻辑/比较节点
    */
    static final class BinaryNode extends Node {
        private final String op;
        private final Node left;
        private final Node right;

        /**
         * 构造二元节点。
         * @param left 左子树
         * @param op 运算符（和/或/= /!=/<>/</<=/>/>=）
         * @param right 右子树
         * @return 返回值
        */
        BinaryNode(String op, Node left, Node right) {
            this.op = op.toUpperCase(Locale.ROOT);
            this.left = left;
            this.right = right;
        }

        @Override
        boolean eval(Object row, ParamProvider p) {
            switch (op) {
                case "AND":
                    return left.eval(row, p) && right.eval(row, p);
                case "OR":
                    return left.eval(row, p) || right.eval(row, p);
                default:
                    Object l = value(left, row, p);
                    Object r = value(right, row, p);
                    if (l == null || r == null) {
                        return false;
                    }
                    int cmp = compare(l, r);
                    switch (op) {
                        case "=":
                            return cmp == 0;
                        case "!=":
                        case "<>":
                            return cmp != 0;
                        case "<":
                            return cmp < 0;
                        case "<=":
                            return cmp <= 0;
                        case ">":
                            return cmp > 0;
                        case ">=":
                            return cmp >= 0;
                        default:
                            throw new IllegalArgumentException("未知运算符: " + op);
                    }
            }
        }
    }

    /**
     * NOT 节点
    */
    static final class NotNode extends Node {
        private final Node child;

        /**
         * 构造取反节点。
         * @param child 子谓词
         * @return 返回值
        */
        NotNode(Node child) {
            this.child = child;
        }

        @Override
        boolean eval(Object row, ParamProvider p) {
            // 标准三值逻辑：NOT(unknown)=unknown。
            // 子谓词对 NULL 返回 false（unknown 的近似表达），不能简单取反成 true，
            // 否则 age IS NULL 的行会被 NOT age > 18 误选进来。
            // 判断按两个入口分别做：比较类看左右操作数，BETWEEN/IN/LIKE 看列值与界/模式。
            if (isUnknown(child, row)) {
                return false;
            }
            return !child.eval(row, p);
        }

        private static boolean isUnknown(Node node, Object row) {
            if (node instanceof BinaryNode b) {
                return value(b.left, row, null) == null || value(b.right, row, null) == null;
            }
            if (node instanceof BetweenNode b) {
                return RowAccessor.value(row, b.col.name()) == null
                        || LiteralNode.unwrap(b.lo, null) == null
                        || LiteralNode.unwrap(b.hi, null) == null;
            }
            if (node instanceof InNode n) {
                if (RowAccessor.value(row, n.col.name()) == null) {
                    return true;
                }
                for (Object candidate : n.values) {
                    if (LiteralNode.unwrap(candidate, null) == null) {
                        return true;
                    }
                }
                return false;
            }
            if (node instanceof LikeNode l) {
                return RowAccessor.value(row, l.col.name()) == null
                        || LiteralNode.unwrap(l.pattern, null) == null;
            }
            if (node instanceof NotNode n) {
                return isUnknown(n.child, row);
            }
            return false;
        }
    }

    /**
     * 列引用
    */
    static final class ColumnNode extends Node {
        private final String name;

        /**
         * 构造列引用。
         * @param name 列名
         * @return 返回值
        */
        ColumnNode(String name) {
            this.name = name;
        }

        /**
         * 获取列名。
         *
         * @return 列名
         */
        String name() {
            return name;
        }

        @Override
        boolean eval(Object row, ParamProvider p) {
            throw new UnsupportedOperationException("列不能单独作为谓词");
        }
    }

    /**
     * 字面量
    */
    static final class LiteralNode extends Node {
        private final Object value;

        /**
         * 构造字面量节点。
         * @param value 字面值或 参数记号笔 占位
         * @return 返回值
        */
        LiteralNode(Object value) {
            this.value = value;
        }

        @Override
        boolean eval(Object row, ParamProvider p) {
            return Boolean.TRUE.equals(value);
        }

        /**
         * 获取内部原始值。
         *
         * @return 原始值（可能为 参数记号笔）
         */
        Object value() {
            return value;
        }

        /**
         * 解析字面量或参数占位为实际值。
         *
         * @param v 待解析对象（字面量节点 / 参数记号笔 / 原始值）
         * @param p 参数游标，空 时占位返回 空
         * @return 解析后的值
         */
    static Object unwrap(Object v, ParamProvider p) {
            if (v instanceof ParamMarker) {
                return p == null ? null : p.next();
            }
            if (v instanceof LiteralNode) {
                return unwrap(((LiteralNode) v).value, p);
            }
            return v;
        }
    }

    /**
     * 是否 [NOT] 空
    */
    static final class IsNullNode extends Node {
        private final ColumnNode col;
        private final boolean notNull;

        /**
         * 构造空值判断节点。
         * @param col 目标列
         * @param notNull true 表示 是否 NOT 空
         * @return 返回值
        */
        IsNullNode(ColumnNode col, boolean notNull) {
            this.col = col;
            this.notNull = notNull;
        }

        @Override
        boolean eval(Object row, ParamProvider p) {
            boolean isNull = RowAccessor.value(row, col.name()) == null;
            return notNull ? !isNull : isNull;
        }
    }

    /**
     * BETWEEN a 和 b（闭区间）
    */
    static final class BetweenNode extends Node {
        private final ColumnNode col;
        private final Object lo;
        private final Object hi;

        /**
         * 构造闭区间判断节点。
         * @param col 目标列
         * @param hi 上界（可为占位）
         * @param lo 下界（可为占位）
         * @return 返回值
        */
        BetweenNode(ColumnNode col, Object lo, Object hi) {
            this.col = col;
            this.lo = lo;
            this.hi = hi;
        }

        @Override
        boolean eval(Object row, ParamProvider p) {
            Object v = RowAccessor.value(row, col.name());
            if (v == null) {
                return false;
            }
            return compare(v, LiteralNode.unwrap(lo, p)) >= 0
                    && compare(v, LiteralNode.unwrap(hi, p)) <= 0;
        }
    }

    /**
     * 入 列表
    */
    static final class InNode extends Node {
        private final ColumnNode col;
        private final List<Object> values;

        /**
         * 构造 入 列表节点。
         * @param col 目标列
         * @param values 候选值集合（元素可为占位）
         * @return 返回值
        */
        InNode(ColumnNode col, List<Object> values) {
            this.col = col;
            this.values = values;
        }

        @Override
        boolean eval(Object row, ParamProvider p) {
            Object v = RowAccessor.value(row, col.name());
            if (v == null) {
                return false;
            }
            for (Object candidate : values) {
                Object resolved = LiteralNode.unwrap(candidate, p);
                if (compare(v, resolved) == 0) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * LIKE，仅支持 % 通配（前缀 / 后缀 / 包含）
    */
    static final class LikeNode extends Node {
        private final ColumnNode col;
        private final Object pattern;

        /**
         * 构造 LIKE 节点。
         * @param col 目标列
         * @param pattern 模式串，仅支持 % 通配（前缀/后缀/包含），可为 参数记号笔
         * @return 返回值
        */
        LikeNode(ColumnNode col, Object pattern) {
            this.col = col;
            this.pattern = pattern;
        }

        @Override
        boolean eval(Object row, ParamProvider p) {
            Object v = RowAccessor.value(row, col.name());
            if (v == null) {
                return false;
            }
            return MemorySqlLex.like(String.valueOf(v), String.valueOf(
                    LiteralNode.unwrap(pattern, p)));
        }
    }

    /* ==================== SELECT 语句 ==================== */

    /**
     * 订单 BY 项
    */
    static final class OrderItem {

        /**
         * 排序列名
        */
        final String column;

        /**
         * 是否降序
        */
        final boolean desc;

        /**
         * 构造排序项。
         * @param column 列名
         * @param desc 是否降序
         * @return 返回值
        */
        OrderItem(String column, boolean desc) {
            this.column = column;
            this.desc = desc;
        }
    }

    /**
     * 参数占位标记
    */
    static final class ParamMarker {
    }

    /**
     * 参数绑定提供器
    */
    interface ParamProvider {

        /**
         * 消费下一个绑定参数。
         *
         * @return 参数值，耗尽返回 空
         */
        Object next();
    }

    /**
     * 选择 语句：从 表行引用 + WHERE 树 + 投影/排序/截断
    */
    static final class SelectStmt {

        /**
         * 是否为 数量(*) 聚合
        */
        boolean countStar;

        /**
         * 是否 SELECT DISTINCT（投影后按行去重）
         */
        boolean distinct;

        /**
         * 是否 选择 全部
        */
        boolean selectAll;

        /**
         * 投影列清单
        */
        final List<String> selectColumns = Wraps.list();

        /**
         * 标量聚合函数名（MAX/MIN/SUM/AVG/COUNT），null 表示非聚合投影
         */
        String aggFunc;

        /**
         * 标量聚合的列名，仅 {@link #aggFunc} 非 null 时有效
         */
        String aggColumn;

        /**
         * 聚合结果的输出别名（{@code AS alias}），为空时沿用默认键
         */
        String aggAlias;

        /**
         * {@code COUNT(*)} 的输出别名（{@code AS alias}），为空时使用 {@code cnt}
         */
        String countAlias;

        /**
         * 与 {@link #selectColumns} 一一对应的输出别名，未声明别名的位置为 null
         */
        final List<String> selectAliases = Wraps.list();

        /**
         * 从 表名
        */
        String table;

        /**
         * WHERE 表达式树根节点，空 表示无条件
        */
        Node where;

        /**
         * 排序项列表
        */
        final List<OrderItem> orderBys = Wraps.list();

        /**
         * 返回上限，默认整型最大值表示不限
        */
        int limit = Integer.MAX_VALUE;

        /**
         * 偏移量，默认 0
        */
        int offset;

        /**
         * LIMIT 是否为 ? 占位（绑定值为非负整数）
         */
        boolean limitParam;

        /**
         * OFFSET 是否为 ? 占位
         */
        boolean offsetParam;

        /**
         * 绑定后的参数列表
        */
        private List<Object> boundParams;

        /**
         * 绑定 ? 参数列表。
         *
         * @param params 参数值集合，空 视为空集
         */
        void bind(List<Object> params) {
            this.boundParams = params == null ? List.of() : params;
            if (limitParam) {
                limit = resolvePagingParam("LIMIT", whereParamCount());
            }
            if (offsetParam) {
                // OFFSET 在 LIMIT ? 之后：索引 = where 占位数 + (limit 是否占位 ? 1 : 0)
                offset = resolvePagingParam("OFFSET", whereParamCount() + (limitParam ? 1 : 0));
            }
        }

        /**
         * 按占位顺序从绑定参数中取 LIMIT/OFFSET 的非负整数值。
         *
         * @param clause 条款名（LIMIT / OFFSET）
         * @param index  在参数列表中的下标
         * @return 非负整数
         * @throws IllegalArgumentException 参数缺失、为 null、非整数或负数时抛出
         */
        private int resolvePagingParam(String clause, int index) {
            Object value = index < boundParams.size() ? boundParams.get(index) : null;
            if (value == null) {
                throw new IllegalArgumentException(clause + " 参数缺失（占位下标 " + index
                        + "，参数个数=" + boundParams.size() + "）");
            }
            Integer parsed = parsePagingInt(clause, value);
            if (parsed == null || parsed < 0) {
                throw new IllegalArgumentException(clause + " 参数必须是非负整数，实际: " + value);
            }
            return parsed;
        }

        private static Integer parsePagingInt(String clause, Object value) {
            if (value instanceof Number n) {
                double d = n.doubleValue();
                if (d != Math.rint(d) || d < 0 || d > Integer.MAX_VALUE) {
                    return null;
                }
                return (int) d;
            }
            if (value instanceof String s) {
                try {
                    return Integer.valueOf(s.trim());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException(clause + " 参数必须是整数，实际: " + value, e);
                }
            }
            throw new IllegalArgumentException(clause + " 参数必须是整数，实际类型: " + value.getClass().getSimpleName());
        }

        /**
         * 统计 WHERE 树中占位符个数。
         *
         * <p>参数绑定顺序为 SQL 文本顺序：SELECT ... WHERE ? ... LIMIT ? OFFSET ?，
         * LIMIT/OFFSET 在 WHERE 之后，所以下标要加上 WHERE 的占位数。</p>
         *
         * @return 占位数
         */
        private int whereParamCount() {
            if (where == null) {
                return 0;
            }
            return countParams(where);
        }

        private static int countParams(Node node) {
            if (node == null) {
                return 0;
            }
            if (node instanceof BinaryNode b) {
                return countParams(b.left) + countParams(b.right);
            }
            if (node instanceof NotNode n) {
                return countParams(n.child);
            }
            if (node instanceof BetweenNode b) {
                return countOne(b.lo) + countOne(b.hi);
            }
            if (node instanceof InNode n) {
                int total = 0;
                for (Object v : n.values) {
                    total += countOne(v);
                }
                return total;
            }
            if (node instanceof LikeNode l) {
                return countOne(l.pattern);
            }
            if (node instanceof LiteralNode l) {
                return countOne(l.value());
            }
            return 0;
        }

        private static int countOne(Object value) {
            return value instanceof ParamMarker ? 1 : 0;
        }

        /**
         * 创建独立的按序参数游标（每行求值需新建以保证绑定值一致）。
         *
         * @return 游标提供器
         */
        ParamProvider provider() {
            return new ParamProvider() {
                private int idx;

                @Override
                public Object next() {
                    return idx < boundParams.size() ? boundParams.get(idx++) : null;
                }
            };
        }

        /**
         * 在行引用列表上执行管道。
         *
         * @param rows 行引用
         * @return 结果行
         */
        public List<Map<String, Object>> evaluate(List<?> rows) {
            List<?> filtered = rows;
            if (where != null) {
                List<Object> out = Wraps.list();
                for (Object r : rows) {
                    /* 参数绑定值不随行变化：每行求值需重置参数游标 */
                    if (where.eval(r, provider())) {
                        out.add(r);
                    }
                }
                filtered = out;
            }
            if (!orderBys.isEmpty()) {
                Comparator<Object> cmp = buildComparator();
                List<Object> sorted = Wraps.list(filtered);
                sorted.sort(cmp);
                filtered = sorted;
            }
            if (countStar) {
                Map<String, Object> m = Wraps.linkedMap();
                m.put(countAlias == null || countAlias.isBlank() ? "cnt" : countAlias, filtered.size());
                return List.of(m);
            }
            if (aggFunc != null) {
                return List.of(aggregate(filtered));
            }
            List<Map<String, Object>> projected = Wraps.list();
            int fromIdx = Math.min(offset, filtered.size());
            int toIdx = Math.min(offset + limit, filtered.size());
            for (Object r : filtered.subList(fromIdx, toIdx)) {
                projected.add(project(r));
            }
            if (distinct) {
                return distinctRows(projected);
            }
            return projected;
        }

        /**
         * DISTINCT 去重（保持首次出现顺序，值按等于语义：数值走 {@link MemorySqlAst#compare}，
         * 其余按 {@code equals}。标准 SQL 中 NULL 互为同值，只保留一份）。
         *
         * @param rows 投影结果
         * @return 去重后的行
         */
        private static List<Map<String, Object>> distinctRows(List<Map<String, Object>> rows) {
            List<Map<String, Object>> out = Wraps.list();
            for (Map<String, Object> row : rows) {
                boolean seen = false;
                for (Map<String, Object> kept : out) {
                    if (rowsEqual(kept, row)) {
                        seen = true;
                        break;
                    }
                }
                if (!seen) {
                    out.add(row);
                }
            }
            return out;
        }

        private static boolean rowsEqual(Map<String, Object> a, Map<String, Object> b) {
            if (a.size() != b.size()) {
                return false;
            }
            for (Map.Entry<String, Object> e : a.entrySet()) {
                Object av = e.getValue();
                Object bv = b.get(e.getKey());
                if (av == null || bv == null) {
                    if (av != bv) {
                        return false;
                    }
                    continue;
                }
                if (compare(av, bv) != 0) {
                    return false;
                }
            }
            return true;
        }

        /**
         * 对过滤后的行集合求标量聚合，返回单行结果。
         *
         * <p>COUNT 统计该列非空值个数；MAX/MIN/SUM/AVG 忽略空值。
         * 无行时 COUNT 返回 0，其余返回 null（与 SQL 语义一致）。
         * 键取聚合列名，调用方（如 {@code queryValue}）取首行首列即可。</p>
         *
         * @param rows 过滤后的行引用
         * @return 单行结果映射
         */
        private Map<String, Object> aggregate(List<?> rows) {
            List<Object> values = Wraps.list();
            for (Object r : rows) {
                Object v = RowAccessor.value(r, aggColumn);
                if (v != null) {
                    values.add(v);
                }
            }
            Object result;
            switch (aggFunc) {
                case "COUNT" -> result = (long) values.size();
                case "MAX" -> result = extremum(values, true);
                case "MIN" -> result = extremum(values, false);
                case "SUM" -> result = values.isEmpty() ? null : values.stream().mapToDouble(SelectStmt::asDouble)
                        .sum();
                case "AVG" -> result = values.isEmpty() ? null
                        : values.stream().mapToDouble(SelectStmt::asDouble).average().orElse(0d);
                default -> throw new IllegalStateException("不支持的聚合函数: " + aggFunc);
            }
            Map<String, Object> out = Wraps.linkedMap();
            out.put(aggAlias == null || aggAlias.isBlank() ? aggColumn : aggAlias, result);
            return out;
        }

        /**
         * 取聚合极值：MAX / MIN 共用。
         *
         * <p>全列都是数值（含数字字符串，如 CSV 载入的 {@code "30"}）时按数值比较并返回
         * {@link Number} —— SQL 语义里 {@code max(int_col)} 是数值，不是字符串；
         * 只要有一行不是数值，就退回原值 + 字符串比较，保证 {@code max(name)} 这类文本列仍可用。</p>
         *
         * @param values 非空取值列表
         * @param max    true 取最大，false 取最小
         * @return 极值；空列表返回 null
         */
        private static Object extremum(List<Object> values, boolean max) {
            if (values.isEmpty()) {
                return null;
            }
            boolean allNumeric = true;
            for (Object v : values) {
                if (MemorySqlAst.toNumberOrNull(v) == null) {
                    allNumeric = false;
                    break;
                }
            }
            Object best = values.get(0);
            for (int i = 1; i < values.size(); i++) {
                Object candidate = values.get(i);
                int c = MemorySqlAst.compare(best, candidate);
                if (max ? c < 0 : c > 0) {
                    best = candidate;
                }
            }
            if (!allNumeric) {
                return best;
            }
            double n = MemorySqlAst.toNumberOrNull(best);
            if (n == Math.floor(n) && Math.abs(n) < 9.007199254740992E15) {
                return (long) n;
            }
            return n;
        }

        /**
         * 将聚合取值转为 double，供 SUM/AVG 使用。
         *
         * @param v 取值（非空）
         * @return double 值
         * @throws IllegalArgumentException 取值无法解析为数值时抛出
         */
        private static double asDouble(Object v) {
            if (v instanceof Number n) {
                return n.doubleValue();
            }
            try {
                return Double.parseDouble(String.valueOf(v).trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("SUM/AVG 需要数值列，实际值: " + v, e);
            }
        }

        /**
         * 依据 订单bys 构建多列比较器（空 值排最前）。
         *
         * @return 行比较器
         */
        private Comparator<Object> buildComparator() {
            return (a, b) -> {
                for (OrderItem ob : orderBys) {
                    Object va = RowAccessor.value(a, ob.column);
                    Object vb = RowAccessor.value(b, ob.column);
                    int c;
                    if (va == null && vb == null) {
                        c = 0;
                    } else if (va == null) {
                        c = -1;
                    } else if (vb == null) {
                        c = 1;
                    } else {
                        c = compare(va, vb);
                    }
                    if (c != 0) {
                        return ob.desc ? -c : c;
                    }
                }
                return 0;
            };
        }

        /**
         * 对单行执行列投影。
         *
         * @param row 行对象
         * @return 投影后的有序映射
         */
        private Map<String, Object> project(Object row) {
            Map<String, Object> out = Wraps.linkedMap();
            if (selectAll) {
                for (Map.Entry<String, Object> e : RowAccessor.allColumns(row).entrySet()) {
                    out.put(e.getKey(), e.getValue());
                }
                return out;
            }
            for (int i = 0; i < selectColumns.size(); i++) {
                String col = selectColumns.get(i);
                String alias = i < selectAliases.size() ? selectAliases.get(i) : null;
                out.put(alias == null || alias.isBlank() ? col : alias, RowAccessor.value(row, col));
            }
            return out;
        }
    }

    /* ==================== DML 计划 ==================== */

    /**
     * DML 基类
    */
    abstract static class DmlPlan {
        String table;
        Node where;

        /**
         * 表名。
         *
         * @return 目标表
         */
        public String table() {
            return table;
        }

        /**
         * 匹配谓词。
         *
         * @return WHERE 树或 空
         */
        public Node where() {
            return where;
        }
    }

    /**
     * 插入 计划
    */
    static final class InsertPlan extends DmlPlan {

        /**
         * 显式列清单，未指定时由首行推断
        */
        final List<String> columns = Wraps.list();

        /**
         * 各待插入行的值集合
        */
        final List<List<Object>> rows = Wraps.list();

        /**
         * 列清单。
         *
         * @return 列名列表
         */
        public List<String> columns() {
            return columns;
        }

        /**
         * 待插入值行。
         *
         * @return 值行集合
         */
        public List<List<Object>> rows() {
            return rows;
        }
    }

    /**
     * 更新 计划
    */
    static final class UpdatePlan extends DmlPlan {

        /**
         * 设置 赋值映射（保持语句顺序）
        */
        final Map<String, Object> sets = Wraps.linkedMap();

        /**
         * 设置 赋值。
         *
         * @return 列到值的映射
         */
        public Map<String, Object> sets() {
            return sets;
        }
    }

    /**
     * 删除 计划
    */
    static final class DeletePlan extends DmlPlan {
    }

    /* ==================== 共享 DML 执行器 ==================== */

    /**
     * DML 统一执行入口：绑定参数后对目标表行引用应用变更。
     *
     * @param plan          解析得到的 DML 计划
     * @param params        ? 绑定参数
     * @param tableResolver 表行引用解析器（惰性调用一次；内存引擎可在此建空表）
     * @return 影响行数
     */
    public static int executeDml(DmlPlan plan, List<Object> params,
                                 java.util.function.Supplier<List<Object>> tableResolver) {
        java.util.Objects.requireNonNull(plan, "plan must not be null");
        List<Object> safeParams = params == null ? List.of() : params;
        /* SET ? 占位计数必须在 bindPlanParams 之前（绑定会替换占位符） */
        int setParamCount = 0;
        if (plan instanceof UpdatePlan upd) {
            for (Object v : upd.sets().values()) {
                if (v instanceof ParamMarker) {
                    setParamCount++;
                }
            }
        }
        bindPlanParams(plan, rowProvider(safeParams));
        List<Object> rows = tableResolver.get();
        if (plan instanceof InsertPlan ins) {
            return applyInsert(ins, rows);
        }
        if (plan instanceof UpdatePlan upd) {
            List<Object> whereParams = setParamCount >= safeParams.size()
                    ? List.of() : safeParams.subList(setParamCount, safeParams.size());
            return applyUpdate(upd, rows, whereParams);
        }
        return applyDelete((DeletePlan) plan, rows, safeParams);
    }

    /**
     * 将解析期收集的 插入 / 更新 设置 参数占位按序绑定。
     *
     * @param plan     DML 计划
     * @param provider 共享参数游标
     */
    public static void bindPlanParams(DmlPlan plan, ParamProvider provider) {
        if (plan instanceof InsertPlan ins) {
            for (List<Object> row : ins.rows()) {
                row.replaceAll(v -> v instanceof ParamMarker ? provider.next() : v);
            }
        } else if (plan instanceof UpdatePlan upd) {
            upd.sets().replaceAll((k, v) -> v instanceof ParamMarker ? provider.next() : v);
        }
    }

    /**
     * 构造独立的按序参数游标（供单行 WHERE 求值使用）。
     *
     * @param params 绑定参数
     * @return 游标提供器
     */
    public static ParamProvider rowProvider(List<Object> params) {
        java.util.concurrent.atomic.AtomicInteger idx = new java.util.concurrent.atomic.AtomicInteger();
        return () -> idx.get() < params.size() ? params.get(idx.getAndIncrement()) : null;
    }

    /**
     * 对行引用列表应用 插入 计划。
     *
     * <p>新行的类型跟随目标表既有行的类型：表里存的是实体对象就实例化同一类型并按列赋值，
     * 存的是映射就继续产出映射。目标表为空时无类型可跟随，产出映射。
     * 若不跟随，{@code store} 写入实体后再用原生 INSERT 追加的行会变成映射，
     * 导致同一张表混有两种行类型，Lambda 条件只匹配得到其中一种、静默漏行。</p>
     *
     * <p>实体类型缺少无参构造时无法实例化，此时显式报错而不是退回映射行：
     * 退回映射同样会造成行类型不一致，且不会留下任何痕迹。</p>
     *
     * @param plan 插入计划
     * @param rows 目标行引用
     * @return 影响行数
     * @throws IllegalStateException 实体行类型缺少无参构造时抛出
     */
    public static int applyInsert(InsertPlan plan, List<Object> rows) {
        Class<?> rowType = rows.isEmpty() ? null : rows.getFirst().getClass();
        boolean asMap = rowType == null || Map.class.isAssignableFrom(rowType);
        if (!asMap && !hasNoArgConstructor(rowType)) {
            throw new IllegalStateException("目标表已存在实体行，但该实体缺少无参构造，"
                    + "无法按实体类型追加新行: " + rowType.getName()
                    + "；请为该实体补充无参构造，或改为向映射行表插入");
        }
        for (List<Object> values : plan.rows()) {
            List<String> cols = !plan.columns().isEmpty() ? plan.columns()
                    : (rows.isEmpty()
                            ? List.of()
                            : Wraps.list(RowAccessor.allColumns(rows.getFirst()).keySet()));
            if (cols.isEmpty()) {
                throw new IllegalStateException("无法推断插入列，请显式指定列清单");
            }
            if (cols.size() != values.size()) {
                throw new IllegalArgumentException(
                        "列数与值数不匹配: " + cols.size() + " vs " + values.size());
            }
            Object row;
            if (asMap) {
                Map<String, Object> rowMap = Wraps.linkedMap();
                for (int i = 0; i < values.size(); i++) {
                    rowMap.put(cols.get(i), values.get(i));
                }
                row = rowMap;
            } else {
                row = com.chua.common.support.reflection.ReflectUtils.instantiate(rowType);
                for (int i = 0; i < values.size(); i++) {
                    MethodCache.setValue(row, cols.get(i), values.get(i));
                }
            }
            rows.add(row);
        }
        return plan.rows().size();
    }

    /**
     * 判断类型是否具备可直接实例化的无参构造。
     *
     * @param type 目标类型
     * @return 存在无参构造返回 true
     */
    private static boolean hasNoArgConstructor(Class<?> type) {
        for (java.lang.reflect.Constructor<?> c : com.chua.common.support.reflection.ReflectUtils
                .findDeclaredConstructors(type)) {
            if (c.getParameterCount() == 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * 对行引用列表应用 更新 计划。
     *
     * @param plan   更新计划
     * @param rows   目标行引用
     * @param params 绑定参数（WHERE 占位逐行重置消费）
     * @return 影响行数
     */
    public static int applyUpdate(UpdatePlan plan, List<Object> rows, List<Object> params) {
        int affected = 0;
        // 按下标就地改写并写回：文件映射存储的 get(i) 返回反序列化副本，
        // 只改字段不写回不会落盘；下标循环也避免迭代中 set 触发 modCount 失败。
        for (int i = 0; i < rows.size(); i++) {
            Object row = rows.get(i);
            /* 每行重置参数游标：绑定值不随行变化 */
            if (plan.where() != null && !plan.where().eval(row, rowProvider(params))) {
                continue;
            }
            boolean touched = false;
            for (Map.Entry<String, Object> e : plan.sets().entrySet()) {
                touched |= RowAccessor.setValue(row, e.getKey(), e.getValue());
            }
            if (touched) {
                rows.set(i, row);
                affected++;
            }
        }
        return affected;
    }

    /**
     * 对行引用列表应用 删除 计划。
     *
     * @param plan   删除计划
     * @param rows   目标行引用
     * @param params 绑定参数
     * @return 影响行数
     */
    public static int applyDelete(DeletePlan plan, List<Object> rows, List<Object> params) {
        int before = rows.size();
        rows.removeIf(row -> plan.where() == null || plan.where().eval(row, rowProvider(params)));
        return before - rows.size();
    }

    /* ==================== 工具 ==================== */

    /**
     * 将表达式节点作为值求值（列引用取行值，字面量解析占位）。
     *
     * @param n   表达式节点
     * @param row 行对象
     * @param p   参数游标
     * @return 求值结果
     */
    static Object value(Node n, Object row, ParamProvider p) {
        if (n instanceof ColumnNode) {
            return RowAccessor.value(row, ((ColumnNode) n).name());
        }
        if (n instanceof LiteralNode) {
            return LiteralNode.unwrap(((LiteralNode) n).value, p);
        }
        throw new IllegalArgumentException("无法作为值求值: " + n.getClass().getSimpleName());
    }

    /**
     * 通用比较：可解析为数值的取值按 {@code double} 比较，其余按类型/字符串比较。
     *
     * <p>文件引擎的取值常是字符串（CSV/JSONL 载入的 {@code "10"}、{@code "9"}），
     * 只判 {@code instanceof Number} 会退化成字典序（{@code "9" > "10"}），
     * 导致 ORDER BY 与 MAX/MIN 结果错误。</p>
     *
     * @param a 左值
     * @param b 右值
     * @return 比较结果
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static int compare(Object a, Object b) {
        Double da = toNumberOrNull(a);
        Double db = toNumberOrNull(b);
        if (da != null && db != null) {
            return Double.compare(da, db);
        }
        // 仅当两者类型一致时才用 Comparable 比较，避免 ClassCastException
        if (a instanceof Comparable && b instanceof Comparable
                && a.getClass() == b.getClass()) {
            return ((Comparable) a).compareTo(b);
        }
        return String.valueOf(a).compareTo(String.valueOf(b));
    }

    /**
     * 把取值解析成数值：{@link Number} 直接取，数字文本（可带符号、小数、科学计数）可解析。
     *
     * @param v 取值
     * @return 数值；null、布尔、非数字文本与 NaN/无穷返回 null
     */
    static Double toNumberOrNull(Object v) {
        if (v == null || v instanceof Boolean) {
            return null;
        }
        if (v instanceof Number n) {
            double d = n.doubleValue();
            return Double.isNaN(d) || Double.isInfinite(d) ? null : d;
        }
        String s = String.valueOf(v).trim();
        if (s.isEmpty()) {
            return null;
        }
        try {
            double d = Double.parseDouble(s);
            return Double.isNaN(d) || Double.isInfinite(d) ? null : d;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
