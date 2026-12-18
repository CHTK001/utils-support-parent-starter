package com.chua.travel.rollback;

import com.chua.travel.model.TimeRawRecord;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 回滚计划生成器：把一段行变更倒序翻译成反向操作与可执行 SQL（只预览，不执行）。
 *
 * <p>映射规则：</p>
 * <ul>
 *   <li>INSERT → DELETE（按插入后的整行定位）；</li>
 *   <li>DELETE → INSERT（按删除前整行恢复）；</li>
 *   <li>UPDATE → UPDATE（把 after 的值写回 before，WHERE 用 after 定位）。</li>
 * </ul>
 *
 * <p>SQL 只做预览：表/列名经正则校验，值一律 {@code ?} 绑定，不做字符串拼接；
 * 任何一段无法生成 SQL（非法标识符/空行像）时该操作的 {@code sql} 为 null，
 * 由调用方决定跳过还是人工处理。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
public final class RollbackPlanner {

    /**
     * 合法标识符（列名/表名/库名）。
     */
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");

    private RollbackPlanner() {
    }

    /**
     * 生成回滚计划（按原记录位点倒序）。
     *
     * @param records 行变更记录（同库同表同主键的版本链）
     * @return 反做操作列表
     */
    public static List<RollbackOperation> plan(List<TimeRawRecord> records) {
        if (records == null || records.isEmpty()) {
            return List.of();
        }
        List<TimeRawRecord> ordered = new ArrayList<>(records);
        ordered.sort(java.util.Comparator.comparingLong(TimeRawRecord::seq).reversed());
        List<RollbackOperation> operations = new ArrayList<>();
        for (TimeRawRecord record : ordered) {
            RollbackOperation operation = invert(record);
            if (operation != null) {
                operations.add(operation);
            }
        }
        return List.copyOf(operations);
    }

    /**
     * 单条记录反做。
     *
     * @param record 原记录
     * @return 反做操作；无法反做返回 null
     */
    private static RollbackOperation invert(TimeRawRecord record) {
        String qualified = qualified(record.database(), record.table());
        if (record.isInsert()) {
            Map<String, Object> row = record.after();
            if (row.isEmpty()) {
                return null;
            }
            return new RollbackOperation(record.seq(), TimeRawRecord.OP_DELETE,
                    record.database(), record.table(), row, Map.of(),
                    deleteSql(qualified, row), paramsOf(row, null));
        }
        if (record.isDelete()) {
            Map<String, Object> row = record.before();
            if (row.isEmpty()) {
                return null;
            }
            return new RollbackOperation(record.seq(), TimeRawRecord.OP_INSERT,
                    record.database(), record.table(), Map.of(), row,
                    insertSql(qualified, row), paramsOf(row, null));
        }
        if (record.isUpdate()) {
            Map<String, Object> current = record.after();
            Map<String, Object> restored = record.before();
            if (restored.isEmpty()) {
                return null;
            }
            Map<String, Object> sets = new LinkedHashMap<>();
            if (record.changed().isEmpty()) {
                for (Map.Entry<String, Object> entry : restored.entrySet()) {
                    if (!java.util.Objects.equals(current.get(entry.getKey()), entry.getValue())) {
                        sets.put(entry.getKey(), entry.getValue());
                    }
                }
            } else {
                for (String column : record.changed().keySet()) {
                    if (restored.containsKey(column)) {
                        sets.put(column, restored.get(column));
                    }
                }
            }
            if (sets.isEmpty()) {
                return null;
            }
            return new RollbackOperation(record.seq(), TimeRawRecord.OP_UPDATE,
                    record.database(), record.table(), current, restored,
                    updateSql(qualified, sets, current), paramsOf(sets, current));
        }
        return null;
    }

    /**
     * 拼 INSERT 语句。
     *
     * @param table 限定表名
     * @param row   行
     * @return SQL；表名/列名非法返回 null
     */
    private static String insertSql(String table, Map<String, Object> row) {
        if (table == null || row.isEmpty()) {
            return null;
        }
        StringBuilder columns = new StringBuilder();
        StringBuilder marks = new StringBuilder();
        for (String column : new java.util.TreeMap<>(row).keySet()) {
            String safe = safeIdentifier(column);
            if (safe == null) {
                return null;
            }
            if (columns.length() > 0) {
                columns.append(", ");
                marks.append(", ");
            }
            columns.append(safe);
            marks.append('?');
        }
        return "INSERT INTO " + table + " (" + columns + ") VALUES (" + marks + ")";
    }

