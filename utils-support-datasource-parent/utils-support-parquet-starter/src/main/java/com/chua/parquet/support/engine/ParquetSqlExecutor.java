package com.chua.parquet.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.converter.Converter;
import com.chua.common.support.lang.datasource.dialect.Pagination;
import com.chua.datasource.support.engine.MemorySqlAst;
import com.chua.datasource.support.engine.MemorySqlParser;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Parquet 的 JDBC 式 SQL 执行器：把原生 SQL 编译成内存表达式树，
 * 在 {@code <baseDir>/<表名>.parquet} 的真实行数据上求值，写语句再整表落盘。
 *
 * <p>语法能力与内存/文件引擎完全一致（单表 SELECT 列清单/*/COUNT(*)/MAX|MIN|SUM|AVG、
 * WHERE、ORDER BY、LIMIT [OFFSET]，以及 INSERT 多值、UPDATE SET、DELETE），
 * 复用 {@link MemorySqlParser} / {@link MemorySqlAst} 这一套解析与求值链路，
 * 不再自写第二套 SQL 解析（同一能力两份实现 = S0）。</p>
 *
 * <h2>列名口径</h2>
 * 行以 {@code Map<String,Object>} 表示，键为文件里的列名（实体字段驼峰转下划线后的 Avro 名），
 * 因此 SQL 里请写列名（如 {@code cpu_usage}）而不是 Java 属性名（{@code cpuUsage}）；
 * 读取时与查询条件都做了大小写不敏感匹配，但<b>写入新列</b>会按 SQL 里的写法落盘。
 *
 * @author CH
 * @since 4.0.0.51
 */
final class ParquetSqlExecutor implements com.chua.common.support.lang.datasource.engine.executor.SqlExecutor {

    /**
     * 真实文件读写入口（由引擎实现，避免执行器重复实现 IO 与路径安全）
     */
    private final TableIo io;

    /**
     * 构造执行器。
     *
     * @param io 表 IO 入口
     */
    ParquetSqlExecutor(TableIo io) {
        this.io = io;
    }

    /**
     * 表 IO 契约：执行器不直接碰文件，全部经引擎的路径校验与原子写回。
     */
    interface TableIo {

        /**
         * 读取整表的事实行。
         *
         * @param table 表名
         * @return 列名 -> 值 的有序映射列表
         */
        List<Map<String, Object>> readRows(String table);

        /**
         * 整表写回（空列表表示清空表内容）。
         *
         * @param table 表名
         * @param rows  行数据
         */
        void writeRows(String table, List<Map<String, Object>> rows);
    }

    @Override
    public List<Map<String, Object>> query(String sql, Object... params) {
        requireSql(sql);
        String table = new MemorySqlParser().parseSelect(sql).table;
        List<Map<String, Object>> rows = io.readRows(table);
        // 用 Object 列表承载 Map 行，交给统一求值链路（Map 行走 RowAccessor 的分支）
        return new MemorySqlParser().executeQuery(sql, Wraps.<Object>list(rows), toArgs(params));
    }

    @Override
    public <T> List<T> query(String sql, Class<T> rowType, Object... params) {
        if (rowType == null) {
            throw new IllegalArgumentException("rowType 不能为空");
        }
        List<Map<String, Object>> rows = query(sql, params);
        List<T> out = Wraps.list(rows.size());
        for (Map<String, Object> row : rows) {
            out.add(toBean(row, rowType));
        }
        return out;
    }

    @Override
    public List<Map<String, Object>> queryPage(String sql, Pagination pagination, Object... params) {
        if (pagination == null) {
            throw new IllegalArgumentException("分页参数不能为空");
        }
        // Parquet 无物理分页：按 LIMIT/OFFSET 语义在结果集上截取，等价于 SQL 的 LIMIT n OFFSET m
        List<Map<String, Object>> all = query(sql, params);
        int offset = Math.max(pagination.getOffset(), 0);
        int limit = pagination.getLimit() > 0 ? pagination.getLimit() : all.size();
        if (offset >= all.size()) {
            return List.of();
        }
        int to = Math.min(offset + limit, all.size());
        return Wraps.list(all.subList(offset, to));
    }

