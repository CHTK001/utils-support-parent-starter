package com.chua.datasource.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.converter.Converter;
import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.dialect.Pagination;
import com.chua.common.support.lang.datasource.engine.executor.SqlExecutor;
import com.chua.common.support.reflection.ReflectUtils;

import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import com.chua.common.support.utils.StringUtils;

/**
 * JDBC SQL 执行器，基于 {@link JdbcEngine} 提供的连接执行原生 SQL。
 *
 * <p>作为 {@link JdbcEngine#getExecutor()} 的默认实现，提供以下能力：</p>
 * <ul>
 *   <li>查询 — {@link #query(String, Object...)} 返回 {@code Map} 行</li>
 *   <li>类型化查询 — {@link #query(String, Class, Object...)} 反射映射实体</li>
 *   <li>分页查询 — {@link #queryPage(String, Pagination, Object...)} 基于方言分页</li>
 *   <li>更新 — {@link #execute(String, Object...)} 执行 INSERT/UPDATE/DELETE</li>
 *   <li>批量操作 — {@link #batch(String, List)} 批量执行</li>
 * </ul>
 *
 * <p>所有参数使用 {@code ?} 占位符，通过 PreparedStatement 预编译执行，防止 SQL 注入。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public class JdbcSqlExecutor implements SqlExecutor {

    /**
     * 统计总数子查询的别名
     */
    private static final String COUNT_ALIAS = "t";

    /**
     * 所属 JDBC 引擎，用于获取连接与方言
     */
    private final JdbcEngine engine;

    /**
     * 执行器绑定的数据源名称；为空时按引擎默认数据源解析。
     * <p>每次执行都要重新取连接，若这里不记名字，
     * {@link JdbcEngine#getExecutor(String)} 返回的执行器会固定打到默认数据源。</p>
     */
    private final String dataSourceName;

    /**
     * 构造绑定默认数据源的 JDBC SQL 执行器。
     *
     * @param engine 所属 JDBC 引擎，用于获取连接与方言
     */
    public JdbcSqlExecutor(JdbcEngine engine) {
        this(engine, null);
    }

    /**
     * 构造绑定指定数据源的 JDBC SQL 执行器。
     *
     * @param engine         所属 JDBC 引擎，用于获取连接与方言
     * @param dataSourceName 数据源名称，为空时按引擎默认数据源解析
     */
    public JdbcSqlExecutor(JdbcEngine engine, String dataSourceName) {
        this.engine = engine;
        this.dataSourceName = dataSourceName;
    }

    /**
     * 取本次执行使用的数据源名称。
     *
     * @return 数据源名称，未绑定时返回引擎默认数据源
     */
    private String dataSourceName() {
        return dataSourceName != null ? dataSourceName : engine.getDefaultDataSourceName();
    }

    @Override
    public List<Map<String, Object>> query(String sql, Object... params) {
        List<Map<String, Object>> result = Wraps.list();
        try (Connection conn = engine.getJdbcConnection(dataSourceName());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            bindParams(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData meta = rs.getMetaData();
                int columnCount = meta.getColumnCount();
                while (rs.next()) {
                    Map<String, Object> row = Wraps.linkedMap();
                    for (int i = 1; i <= columnCount; i++) {
                        String label = meta.getColumnLabel(i);
                        if (StringUtils.isEmpty(label)) {
                            label = meta.getColumnName(i);
                        }
                        row.put(label, rs.getObject(i));
                    }
                    result.add(row);
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("执行查询失败: " + sql + " -> " + reason(e), e);
        }
        return result;
    }

    @Override
    public <T> List<T> query(String sql, Class<T> rowType, Object... params) {
        List<T> result = Wraps.list();
        try (Connection conn = engine.getJdbcConnection(dataSourceName());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            bindParams(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData meta = rs.getMetaData();
                int columnCount = meta.getColumnCount();
                while (rs.next()) {
                    T instance = ReflectUtils.instantiate(rowType);
                    for (int i = 1; i <= columnCount; i++) {
                        String label = meta.getColumnLabel(i);
                        if (StringUtils.isEmpty(label)) {
                            label = meta.getColumnName(i);
                        }
                        Object value = rs.getObject(i);
                        if (value != null) {
                            setFieldValue(instance, label, value);
                        }
                    }
                    result.add(instance);
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("执行类型化查询失败: " + sql + " -> " + reason(e), e);
        }
        return result;
    }

    @Override
    public List<Map<String, Object>> queryPage(String sql, Pagination pagination, Object... params) {
        // 先统计总数
        long total = count(sql, params);
        pagination.setTotal(total);

        // 使用方言生成分页 SQL
        String pageSql = buildPageSql(sql, pagination);
        return query(pageSql, params);
    }

    @Override
    public int execute(String sql, Object... params) {
        try (Connection conn = engine.getJdbcConnection(dataSourceName());
             PreparedStatement ps = conn.prepareStatement(sql)) {
            bindParams(ps, params);
            return ps.executeUpdate();
        } catch (Exception e) {
            throw new IllegalStateException("执行更新失败: " + sql + " -> " + reason(e), e);
        }
    }

    @Override
    public int[] batch(String sql, List<Object[]> batchParams) {
        try (Connection conn = engine.getJdbcConnection(dataSourceName())) {
            boolean prevAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                if (batchParams != null) {
                    for (Object[] paramArray : batchParams) {
                        bindParams(ps, paramArray);
                        ps.addBatch();
                    }
                }
                int[] results = ps.executeBatch();
                conn.commit();
                return results;
            } catch (Exception inner) {
                try {
                    conn.rollback();
                } catch (Exception re) {
                    // 回滚失败不掩盖原始异常
                }
                throw inner;
            } finally {
                try {
                    conn.setAutoCommit(prevAutoCommit);
                } catch (Exception ae) {
                    // 恢复失败留给连接池 reset
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("执行批量操作失败: " + sql + " -> " + reason(e), e);
        }
    }

    /**
     * 统计 SQL 结果总数，用于填充分页 total。
     *
     * @param sql    原始 SQL
     * @param params 参数列表
     * @return 总记录数
     */
    private long count(String sql, Object... params) {
        // 计数不依赖顺序；而 SQL Server 明确禁止派生表内出现 ORDER BY
        // （除非同时带 TOP / OFFSET / FOR XML）。若把带 ORDER BY 的用户 SQL
        // 直接包进子查询，统计总数这一步就会抛「ORDER BY 子句无效」，
        // 使「带 ORDER BY 的分页查询」完全不可用。故包装前裁掉最外层的
        // 尾部 ORDER BY，计数语义不变。
        String countSql = "SELECT COUNT(*) FROM ("
                + trimSql(stripTrailingOrderBy(sql)) + ") " + COUNT_ALIAS;
        try (Connection conn = engine.getJdbcConnection(dataSourceName());
             PreparedStatement ps = conn.prepareStatement(countSql)) {
            bindParams(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getLong(1);
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("统计总数失败: " + countSql + " -> " + reason(e), e);
        }
        return 0L;
    }

    /**
     * 取异常链最深层的原因消息，用于把服务端/驱动给出的真实原因带进外层消息。
     *
     * <p>外层的 {@code 执行查询失败: <SQL>} 只说明「哪条语句失败」，
     * 真正可诊断的信息（例如 {@code relation "t" does not exist}、
     * {@code duplicate key value violates unique constraint}）在 cause 链里。
     * 只写外层消息会让使用者必须翻 cause 才知道发生了什么。</p>
     *
     * @param t 捕获到的异常
     * @return 最深层原因的消息（无消息时退回异常类名）
     */
    private static String reason(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = root.getMessage();
        return StringUtils.isEmpty(message) ? root.getClass().getSimpleName() : message;
    }

    /**
     * 去掉最外层尾部 {@code ORDER BY ...} 子句。
     *
     * <p>分页计数会把用户 SQL 包成 {@code SELECT COUNT(*) FROM (<sql>) t}，
     * 而 SQL Server 禁止派生表内出现 {@code ORDER BY}（除非同时带
     * {@code TOP} / {@code OFFSET} / {@code FOR XML}），于是「带 ORDER BY 的
     * 分页查询」会在统计总数这一步整体失败——这恰好是分页最推荐、也最常见的
     * 写法。计数本就不依赖顺序，故包装前裁掉该子句。</p>
     *
     * <p>扫描时跳过字符串常量、引号标识符与注释，且只认括号深度为 0 的
     * {@code ORDER BY}：窗口函数 {@code OVER (ORDER BY ...)}、子查询内排序、
     * 字面量里的 "order by" 都不会被误裁。</p>
     *
     * @param sql 原始 SQL
     * @return 去掉尾部 ORDER BY 的 SQL；没有可裁子句时原样返回
     */
    private static String stripTrailingOrderBy(String sql) {
        if (StringUtils.isEmpty(sql)) {
            return sql;
        }
        int length = sql.length();
        int depth = 0;
        int lastOrderBy = -1;
        int i = 0;
        while (i < length) {
            char c = sql.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                i = skipQuoted(sql, i, c);
                continue;
            }
            if (c == '[') {
                int end = sql.indexOf(']', i + 1);
                i = end < 0 ? length : end + 1;
                continue;
            }
            if (c == '-' && i + 1 < length && sql.charAt(i + 1) == '-') {
                int end = sql.indexOf('\n', i + 2);
                i = end < 0 ? length : end + 1;
                continue;
            }
            if (c == '/' && i + 1 < length && sql.charAt(i + 1) == '*') {
                int end = sql.indexOf("*/", i + 2);
                i = end < 0 ? length : end + 2;
                continue;
            }
            if (c == '(') {
                depth++;
                i++;
                continue;
            }
            if (c == ')') {
                if (depth > 0) {
                    depth--;
                }
                i++;
                continue;
            }
            if (depth == 0 && isOrderByAt(sql, i)) {
                lastOrderBy = i;
                i += 5;
                continue;
            }
            i++;
        }
        if (lastOrderBy < 0) {
            return sql;
        }
        String stripped = sql.substring(0, lastOrderBy).trim();
        return stripped.isEmpty() ? sql : stripped;
    }

    /**
     * 判断指定下标处是否为独立的关键字 {@code ORDER BY}。
     *
     * @param sql   待扫描 SQL
     * @param index 候选位置
     * @return 是则返回 true
     */
    private static boolean isOrderByAt(String sql, int index) {
        if (!sql.regionMatches(true, index, "ORDER", 0, 5)) {
            return false;
        }
        if (index > 0 && isSqlWordPart(sql.charAt(index - 1))) {
            return false;
        }
        int i = index + 5;
        if (i < sql.length() && isSqlWordPart(sql.charAt(i))) {
            return false;
        }
        while (i < sql.length() && Character.isWhitespace(sql.charAt(i))) {
            i++;
        }
        if (!sql.regionMatches(true, i, "BY", 0, 2)) {
            return false;
        }
        int after = i + 2;
        return after >= sql.length() || !isSqlWordPart(sql.charAt(after));
    }

    /**
     * SQL 标识符/关键字可用的字符判定，用于避免把 {@code REORDER BY} 之类误判为 {@code ORDER BY}。
     *
     * @param c 字符
     * @return 是否为单词组成部分
     */
    private static boolean isSqlWordPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$' || c == '#';
    }

    /**
     * 跳过一个引号字符串/标识符，支持双写引号转义与反斜杠转义。
     *
     * @param sql   待扫描 SQL
     * @param start 起始引号下标
     * @param quote 引号字符
     * @return 结束后的下一个下标
     */
    private static int skipQuoted(String sql, int start, char quote) {
        int i = start + 1;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            if (c == quote) {
                if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            if (c == '\\' && quote == '\'' && i + 1 < sql.length()) {
                i += 2;
                continue;
            }
            i++;
        }
        return sql.length();
    }

    /**
     * build Page Sql
     * @param pagination 参数
     * @param sql 字符串
     * @return 返回值
    */
    private String buildPageSql(String sql, Pagination pagination) {
        Dialect dialect = engine.getDialect(dataSourceName());
        if (dialect == null) {
            throw new IllegalStateException("数据源 '" + dataSourceName()
                    + "' 未注册方言，无法生成安全分页 SQL（拒绝返回未分页全量结果）");
        }
        return dialect.processSql(sql, pagination);
    }

    /**
     * 去掉 SQL 末尾的分号与空白，便于子查询包装。
     *
     * @param sql 原始 SQL
     * @return 清理后的 SQL
     */
    private static String trimSql(String sql) {
        if (sql == null) {
            return "";
        }
        String trimmed = sql.trim();
        while (trimmed.endsWith(";")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        }
        return trimmed;
    }

    /**
     * 反射设置对象字段值，兼容原列名与驼峰化列名。
     *
     * <p>字段匹配顺序：精确匹配原列名 → 驼峰化列名（如 {@code user_name} → {@code userName}）。
     * 类型转换复用 {@link Converter}，支持数值、字符串、枚举等类型的自动转换。</p>
     *
     * @param instance   目标对象
     * @param columnName 列名
     * @param value      列值
     */
    private static void setFieldValue(Object instance, String columnName, Object value) {
        Class<?> clazz = instance.getClass();
        // 依次尝试原列名、全小写（H2/PostgreSQL/Oracle 大写标签）、驼峰化列名
        String[] candidates = {
                columnName,
                columnName.toLowerCase(),
                toCamelCase(columnName)
        };
        for (String candidate : candidates) {
            Field field = findField(clazz, candidate);
            if (field == null) {
                continue;
            }
            // 复用 转换器 完成类型转换
            Object converted = Converter.convertIfNecessary(value, field.getType());
            if (converted != null) {
                ReflectUtils.setField(instance, candidate, converted);
            }
            return;
        }
        // 兜底：忽略大小写与下划线的宽松匹配（DEPT_ID → deptId、CNT → cnt）
        Field loose = findFieldLoose(clazz, columnName);
        if (loose == null) {
            return;
        }
        Object converted = Converter.convertIfNecessary(value, loose.getType());
        if (converted != null) {
            ReflectUtils.setField(instance, loose.getName(), converted);
        }
    }

    /**
     * 按忽略大小写与下划线的规则宽松查找字段。
     *
     * @param clazz      目标类
     * @param columnName 结果集列名
     * @return 匹配的字段，未找到返回 null
     */
    private static Field findFieldLoose(Class<?> clazz, String columnName) {
        String normalizedColumn = columnName.replace("_", "").toLowerCase();
        Class<?> current = clazz;
        while (current != null) {
            for (Field field : current.getDeclaredFields()) {
                if (field.isSynthetic()) {
                    continue;
                }
                String normalizedField = field.getName().replace("_", "").toLowerCase();
                if (normalizedField.equals(normalizedColumn)) {
                    return field;
                }
            }
            current = current.getSuperclass();
        }
        return null;
    }

    /**
     * 在类及父类中查找字段。
     *
     * @param clazz 目标类
     * @param name  字段名
     * @return 字段，未找到返回 空
     */
    private static Field findField(Class<?> clazz, String name) {
        return ReflectUtils.findField(clazz, name);
    }

    /**
     * 将下划线命名转换为驼峰命名。
     *
     * @param name 原始名称（如 用户_名称）
     * @return 驼峰命名（如 用户名）
     */
    private static String toCamelCase(String name) {
        if (StringUtils.isEmpty(name)) {
            return name;
        }
        StringBuilder sb = new StringBuilder(name.length());
        boolean upperNext = false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '_') {
                upperNext = true;
            } else if (upperNext) {
                sb.append(Character.toUpperCase(c));
                upperNext = false;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * 绑定参数到预编译语句，索引从 1 开始。
     *
     * @param ps     预编译语句
     * @param params 参数数组
     * @throws SQLException 绑定失败
     */
    private static void bindParams(PreparedStatement ps, Object... params) throws SQLException {
        if (params == null) {
            return;
        }
        for (int i = 0; i < params.length; i++) {
            ps.setObject(i + 1, params[i]);
        }
    }
}
