package com.chua.common.support.lang.datasource.transfer;

import com.chua.common.support.lang.ast.BTreeNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 可移植的 SQL 语句模型，SQL 与各目标查询语言双向转换的唯一中间表示。
 *
 * <p>解析 SQL 得到本对象，各 {@link SqlTransferConnector} 实现再把本对象渲染成目标语言
 * （Cypher / RediSearch / Solr / Elasticsearch / Lucene）；反向解析目标语言时同样先还原成
 * 本对象，再由 {@link SqlStatements} 写回 SQL。所有转换器共享同一份语句语义，
 * 不允许各自另立一套「语句结构」。</p>
 *
 * <p>表达式统一用 {@link BTreeNode}：列、字面量、函数调用（{@code COUNT(*)} 记为
 * 参数为 {@code RAW "*"} 的函数节点）与逻辑组合。投影保留表达式与别名，
 * 因此 {@code SELECT COUNT(*), LOWER(name) AS n} 这类语句也能往返。</p>
 *
 * <p>字段语义：</p>
 * <ul>
 *   <li>{@code projections} — SELECT 投影（表达式 + 别名），空表示 {@code *}；</li>
 *   <li>{@code where} — WHERE 条件树，无条件时为 null；</li>
 *   <li>{@code sorts} — ORDER BY；</li>
 *   <li>{@code groupBy} — GROUP BY 表达式列表（空表示不分组）；</li>
 *   <li>{@code having} — HAVING 条件树（聚合过滤）；</li>
 *   <li>{@code limit}/{@code offset} — 0 表示未声明；</li>
 *   <li>{@code values} — UPDATE 的 SET 键值；</li>
 *   <li>{@code rows} — INSERT 的值行，顺序与 {@code columns()} 一致。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