    @Override
    public int execute(String sql, Object... params) {
        requireSql(sql);
        var plan = new MemorySqlParser().parseDml(sql);
        String table = plan.table();
        List<Map<String, Object>> current = io.readRows(table);
        List<Object> rows = Wraps.list(current.size());
        rows.addAll(current);
        int affected = MemorySqlAst.executeDml(plan, Wraps.<Object>list(toArgs(params)), () -> rows);
        if (affected > 0) {
            List<Map<String, Object>> updated = Wraps.list(rows.size());
            for (Object row : rows) {
                if (row instanceof Map<?, ?> map) {
                    Map<String, Object> normalized = new LinkedHashMap<>();
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        normalized.put(String.valueOf(entry.getKey()), entry.getValue());
                    }
                    updated.add(normalized);
                } else {
                    // 非 Map 行不该出现在本执行器里；出现即说明有人绕过了 ParquetEngine 的存储约定
                    throw new IllegalStateException("Parquet SQL 行类型异常（应为 Map）: "
                            + (row == null ? "null" : row.getClass().getName()));
                }
            }
            io.writeRows(table, updated);
        }
        return affected;
    }

    @Override
    public int[] batch(String sql, List<Object[]> batchParams) {
        if (batchParams == null || batchParams.isEmpty()) {
            return new int[0];
        }
        int[] result = new int[batchParams.size()];
        for (int i = 0; i < batchParams.size(); i++) {
            Object[] params = batchParams.get(i);
            result[i] = execute(sql, params == null ? new Object[0] : params);
        }
        return result;
    }

    /**
     * 把一行 Map 映射为实体：列名大小写/下划线不敏感匹配字段，值走统一类型转换。
     *
     * @param row     列名 -> 值
     * @param rowType 实体类型
     * @param <T>     实体类型参数
     * @return 实体实例
     */
    private static <T> T toBean(Map<String, Object> row, Class<T> rowType) {
        T instance = com.chua.common.support.reflection.ReflectUtils.instantiate(rowType);
        if (instance == null) {
            throw new IllegalStateException("Parquet 行映射失败，实体需具备无参构造: " + rowType.getName());
        }
        Map<String, java.lang.reflect.Field> fields = new LinkedHashMap<>();
        for (Class<?> cur = rowType; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (java.lang.reflect.Field f : cur.getDeclaredFields()) {
                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers()) && !f.isSynthetic()) {
                    fields.putIfAbsent(f.getName().toLowerCase().replace("_", ""), f);
                }
            }
        }
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getValue() == null) {
                continue;
            }
            String key = entry.getKey().toLowerCase().replace("_", "");
            java.lang.reflect.Field field = fields.get(key);
            if (field == null) {
                continue;
            }
            Object value = toFieldValue(entry.getValue(), field.getType());
            if (!com.chua.common.support.reflection.ReflectUtils.setField(instance, field.getName(), value)) {
                throw new IllegalStateException("Parquet 列映射失败: " + rowType.getName() + "#" + field.getName()
                        + " 无法接收值类型 " + value.getClass().getName());
            }
        }
        return instance;
    }

    /**
     * 按目标字段类型转换取值（数值/布尔/字符串/时间）。
     */
    private static Object toFieldValue(Object raw, Class<?> type) {
        Object converted = Converter.convertIfNecessary(raw, type);
        if (converted != null) {
            return converted;
        }
        if (type == String.class || type == CharSequence.class || type == Object.class) {
            return raw;
        }
        return raw;
    }

    /**
     * 校验语句非空，空语句属于调用方用法错误。
     */
    private static void requireSql(String sql) {
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("SQL 语句不能为空");
        }
    }

    /**
     * 可变参数转为 Object 数组，null 视作空。
     */
    private static Object[] toArgs(Object[] params) {
        return params == null ? new Object[0] : params;
    }
}