    /**
     * 拼 DELETE 语句（按整行等值定位，含 NULL 处理）。
     *
     * @param table 限定表名
     * @param row   行
     * @return SQL；非法返回 null
     */
    private static String deleteSql(String table, Map<String, Object> row) {
        String where = whereClause(row);
        return where == null ? null : "DELETE FROM " + table + " WHERE " + where;
    }

    /**
     * 拼 UPDATE 语句（SET 用恢复值，WHERE 用当前值定位）。
     *
     * @param table    限定表名
     * @param restored 恢复后的值
     * @param current  当前值（定位）
     * @return SQL；非法返回 null
     */
    private static String updateSql(String table, Map<String, Object> restored, Map<String, Object> current) {
        if (table == null || restored.isEmpty()) {
            return null;
        }
        StringBuilder set = new StringBuilder();
        for (Map.Entry<String, Object> entry : new java.util.TreeMap<>(restored).entrySet()) {
            String safe = safeIdentifier(entry.getKey());
            if (safe == null) {
                return null;
            }
            if (set.length() > 0) {
                set.append(", ");
            }
            set.append(safe).append(" = ?");
        }
        String where = current.isEmpty() ? null : whereClause(current);
        if (where == null) {
            return null;
        }
        return "UPDATE " + table + " SET " + set + " WHERE " + where;
    }

    /**
     * 拼 WHERE 子句（值为 null 用 IS NULL）。
     *
     * @param row 行
     * @return 条件；非法返回 null
     */
    private static String whereClause(Map<String, Object> row) {
        if (row == null || row.isEmpty()) {
            return null;
        }
        StringBuilder where = new StringBuilder();
        for (Map.Entry<String, Object> entry : new java.util.TreeMap<>(row).entrySet()) {
            String safe = safeIdentifier(entry.getKey());
            if (safe == null) {
                return null;
            }
            if (where.length() > 0) {
                where.append(" AND ");
            }
            where.append(safe).append(entry.getValue() == null ? " IS NULL" : " = ?");
        }
        return where.toString();
    }

    /**
     * 拼参数：先 SET 参数（恢复值）后 WHERE 参数（当前定位值），跳过 NULL。
     *
     * @param setRow   SET 值
     * @param whereRow WHERE 值（可为 null）
     * @return 参数
     */
    private static List<Object> paramsOf(Map<String, Object> setRow, Map<String, Object> whereRow) {
        List<Object> params = new ArrayList<>();
        if (setRow != null) {
            for (Object value : new java.util.TreeMap<>(setRow).values()) {
                if (value != null) {
                    params.add(value);
                }
            }
        }
        if (whereRow != null) {
            for (Object value : new java.util.TreeMap<>(whereRow).values()) {
                if (value != null) {
                    params.add(value);
                }
            }
        }
        return params;
    }

    /**
     * 限定表名（库名可选）。
     *
     * @param database 库名
     * @param table    表名
     * @return 限定名；非法返回 null
     */
    private static String qualified(String database, String table) {
        String safeTable = safeIdentifier(table);
        if (safeTable == null) {
            return null;
        }
        if (database == null || database.isBlank()) {
            return safeTable;
        }
        String safeDatabase = safeIdentifier(database);
        return safeDatabase == null ? null : safeDatabase + "." + safeTable;
    }

    /**
     * 校验标识符。
     *
     * @param name 名称
     * @return 合法返回原值，否则 null
     */
    private static String safeIdentifier(String name) {
        return name != null && IDENTIFIER.matcher(name).matches() ? name : null;
    }

    /**
     * 反做操作的只读摘要（供端点直接输出）。
     *
     * @param operations 操作
     * @return 摘要列表
     */
    public static List<Map<String, Object>> summarize(List<RollbackOperation> operations) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (RollbackOperation operation : operations) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("seq", operation.seq());
            row.put("op", operation.op());
            row.put("database", operation.database());
            row.put("table", operation.table());
            row.put("before", operation.before());
            row.put("after", operation.after());
            row.put("sql", operation.sql());
            row.put("params", operation.params());
            row.put("executable", operation.executable());
            out.add(row);
        }
        return out;
    }
}