public record SqlTransferStatement(
        Type type,
        String table,
        List<Projection> projections,
        BTreeNode where,
        List<Sort> sorts,
        List<String> groupBy,
        BTreeNode having,
        int limit,
        int offset,
        Map<String, Object> values,
        List<List<Object>> rows) {

    /**
     * 语句类型。
     */
    public enum Type {
        /**
         * 查询。
         */
        SELECT,
        /**
         * 插入。
         */
        INSERT,
        /**
         * 更新。
         */
        UPDATE,
        /**
         * 删除。
         */
        DELETE
    }

    /**
     * 投影项。
     *
     * @param expression 表达式（列、函数、字面量）
     * @param alias      别名，可为 null
     */
    public record Projection(BTreeNode expression, String alias) {

        /**
         * 紧凑构造器：表达式不能为空。
         */
        public Projection {
            Objects.requireNonNull(expression, "投影表达式不能为空");
        }

        /**
         * 是否是不带别名的裸列。
         *
         * @return 裸列返回 true
         */
        public boolean isPlainColumn() {
            return alias == null && expression.getType() == BTreeNode.Type.COLUMN;
        }
    }

    /**
     * 排序项。
     *
     * @param column 排序列
     * @param desc   是否降序
     */
    public record Sort(String column, boolean desc) {

        /**
         * 紧凑构造器：排序列不能为空。
         */
        public Sort {
            if (column == null || column.isBlank()) {
                throw new IllegalArgumentException("排序列表不能为空列");
            }
        }
    }

    /**
     * 紧凑构造器：做防御性拷贝并校验必备字段。
     */
    public SqlTransferStatement {
        Objects.requireNonNull(type, "语句类型不能为空");
        if (table == null || table.isBlank()) {
            throw new IllegalArgumentException("语句目标表不能为空");
        }
        if (limit < 0 || offset < 0) {
            throw new IllegalArgumentException("分页参数不能为负数: limit=" + limit + ", offset=" + offset);
        }
        projections = projections == null ? List.of() : List.copyOf(projections);
        sorts = sorts == null ? List.of() : List.copyOf(sorts);
        groupBy = groupBy == null ? List.of() : List.copyOf(groupBy);
        values = immutableMap(values);
        rows = immutableRows(rows);
    }

    /**
     * 构造 SELECT（裸列投影）。
     *
     * @param table     表名
     * @param columns   投影列，{@code selectAll=true} 时可为空
     * @param selectAll 是否 SELECT *
     * @param where     WHERE 表达式，可为 null
     * @param sorts     排序列表，可为 null
     * @param limit     上限，0 表示不限
     * @param offset    偏移，0 表示不限
     * @return 语句对象
     */
    public static SqlTransferStatement select(String table, List<String> columns, boolean selectAll,
                                              BTreeNode where, List<Sort> sorts, int limit, int offset) {
        List<Projection> projections = new ArrayList<>();
        if (!selectAll) {
            for (String column : columns) {
                projections.add(new Projection(BTreeNode.column(column), null));
            }
        }
        return select(table, projections, where, sorts, List.of(), null, limit, offset);
    }

    /**
     * 构造 SELECT（表达式投影，可带 GROUP BY / HAVING）。
     *
     * @param table       表名
     * @param projections 投影项，空表示 {@code *}
     * @param where       WHERE，可为 null
     * @param sorts       排序，可为 null
     * @param groupBy     GROUP BY 表达式，可为 null
     * @param having      HAVING，可为 null
     * @param limit       上限，0 表示不限
     * @param offset      偏移，0 表示不限
     * @return 语句对象
     */
    public static SqlTransferStatement select(String table, List<Projection> projections,
                                              BTreeNode where, List<Sort> sorts,
                                              List<BTreeNode> groupBy, BTreeNode having,
                                              int limit, int offset) {
        List<String> groups = new ArrayList<>();
        if (groupBy != null) {
            for (BTreeNode node : groupBy) {
                groups.add(SqlStatements.writeExpression(node));
            }
        }
        return new SqlTransferStatement(Type.SELECT, table, projections, where, sorts, groups,
                having, limit, offset, Map.of(), List.of());
    }

    /**
     * 构造 INSERT。
     *
     * @param table   表名
     * @param columns 列清单
     * @param rows    值行
     * @return 语句对象
     */
    public static SqlTransferStatement insert(String table, List<String> columns, List<List<Object>> rows) {
        if (columns == null || columns.isEmpty()) {
            throw new IllegalArgumentException("INSERT 必须显式给出列名");
        }
        if (rows == null || rows.isEmpty()) {
            throw new IllegalArgumentException("INSERT 至少需要一行值");
        }
        for (List<Object> row : rows) {
            if (row == null || row.size() != columns.size()) {
                throw new IllegalArgumentException("INSERT 值行与列数不一致: columns=" + columns.size()
                        + ", row=" + (row == null ? "null" : row.size()));
            }
        }
        // INSERT 的列清单与 SELECT 投影共用同一载体（裸列投影），
        // 否则 columns() 取回空列表会让写语句渲染成空文档。
        List<Projection> projections = new ArrayList<>();
        for (String column : columns) {
            projections.add(new Projection(BTreeNode.column(column), null));
        }
        return new SqlTransferStatement(Type.INSERT, table, projections, null, List.of(), List.of(),
                null, 0, 0, Map.of(), rows);
    }

    /**
     * 构造 UPDATE。
     *
     * @param table  表名
     * @param values SET 键值（有序）
     * @param where  WHERE 表达式，可为 null
     * @return 语句对象
     */
    public static SqlTransferStatement update(String table, Map<String, Object> values, BTreeNode where) {
        if (values == null || values.isEmpty()) {
            throw new IllegalArgumentException("UPDATE 至少需要一个 SET 赋值");
        }
        return new SqlTransferStatement(Type.UPDATE, table, List.of(), where, List.of(), List.of(),
                null, 0, 0, values, List.of());
    }

    /**
     * 构造 DELETE。
     *
     * @param table 表名
     * @param where WHERE 表达式，可为 null（全表删除）
     * @return 语句对象
     */
    public static SqlTransferStatement delete(String table, BTreeNode where) {
        return new SqlTransferStatement(Type.DELETE, table, List.of(), where, List.of(), List.of(),
                null, 0, 0, Map.of(), List.of());
    }

    /**
     * 是否 {@code SELECT *}（无投影）。
     *
     * @return 通配投影返回 true
     */
    public boolean selectAll() {
        return projections.isEmpty();
    }

    /**
     * 裸列名（仅在投影全是「无别名裸列」时有意义）。
     *
     * <p>目标语言只能直取列时（如 ES {@code _source}、Solr {@code fl}）用它；
     * 含表达式或别名时返回空列表，调用方必须再做「不支持」判定，不能当成全表。</p>
     *
     * @return 裸列名列表
     */
    public List<String> columns() {
        List<String> columns = new ArrayList<>();
        for (Projection projection : projections) {
            if (!projection.isPlainColumn()) {
                return List.of();
            }
            columns.add(projection.expression().getOperator());
        }
        return columns;
    }

    /**
     * 是否含表达式投影 / 别名（目标语言只能取列时的拒绝依据）。
     *
     * @return 含表达式或别名返回 true
     */
    public boolean hasExpressions() {
        for (Projection projection : projections) {
            if (!projection.isPlainColumn()) {
                return true;
            }
        }
        return false;
    }

    /**
     * 是否含聚合相关子句。
     *
     * @return 有 GROUP BY 或 HAVING 返回 true
     */
    public boolean hasGrouping() {
        return !groupBy.isEmpty() || having != null;
    }

    /**
     * 是否含聚合投影（COUNT/SUM/AVG/MIN/MAX）。
     *
     * @return 含聚合返回 true
     */
    public boolean hasAggregates() {
        for (Projection projection : projections) {
            BTreeNode expression = projection.expression();
            if (expression.getType() == BTreeNode.Type.FUNCTION
                    && isAggregateName(expression.getOperator())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 是否聚合函数名。
     *
     * @param name 函数名
     * @return 聚合返回 true
     */
    public static boolean isAggregateName(String name) {
        return "COUNT".equalsIgnoreCase(name) || "SUM".equalsIgnoreCase(name)
                || "AVG".equalsIgnoreCase(name) || "MIN".equalsIgnoreCase(name)
                || "MAX".equalsIgnoreCase(name);
    }

    /**
     * 是否带 WHERE 条件。
     *
     * @return 有条件下返回 true
     */
    public boolean hasWhere() {
        return where != null;
    }

    /**
     * 是否分页（limit/offset 任一非 0）。
     *
     * @return 需要分页返回 true
     */
    public boolean hasPaging() {
        return limit > 0 || offset > 0;
    }

    /**
     * 拷贝允许 null 值的映射。
     *
     * @param source 源映射
     * @return 不可变映射
     */
    private static Map<String, Object> immutableMap(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    /**
     * 拷贝允许 null 值的值行。
     *
     * @param source 源行集合
     * @return 不可变行集合
     */
    private static List<List<Object>> immutableRows(List<List<Object>> source) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        List<List<Object>> copy = new ArrayList<>(source.size());
        for (List<Object> row : source) {
            copy.add(Collections.unmodifiableList(new ArrayList<>(row)));
        }
        return Collections.unmodifiableList(copy);
    }
}
