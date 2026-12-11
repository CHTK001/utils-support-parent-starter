package com.chua.questdb.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.converter.Converter;
import com.chua.common.support.lang.datasource.dialect.Pagination;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.engine.executor.SqlExecutor;
import com.chua.common.support.lang.datasource.engine.wrapper.DeleteSql;
import com.chua.common.support.lang.datasource.engine.wrapper.UpdateSql;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.datasource.support.engine.AbstractEngine;
import com.chua.questdb.support.client.QuestdbHttpClient;
import com.chua.questdb.support.client.QuestdbWriter;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * QuestDB 数据源引擎（{@link Engine} SPI，别名 {@code questdb}）。
 *
 * <p>本模块此前只有时序引擎 {@link QuestdbSeriesEngine}，拿不到通用 {@code Engine}
 * （{@code Engine.create("questdb")} 返回 null）。本类补齐这条通道：</p>
 * <ul>
 *   <li><b>查询 / 删除</b>：走 HTTP {@code /exec}（{@link QuestdbHttpClient}），SQL 直接下推；</li>
 *   <li><b>写入</b>：走官方 ILP {@link QuestdbWriter}（{@link #store(String, List)} 与
 *       {@code insert} 都真实落库，不做内存旁路）；</li>
 *   <li><b>不支持 UPDATE</b>：QuestDB 时序表无 UPDATE 语义，显式抛
 *       {@link UnsupportedOperationException}（相同时间戳重写即为覆盖）。</li>
 * </ul>
 *
 * <h2>连接注册</h2>
 * <pre>{@code
 * QuestdbEngine engine = (QuestdbEngine) Engine.create("questdb");
 * // 方式一：数据源封装里给 url / username / password
 * engine.addDataSource("default", new EngineDataSource<String>() { ... });
 * // 方式二：便捷重载
 * engine.addDataSource("default", "http://127.0.0.1:9000", null, "admin", "secret");
 * }</pre>
 *
 * <h2>表与列名口径</h2>
 * 表名取实体的 {@code @TableName}，未标注时取类名驼峰转下划线；
 * 列名取字段驼峰转下划线，SQL 里的驼峰/大小写变体会被归一化回列名。
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("questdb")
public class QuestdbEngine extends AbstractEngine {

    /**
     * 缺省时间戳列名
     */
    private static final String DEFAULT_TIMESTAMP_COLUMN = "ts";

    /**
     * 实体字段映射缓存：类 -> (snake_大小写 列名 -> 字段)
     */
    private static final Map<Class<?>, Map<String, Field>> FIELD_CACHE = new ConcurrentHashMap<>();

    /**
     * HTTP 查询客户端（默认数据源）
     */
    private volatile QuestdbHttpClient httpClient;

    /**
     * ILP 写入器（默认数据源）
     */
    private volatile QuestdbWriter writer;

    /**
     * 时间戳列名（写入时取值）
     */
    private volatile String timestampColumn = DEFAULT_TIMESTAMP_COLUMN;

    /**
     * symbol 列名（取实体同名字段，未设置则不写 symbol）
     */
    private volatile String symbolColumn;

    /**
     * 设置写入使用的时间戳列。
     *
     * @param column 列名（null/空回落 {@code ts}）
     * @return this
     */
    public QuestdbEngine setTimestampColumn(String column) {
        this.timestampColumn = StringUtils.isBlank(column) ? DEFAULT_TIMESTAMP_COLUMN : column.trim();
        return this;
    }

    /**
     * 设置写入使用的 symbol 列（QuestDB 的 tag 列）。
     *
     * @param column 列名；null/空表示不写 symbol
     * @return this
     */
    public QuestdbEngine setSymbolColumn(String column) {
        this.symbolColumn = StringUtils.isBlank(column) ? null : column.trim();
        return this;
    }

    /**
     * 便捷注册数据源。
     *
     * @param name     数据源名称
     * @param url      QuestDB HTTP 地址（如 {@code http://127.0.0.1:9000}）
     * @param token    HTTP token（可空）
     * @param username 用户名（可空）
     * @param password 密码（可空）
     * @return this
     */
    public QuestdbEngine addDataSource(String name, String url, String token,
                                       String username, String password) {
        if (StringUtils.isBlank(name)) {
            throw new IllegalArgumentException("数据源名称不能为空");
        }
        register(name, url, token, username, password);
        return this;
    }

    /**
     * 注册数据源：底层源必须是 QuestDB HTTP 地址字符串，用户名/密码取自封装。
     *
     * @param name       数据源名称
     * @param dataSource 数据源封装
     * @param <T>        底层类型
     * @return this
     * @throws IllegalArgumentException 底层源不是字符串地址时抛出
     */
    @Override
    public <T> Engine addDataSource(String name, EngineDataSource<T> dataSource) {
        if (dataSource == null) {
            throw new IllegalArgumentException("QuestDB 数据源不能为空");
        }
        Object source = dataSource.getSource();
        String url;
        if (source instanceof CharSequence chars) {
            url = chars.toString();
        } else {
            throw new IllegalArgumentException("QuestdbEngine 仅支持 QuestDB HTTP 地址字符串，实际为: "
                    + (source == null ? "null" : source.getClass().getName()));
        }
        register(dataSource.name(), url, null, dataSource.username(), dataSource.password());
        return this;
    }

    /**
     * 登记数据源并重建客户端（同名替换时先关闭旧连接）。
     */
    private void register(String name, String url, String token, String username, String password) {
        closeClients();
        this.httpClient = new QuestdbHttpClient(url, token, username, password);
        this.writer = new QuestdbWriter(this.httpClient.address(), token, username, password);
        // 交回父类登记，保证 getDataSource()/getDefaultDataSourceName()/close() 一致
        super.addDataSource(name, new QuestdbDataSource(name, url));
        log.info("[QuestDB] 注册数据源 name={} url={} 可用={}", name, url, httpClient.isConfigured());
    }

    /**
     * 是否已配置可用连接。
     *
     * @return 可用返回 true
     */
    public boolean isAvailable() {
        QuestdbHttpClient current = httpClient;
        return current != null && current.isConfigured() && !isClosed();
    }

    // ==================== 查询（HTTP /exec） ====================

    /**
     * 读取整表并按 WHERE 过滤（排序/分页由父类传入的 limit/offset 下推）。
     *
     * @param where       条件子句（{@code ?} 占位）
     * @param params      占位参数
     * @param entityClass 实体类型
     * @param limit       行数上限，≤0 不限
     * @param offset      跳过行数，≤0 不跳过
     * @param <T>         实体类型
     * @return 实体列表
     */
    @Override
    protected <T> List<T> executeNewQuery(String where, Object[] params, Class<T> entityClass,
                                          int limit, int offset) {
        if (entityClass == null) {
            throw new IllegalArgumentException("QuestDB 查询缺少实体类型");
        }
        String table = getTableName(entityClass);
        StringBuilder sql = new StringBuilder("SELECT * FROM ").append(table);
        List<Object> args = Wraps.list();
        if (params != null) {
            args.addAll(Arrays.asList(params));
        }
        if (StringUtils.isNotEmpty(where)) {
            sql.append(" WHERE ").append(bindLiteral(normalizeColumns(where, entityClass), args.toArray()));
        }
        int safeLimit = limit > 0 ? limit : -1;
        if (safeLimit > 0) {
            sql.append(" LIMIT ").append(safeLimit);
        } else if (offset > 0) {
            // QuestDB 允许单独用 LIMIT -1 表达"不限行数"
            sql.append(" LIMIT -1");
        }
        if (offset > 0) {
            sql.append(" OFFSET ").append(offset);
        }
        return query(sql.toString(), entityClass);
    }

    /**
     * 执行 SELECT 并映射实体。
     *
     * @param sql         完整 SQL
     * @param entityClass 实体类型
     * @param <T>         实体类型
     * @return 实体列表
     */
    private <T> List<T> query(String sql, Class<T> entityClass) {
        QuestdbHttpClient current = requireHttp();
        // 表不存在是"空表"，不是故障
        JsonNode root = current.exec(sql, true);
        if (root == null) {
            return Wraps.list();
        }
        JsonNode columns = root.get("columns");
        JsonNode dataset = root.get("dataset");
        if (columns == null || dataset == null || !dataset.isArray()) {
            return Wraps.list();
        }
        Map<String, Field> fields = fieldsOf(entityClass);
        List<T> out = Wraps.list(dataset.size());
        for (JsonNode row : dataset) {
            T instance = ReflectUtils.instantiate(entityClass);
            if (instance == null) {
                throw new IllegalStateException("QuestDB 行映射失败，实体需具备无参构造: "
                        + entityClass.getName());
            }
            for (int i = 0; i < columns.size() && i < row.size(); i++) {
                String name = columns.get(i).path("name").asText(null);
                if (name == null) {
                    continue;
                }
                Field field = findField(fields, name);
                if (field == null) {
                    continue;
                }
                Object value = toJavaValue(row.get(i), field.getType());
                if (value != null && !ReflectUtils.setField(instance, field.getName(), value)) {
                    log.debug("[QuestDB] 列映射失败，已跳过: {}.{}", entityClass.getName(), field.getName());
                }
            }
            out.add(instance);
        }
        return out;
    }

    // ==================== 写入（ILP） ====================

    /**
     * 将实体列表真实写入 QuestDB（ILP，逐行 flush）。
     *
     * <p>内存旁路存储会造成「看似写入成功、进程退出即丢失」，本引擎不做。</p>
     *
     * @param name 存储名称（仅父类登记用，实际表名按实体推导）
     * @param data 实体列表
     * @param <T>  实体类型
     * @return this
     */
    @Override
    public <T> Engine store(String name, List<T> data) {
        if (data == null) {
            throw new IllegalArgumentException("QuestDB 写入数据不能为 null");
        }
        Class<?> clazz = null;
        for (Object item : data) {
            if (item != null) {
                clazz = item.getClass();
                break;
            }
        }
        if (clazz == null) {
            throw new IllegalArgumentException("空列表无法推断实体类型，无法写入 QuestDB");
        }
        String table = getTableName(clazz);
        Map<String, Field> fields = fieldsOf(clazz);
        QuestdbWriter current = requireWriter();
        String symbolValue = null;
        if (symbolColumn != null) {
            Field symbolField = findField(fields, symbolColumn);
            if (symbolField != null && !data.isEmpty() && data.get(0) != null) {
                Object raw = ReflectUtils.getField(data.get(0), symbolField.getName());
                symbolValue = raw == null ? null : String.valueOf(raw);
            }
        }
        for (Object item : data) {
            if (item == null) {
                throw new IllegalArgumentException("QuestDB 写入数据存在 null 行");
            }
            Map<String, Object> columns = Wraps.linkedMap();
            long timestamp = System.currentTimeMillis();
            for (Map.Entry<String, Field> entry : fields.entrySet()) {
                Object value = ReflectUtils.getField(item, entry.getValue().getName());
                if (entry.getKey().equalsIgnoreCase(timestampColumn)) {
                    if (value != null) {
                        timestamp = toEpochMillis(value, timestamp);
                    }
                    continue;
                }
                if (symbolColumn != null && entry.getKey().equalsIgnoreCase(symbolColumn)) {
                    continue;
                }
                if (value == null) {
                    continue;
                }
                columns.put(entry.getKey(), toIlpValue(value));
            }
            current.write(table, symbolColumn, symbolValue, columns, timestamp);
        }
        log.debug("[QuestDB] 写入 {} 行到 {}（按实体字段映射）", data.size(), table);
        return this;
    }

    /**
     * 不支持 UPDATE：QuestDB 时序表以「相同 tag + 时间戳重写」表达覆盖。
     *
     * @param sql 更新语句
     * @param <T> 实体类型
     * @return 永不返回
     * @throws UnsupportedOperationException 恒定抛出
     */
    @Override
    public <T> int executeUpdate(UpdateSql<T> sql) {
        throw new UnsupportedOperationException(
                "QuestDB 不支持 UPDATE；请以相同 symbol + 时间戳重新写入（ILP 覆盖语义）。");
    }

    /**
     * 执行真实 DELETE（QuestDB 支持 DELETE，需带条件）。
     *
     * @param sql 删除语句
     * @param <T> 实体类型
     * @return 受影响行数（QuestDB 不回报精确行数，成功返回 0）
     * @throws IllegalStateException 缺少 WHERE 条件或执行失败
     */
    @Override
    public <T> int executeDelete(DeleteSql<T> sql) {
        if (sql == null) {
            throw new IllegalArgumentException("删除条件不能为空");
        }
        String where = sql.whereClause();
        if (StringUtils.isEmpty(where)) {
            throw new IllegalStateException("DELETE 必须携带 WHERE 条件（QuestDB 拒绝整表删除）");
        }
        List<Object> args = sql.params() == null ? Wraps.list() : Wraps.list(sql.params());
        String statement = "DELETE FROM " + getTableName(sql.entityClass()) + " WHERE "
                + bindLiteral(normalizeColumns(where, sql.entityClass()), args.toArray());
        JsonNode root = requireHttp().exec(statement, true);
        if (root == null) {
            return 0;
        }
        // QuestDB 的 DELETE 不回传精确行数，如实返回 0 而不是伪造
        log.info("[QuestDB] DELETE 已提交: {}", statement);
        return 0;
    }

    // ==================== SQL 执行器 ====================

    /**
     * 提供原生 SQL 执行器：查询/更新都走 HTTP {@code /exec}。
     *
     * @return 执行器；未配置连接时为 null（能力声明与实际一致）
     */
    @Override
    public SqlExecutor getExecutor() {
        if (!isAvailable()) {
            return null;
        }
        return new QuestdbSqlExecutor();
    }

    /**
     * 是否支持原生语句。
     *
     * @return 已配置连接且未关闭时为 true
     */
    @Override
    public boolean supportsSql() {
        return isAvailable();
    }

    /**
     * 基于 HTTP /exec 的原生 SQL 执行器。
     */
    private final class QuestdbSqlExecutor implements SqlExecutor {

        @Override
        public List<Map<String, Object>> query(String sql, Object... params) {
            return queryRows(bindLiteral(requireSql(sql), toArgs(params)));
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
            String statement = requireSql(sql);
            int limit = pagination.getLimit();
            int offset = Math.max(pagination.getOffset(), 0);
            if (limit > 0) {
                statement = statement + " LIMIT " + limit;
            } else if (offset > 0) {
                statement = statement + " LIMIT -1";
            }
            if (offset > 0) {
                statement = statement + " OFFSET " + offset;
            }
            return queryRows(bindLiteral(statement, toArgs(params)));
        }

        @Override
        public int execute(String sql, Object... params) {
            String statement = bindLiteral(requireSql(sql), toArgs(params));
            // QuestDB 的 DML 不回传精确行数（/exec 只给 ddl 字段），成功返回 0，不编造行数
            requireHttp().exec(statement, true);
            return 0;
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
    }

    /**
     * 执行 SELECT 并返回列名 → 值。
     */
    private List<Map<String, Object>> queryRows(String sql) {
        JsonNode root = requireHttp().exec(sql, true);
        if (root == null) {
            return Wraps.list();
        }
        JsonNode columns = root.get("columns");
        JsonNode dataset = root.get("dataset");
        if (columns == null || dataset == null || !dataset.isArray()) {
            return Wraps.list();
        }
        List<Map<String, Object>> rows = Wraps.list(dataset.size());
        for (JsonNode row : dataset) {
            Map<String, Object> mapped = new LinkedHashMap<>();
            for (int i = 0; i < columns.size() && i < row.size(); i++) {
                String name = columns.get(i).path("name").asText(null);
                if (name != null) {
                    mapped.put(name, toJavaValue(row.get(i), Object.class));
                }
            }
            rows.add(mapped);
        }
        return rows;
    }

    // ==================== 工具 ====================

    /**
     * 把 {@code ?} 占位按顺序替换为 SQL 字面量（QuestDB HTTP /exec 是 GET 查询串，
     * 不支持服务端参数绑定；值一律转义后内联）。
     */
    private static String bindLiteral(String sql, Object[] args) {
        if (StringUtils.isEmpty(sql) || args == null || args.length == 0) {
            return sql;
        }
        StringBuilder out = new StringBuilder(sql.length() + args.length * 8);
        int argIndex = 0;
        for (int i = 0; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (ch == '?' && argIndex < args.length) {
                out.append(toLiteral(args[argIndex++]));
            } else {
                out.append(ch);
            }
        }
        return out.toString();
    }

    /**
     * 值转 SQL 字面量（数值原样、布尔小写、字符串单引号转义、时间 ISO、null 为 NULL）。
     */
    private static String toLiteral(Object value) {
        if (value == null) {
            return "NULL";
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        if (value instanceof Date date) {
            return '\'' + QuestdbHttpClient.toIso(date.getTime()) + '\'';
        }
        if (value instanceof Instant instant) {
            return '\'' + instant.toString() + '\'';
        }
        return '\'' + value.toString().replace("'", "''") + '\'';
    }

    /**
     * 归一化表达式中的列名（驼峰/大小写变体 → 实体真实列名）。
     */
    private static String normalizeColumns(String expr, Class<?> entityClass) {
        if (StringUtils.isEmpty(expr) || entityClass == null) {
            return expr;
        }
        List<String[]> rules = Wraps.list();
        for (Map.Entry<String, Field> entry : fieldsOf(entityClass).entrySet()) {
            String canonical = entry.getKey();
            addRule(rules, entry.getValue().getName(), canonical);
            addRule(rules, entry.getValue().getName().toLowerCase(Locale.ROOT), canonical);
            addRule(rules, canonical.replace("_", ""), canonical);
        }
        rules.sort((a, b) -> b[0].length() - a[0].length());
        String out = expr;
        for (String[] rule : rules) {
            out = out.replaceAll("(?<![\\w])" + Pattern.quote(rule[0]) + "(?![\\w])",
                    Matcher.quoteReplacement(rule[1]));
        }
        return out;
    }

    /**
     * 追加别名规则（去重、忽略同名词）。
     */
    private static void addRule(List<String[]> rules, String variant, String canonical) {
        if (StringUtils.isNotEmpty(variant) && !variant.equals(canonical)
                && rules.stream().noneMatch(rule -> rule[0].equals(variant))) {
            rules.add(new String[]{variant, canonical});
        }
    }

    /**
     * 实体字段映射（含父类，跳过 static/合成字段），列名 = 驼峰转下划线。
     */
    private static Map<String, Field> fieldsOf(Class<?> clazz) {
        if (clazz == null) {
            return Collections.emptyMap();
        }
        return FIELD_CACHE.computeIfAbsent(clazz, type -> {
            Map<String, Field> map = Wraps.linkedMap();
            for (Class<?> cur = type; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                for (Field field : cur.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) {
                        continue;
                    }
                    map.putIfAbsent(camelToSnake(field.getName()), field);
                }
            }
            return Collections.unmodifiableMap(map);
        });
    }

    /**
     * 按列名找字段：精确 → 去下划线小写宽松匹配。
     */
    private static Field findField(Map<String, Field> fields, String column) {
        Field exact = fields.get(column);
        if (exact != null) {
            return exact;
        }
        String target = stripUnderscoreLower(column);
        for (Map.Entry<String, Field> entry : fields.entrySet()) {
            if (stripUnderscoreLower(entry.getKey()).equals(target)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /**
     * 去下划线转小写（宽松比较键）。
     */
    private static String stripUnderscoreLower(String name) {
        return name == null ? "" : name.replace("_", "").toLowerCase(Locale.ROOT);
    }

    /**
     * 驼峰转 snake_大小写。
     */
    private static String camelToSnake(String name) {
        StringBuilder sb = new StringBuilder();
        for (char ch : name.toCharArray()) {
            if (Character.isUpperCase(ch)) {
                sb.append('_').append(Character.toLowerCase(ch));
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    /**
     * 写入值适配：Date 降为毫秒，枚举转名称，其余原样。
     */
    private static Object toIlpValue(Object value) {
        if (value instanceof Date date) {
            return date.getTime();
        }
        if (value instanceof Enum<?> enumValue) {
            return enumValue.name();
        }
        return value;
    }

    /**
     * JSON 值转 Java 值并按目标类型转换（时间戳字符串转毫秒）。
     */
    private static Object toJavaValue(JsonNode node, Class<?> type) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return Converter.convertIfNecessary(node.numberValue(), type);
        }
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        String text = node.asText();
        if (type == Date.class) {
            Long millis = parseIsoMillis(text);
            return millis == null ? null : new Date(millis);
        }
        if (type == Instant.class) {
            Long millis = parseIsoMillis(text);
            return millis == null ? null : Instant.ofEpochMilli(millis);
        }
        if (type == long.class || type == Long.class || type == int.class || type == Integer.class) {
            // QuestDB 的 TIMESTAMP 列以 ISO-8601 字符串返回：先转毫秒再落到数值字段
            Long millis = parseIsoMillis(text);
            if (millis != null) {
                return Converter.convertIfNecessary(millis, type);
            }
        }
        return Converter.convertIfNecessary(text, type);
    }

    /**
     * 解析 ISO-8601 时间串为毫秒；非时间串返回 null。
     */
    private static Long parseIsoMillis(String text) {
        if (StringUtils.isBlank(text) || !text.contains("T")) {
            return null;
        }
        try {
            return Instant.parse(text).toEpochMilli();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 任意值转毫秒时间戳。
     */
    private static long toEpochMillis(Object value, long fallback) {
        if (value instanceof Date date) {
            return date.getTime();
        }
        if (value instanceof Instant instant) {
            return instant.toEpochMilli();
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        Long millis = parseIsoMillis(String.valueOf(value));
        return millis == null ? fallback : millis;
    }

    /**
     * 行 Map 转实体。
     */
    private static <T> T toBean(Map<String, Object> row, Class<T> rowType) {
        T instance = ReflectUtils.instantiate(rowType);
        if (instance == null) {
            throw new IllegalStateException("QuestDB 行映射失败，实体需具备无参构造: " + rowType.getName());
        }
        Map<String, Field> fields = fieldsOf(rowType);
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            Field field = findField(fields, entry.getKey());
            if (field == null || entry.getValue() == null) {
                continue;
            }
            Object value = Converter.convertIfNecessary(entry.getValue(), field.getType());
            if (value != null) {
                ReflectUtils.setField(instance, field.getName(), value);
            }
        }
        return instance;
    }

    /**
     * 校验语句非空。
     */
    private static String requireSql(String sql) {
        if (StringUtils.isBlank(sql)) {
            throw new IllegalArgumentException("SQL 语句不能为空");
        }
        return sql.trim();
    }

    /**
     * 可变参数转数组。
     */
    private static Object[] toArgs(Object[] params) {
        return params == null ? new Object[0] : params;
    }

    /**
     * 取 HTTP 客户端，未配置时显式报错。
     */
    private QuestdbHttpClient requireHttp() {
        if (!isAvailable()) {
            throw new IllegalStateException("QuestDB 未配置可用连接（先 addDataSource）");
        }
        return httpClient;
    }

    /**
     * 取写入器，未配置时显式报错。
     */
    private QuestdbWriter requireWriter() {
        QuestdbWriter current = writer;
        if (!isAvailable() || current == null) {
            throw new IllegalStateException("QuestDB 未配置可用连接（先 addDataSource）");
        }
        return current;
    }

    /**
     * 关闭客户端（重建数据源时先调用）。
     */
    private void closeClients() {
        QuestdbHttpClient currentHttp = this.httpClient;
        QuestdbWriter currentWriter = this.writer;
        this.httpClient = null;
        this.writer = null;
        if (currentWriter != null) {
            currentWriter.close();
        }
        if (currentHttp != null) {
            currentHttp.close();
        }
    }

    /**
     * 关闭引擎：释放 HTTP 客户端与 ILP 写入器。
     */
    @Override
    public void close() {
        closeClients();
        super.close();
    }

    /**
     * QuestDB 数据源封装：只承载地址与凭据，客户端由引擎统一持有。
     */
    private static final class QuestdbDataSource implements EngineDataSource<String> {

        private final String name;
        private final String url;
        private final String username;
        private final String password;

        QuestdbDataSource(String name, String url) {
            this(name, url, null, null);
        }

        QuestdbDataSource(String name, String url, String username, String password) {
            this.name = name;
            this.url = url;
            this.username = username;
            this.password = password;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public String getSource() {
            return url;
        }

        @Override
        public EngineDataSource<String> setSource(Object source) {
            throw new UnsupportedOperationException("运行期不支持替换 QuestDB 数据源，请重新 addDataSource");
        }

        @Override
        public com.chua.common.support.lang.datasource.dialect.Dialect getDialect() {
            return null;
        }

        @Override
        public EngineDataSource<String> setDialect(com.chua.common.support.lang.datasource.dialect.Dialect dialect) {
            return this;
        }

        @Override
        public String url() {
            return url;
        }

        @Override
        public String username() {
            return username;
        }

        @Override
        public String password() {
            return password;
        }
    }
}