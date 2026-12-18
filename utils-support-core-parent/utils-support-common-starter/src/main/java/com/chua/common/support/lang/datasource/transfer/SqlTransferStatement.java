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
 * 本对象，再由 {@code SqlStatements} 写回 SQL。所有转换器共享同一份语句语义，
 * 不允许各自另立一套「语句结构」。</p>
 *
 * <p>字段语义：</p>
 * <ul>
 *   <li>{@code columns} — SELECT 投影列 或 INSERT 列清单；</li>
 *   <li>{@code selectAll} — SELECT * 时为 true，此时 {@code columns} 为空；</li>
 *   <li>{@code where} — WHERE 条件表达式树（{@link BTreeNode}），无条件时为 null；</li>
 *   <li>{@code sorts} — ORDER BY 列表；</li>
 *   <li>{@code limit}/{@code offset} — 0 表示未声明；</li>
 *   <li>{@code values} — UPDATE 的 SET 键值；</li>
 *   <li>{@code rows} — INSERT 的值行，行内顺序与 {@code columns} 一致。</li>
 * </ul>
 *
 * <p>值允许为 {@code null}（SQL 的 NULL），因此内部使用可含 null 的不可变拷贝，
 * 不能用 {@code List.copyOf} / {@code Map.copyOf}（它们遇 null 直接抛 NPE）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public record SqlTransferStatement(
        Type type,
        String table,
        List<String> columns,
        boolean selectAll,
        BTreeNode where,
        List<Sort> sorts,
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
        columns = columns == null ? List.of() : List.copyOf(columns);
        sorts = sorts == null ? List.of() : List.copyOf(sorts);
        values = immutableMap(values);
        rows = immutableRows(rows);
    }

    /**
     * 构造 SELECT。
     *
     * @param table    表名
     * @param columns  投影列，{@code selectAll=true} 时可为空
     * @param selectAll 是否 SELECT *
     * @param where    WHERE 表达式，可为 null
     * @param sorts    排序列表，可为 null
     * @param limit    上限，0 表示不限
     * @param offset   偏移，0 表示不限
     * @return 语句对象
     */
    public static SqlTransferStatement select(String table, List<String> columns, boolean selectAll,
                                              BTreeNode where, List<Sort> sorts, int limit, int offset) {
        return new SqlTransferStatement(Type.SELECT, table, columns, selectAll, where, sorts,
                limit, offset, Map.of(), List.of());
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
        return new SqlTransferStatement(Type.INSERT, table, columns, false, null, List.of(),
                0, 0, Map.of(), rows);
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
        return new SqlTransferStatement(Type.UPDATE, table, List.of(), false, where, List.of(),
                0, 0, values, List.of());
    }

    /**
     * 构造 DELETE。
     *
     * @param table 表名
     * @param where WHERE 表达式，可为 null（全表删除）
     * @return 语句对象
     */
    public static SqlTransferStatement delete(String table, BTreeNode where) {
        return new SqlTransferStatement(Type.DELETE, table, List.of(), false, where, List.of(),
                0, 0, Map.of(), List.of());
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
