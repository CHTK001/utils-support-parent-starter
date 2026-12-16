package com.chua.sonnetdb.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.converter.Converter;
import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.dialect.Pagination;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.engine.executor.SqlExecutor;
import com.chua.common.support.lang.datasource.engine.wrapper.DeleteSql;
import com.chua.common.support.lang.datasource.engine.wrapper.LambdaQueryWrapper;
import com.chua.common.support.lang.datasource.engine.wrapper.QuerySql;
import com.chua.common.support.lang.datasource.engine.wrapper.UpdateSql;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.datasource.support.engine.AbstractEngine;
import com.chua.datasource.support.engine.EntityFieldMapper;
import com.chua.sonnetdb.support.client.SonnetdbClient;
import com.chua.sonnetdb.support.client.SonnetdbSettings;
import com.chua.sonnetdb.support.client.SonnetdbSqlResult;
import lombok.extern.slf4j.Slf4j;

import java.lang.reflect.Field;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.TemporalAccessor;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SonnetDB 数据源引擎（{@link Engine} SPI，别名 {@code sonnetdb}）。
 *
 * <p>SonnetDB 是单节点多模型数据库，应用侧通过 HTTP 数据面访问：</p>
 * <ul>
 *   <li><b>查询 / 写入 / DDL</b>：统一经 {@code POST /v1/db/{db}/sql}（NDJSON 流），
 *       由 {@link SonnetdbClient} 执行并解析；</li>
 *   <li><b>时序批量写入</b>：可选走 InfluxDB 兼容的行协议
 *       {@link SonnetdbClient#writeLineProtocol(String, String)}；</li>
 *   <li><b>实体 ORM</b>：{@code query(Class)} 生成 {@code SELECT *}，按列名映射实体；
 *       {@code insert / store / update / delete} 生成真实 DML，不做内存旁路。</li>
 * </ul>
 *
 * <h2>连接注册</h2>
 * <pre>{@code
 * SonnetdbEngine engine = (SonnetdbEngine) Engine.create("sonnetdb");
 * // 方式一：连接配置（推荐，可带 token / Basic / 超时）
 * engine.addDataSource("default", SonnetdbSettings.of("http://127.0.0.1:5080", "metrics", token));
 * // 方式二：数据源封装，地址可带库路径（http://host:5080/metrics）或 ?token=
 * engine.addDataSource("default", dataSource);
 * }</pre>
 *
 * <h2>SQL 口径</h2>
 * <p>服务端线协议只接受 SQL 字符串，{@code ?} 占位在客户端按字面量安全内联（单引号转义）；
 * 语句里的字符串字面量若包含 {@code ?} 会被误当占位，属已知限制。表名与列名取实体注解或
 * 驼峰转下划线，不额外加引号（SonnetDB 未加引号的标识符大小写不敏感）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("sonnetdb")
public class SonnetdbEngine extends AbstractEngine {

    /**
     * HTTP 客户端（默认数据源）
     */
    private volatile SonnetdbClient client;

    /**
     * 创建一个未注册数据源的引擎；调用方需先 {@code addDataSource}。
     */
    public SonnetdbEngine() {
    }

    /**
     * 以连接配置创建引擎并注册默认数据源。
     *
     * @param settings 连接配置
     */
    public SonnetdbEngine(SonnetdbSettings settings) {
        addDataSource("default", settings);
    }

    /**
     * 注册数据源。
     *
     * @param name     数据源名称
     * @param settings 连接配置
     * @return this
     */
    public SonnetdbEngine addDataSource(String name, SonnetdbSettings settings) {
        ensureOpen("注册数据源 " + name);
        if (StringUtils.isBlank(name)) {
            throw new IllegalArgumentException("数据源名称不能为空");
        }
        if (settings == null) {
            throw new IllegalArgumentException("SonnetDB 连接配置不能为空");
        }
        if (!settings.isConfigured()) {
            throw new IllegalArgumentException("SonnetDB 服务端地址不能为空");
        }
        closeClient();
        this.client = SonnetdbClient.of(settings);
        // 交回父类登记，保证 getDataSource()/getDefaultDataSourceName()/close() 一致
        super.addDataSource(name, new SonnetdbDataSource(name, settings));
        log.info("[SonnetDB] 注册数据源 name={} url={} database={} 可用={}",
                name, settings.url(), settings.database(), client.isConfigured());
        return this;
    }

    /**
     * 注册数据源：底层源必须是 SonnetDB HTTP 地址字符串。
     *
     * <p>地址形如 {@code http://127.0.0.1:5080/metrics}（路径首段为库名），
     * 也可用 {@code ?token=xxx} 传 Bearer token；用户名 / 密码取自封装，走 HTTP Basic。</p>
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
            throw new IllegalArgumentException("SonnetDB 数据源不能为空");
        }
        Object source = dataSource.getSource();
        if (!(source instanceof CharSequence chars)) {
            throw new IllegalArgumentException("SonnetdbEngine 仅支持 SonnetDB HTTP 地址字符串，实际为: "
                    + (source == null ? "null" : source.getClass().getName()));
        }
        addDataSource(name, toSettings(chars.toString(), dataSource));
        return this;
    }

    /**
     * 是否已配置可用连接。
     *
     * @return 已配置且未关闭返回 true
     */
    public boolean isAvailable() {
        SonnetdbClient current = client;
        return current != null && current.isConfigured() && !isClosed();
    }

    /**
     * 存活检查（{@code GET /healthz/live}）。
     *
     * <p>只表示进程与 HTTP 管线有响应，不代表库已初始化或依赖就绪。</p>
     *
     * @return 2xx 返回 true
     */
    public boolean ping() {
        SonnetdbClient current = client;
        return current != null && current.ping();
    }

    /**
     * 建库（SonnetDB 必须先有库才能执行数据面 SQL）。
     *
     * @param database 数据库名
     * @return true 本次新建；false 已存在
     */
    public boolean createDatabase(String database) {
        return requireClient().createDatabase(database);
    }

    /**
     * 以行协议写入时序数据（InfluxDB 兼容 {@code POST /write}）。
     *
     * @param lines     行协议文本，每行自带 measurement
     * @param precision 时间戳精度（n/u/ms/s），null 用服务端缺省 ns
     * @return this
     */
    public SonnetdbEngine writeLineProtocol(String lines, String precision) {
        requireClient().writeLineProtocol(lines, precision);
        return this;
    }

    // ==================== 查询 ====================

    /**
     * 读取实体表并按 WHERE 过滤；分页参数由父类下推。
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
            throw new IllegalArgumentException("SonnetDB 查询缺少实体类型");
        }
        String table = requireTable(entityClass);
        StringBuilder sql = new StringBuilder("SELECT * FROM ").append(table);
        if (StringUtils.isNotEmpty(where)) {
            sql.append(" WHERE ").append(bindLiterals(where, params));
        }
        appendPagination(sql, limit, offset);
        return mapRows(requireClient().sql(sql.toString()), entityClass);
    }

    /**
     * 把完整查询（投影 / WHERE / GROUP BY / ORDER BY / HAVING / 分页）下推到 SonnetDB 执行。
     *
     * <p>覆盖默认的「取全量再内存截取」，避免大表全量加载到 JVM：SonnetDB 支持
     * {@code LIMIT n OFFSET m} 与标准 {@code ORDER BY}。</p>
     *
     * @param sql 查询 SQL 信息
     * @param <T> 实体类型
     * @return 实体列表
     */
    @Override
    protected <T> List<T> executeQueryFull(QuerySql<T> sql) {
        if (sql == null) {
            throw new IllegalArgumentException("查询条件不能为空");
        }
        StringBuilder ql = new StringBuilder("SELECT ");
        if (sql.hasSelect()) {
            ql.append(String.join(", ", sql.selectColumns()));
        } else {
            ql.append('*');
        }
        ql.append(" FROM ").append(requireTable(sql.entityClass()));
        if (sql.hasWhere()) {
            Object[] params = sql.params() == null ? new Object[0] : sql.params().toArray(new Object[0]);
            ql.append(" WHERE ").append(bindLiterals(sql.whereClause(), params));
        }
        if (StringUtils.isNotEmpty(sql.groupByColumn())) {
            ql.append(" GROUP BY ").append(sql.groupByColumn());
        }
        if (StringUtils.isNotEmpty(sql.havingClause())) {
            Object[] params = sql.havingParams() == null ? new Object[0] : sql.havingParams().toArray(new Object[0]);
            ql.append(" HAVING ").append(bindLiterals(sql.havingClause(), params));
        }
        List<String> orderBys = sql.orderBys();
        if (orderBys != null && !orderBys.isEmpty()) {
            ql.append(" ORDER BY ").append(String.join(", ", orderBys));
        }
        appendPagination(ql, sql.limit(), sql.offset());
        return mapRows(requireClient().sql(ql.toString()), sql.entityClass());
    }

    /**
     * 物理分页：SonnetDB 支持 {@code SELECT COUNT(*)} 与 {@code LIMIT / OFFSET}。
     *
     * @param entityClass 实体类
     * @return 恒为 true
     */
    @Override
    protected boolean supportsNativePaging(Class<?> entityClass) {
        return true;
    }

    /**
     * 统计命中行数（{@code SELECT COUNT(*) AS total}）。
     *
     * @param wrapper 查询包装器（不含分页参数）
     * @param <T>     实体类型
     * @return 总行数
     */
    @Override
    protected <T> long executeCount(LambdaQueryWrapper<T> wrapper) {
        if (wrapper == null) {
            throw new IllegalArgumentException("统计条件不能为空");
        }
        QuerySql<T> sql = wrapper.buildSql();
        StringBuilder ql = new StringBuilder("SELECT COUNT(*) AS total FROM ")
                .append(requireTable(sql.entityClass()));
        if (StringUtils.isNotEmpty(sql.whereClause())) {
            Object[] params = sql.params() == null ? new Object[0] : sql.params().toArray(new Object[0]);
            ql.append(" WHERE ").append(bindLiterals(sql.whereClause(), params));
        }
        List<Map<String, Object>> rows = requireClient().query(ql.toString());
        if (rows.isEmpty() || rows.get(0).isEmpty()) {
            return 0L;
        }
        Object value = rows.get(0).values().iterator().next();
        Long total = value == null ? null : Converter.convertIfNecessary(value, Long.class);
        return total == null ? 0L : total;
    }

    // ==================== 写入 ====================

    /**
     * 把实体列表真实写入指定表（生成多行 {@code INSERT}）。
     *
     * <p>{@code name} 即目标表名；列名取实体注解或驼峰转下划线。
     * 不做内存旁路存储，写入失败直接抛出。</p>
     *
     * @param name 目标表名
     * @param data 实体列表
     * @param <T>  实体类型
     * @return this
     */
    @Override
    public <T> Engine store(String name, List<T> data) {
        ensureOpen("写入表 " + name);
        if (data == null) {
            throw new IllegalArgumentException("SonnetDB 写入数据不能为 null");
        }
        if (data.isEmpty()) {
            return this;
        }
        String table = SqlName.checkSimple(name, "表名");
        List<Map<String, Object>> rows = Wraps.list(data.size());
        for (T item : data) {
            if (item == null) {
                throw new IllegalArgumentException("SonnetDB 写入数据存在 null 行");
            }
            rows.add(entityRow(item));
        }
        executeInsertToTable(table, rows);
        return this;
    }

    /**
     * 实体摊平为「列名 → 值」：注解列名原样保留，未标注时驼峰转下划线。
     *
     * @param entity 实体实例
     * @return 列值映射（按声明顺序）
     */
    @Override
    protected Map<String, Object> entityRow(Object entity) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (Field field : EntityFieldMapper.persistentFields(entity.getClass())) {
            row.put(columnOf(field), ReflectUtils.getField(entity, field.getName()));
        }
        if (row.isEmpty()) {
            throw new IllegalArgumentException("实体无可持久化字段: " + entity.getClass().getName());
        }
        return row;
    }

    /**
     * 执行 UPDATE（SonnetDB 关系表支持 {@code UPDATE ... SET ... WHERE ...}）。
     *
     * @param sql 更新语句信息
     * @param <T> 实体类型
     * @return 受影响行数
     */
    @Override
    public <T> int executeUpdate(UpdateSql<T> sql) {
        if (sql == null || !sql.hasSet()) {
            throw new IllegalArgumentException("UPDATE 缺少 SET 子句");
        }
        StringBuilder ql = new StringBuilder("UPDATE ")
                .append(SqlName.checkSimple(getTableName(sql.entityClass()), "表名"))
                .append(" SET ").append(sql.setClause());
        if (sql.hasWhere()) {
            ql.append(" WHERE ").append(sql.whereClause());
        }
        Object[] params = sql.params() == null ? new Object[0] : sql.params().toArray(new Object[0]);
        return interceptUpdate(sql.whereClause(), params, () -> requireClient().update(bindLiterals(ql.toString(), params)));
    }

    /**
     * 执行 DELETE。
     *
     * @param sql 删除语句信息
     * @param <T> 实体类型
     * @return 受影响行数
     */
    @Override
    public <T> int executeDelete(DeleteSql<T> sql) {
        if (sql == null) {
            throw new IllegalArgumentException("删除条件不能为空");
        }
        StringBuilder ql = new StringBuilder("DELETE FROM ")
                .append(SqlName.checkSimple(getTableName(sql.entityClass()), "表名"));
        if (sql.hasWhere()) {
            ql.append(" WHERE ").append(sql.whereClause());
        }
        Object[] params = sql.params() == null ? new Object[0] : sql.params().toArray(new Object[0]);
        return interceptUpdate(sql.whereClause(), params, () -> requireClient().update(bindLiterals(ql.toString(), params)));
    }

    // ==================== SQL 执行器 ====================

    /**
     * 提供原生 SQL 执行器：查询/写入都走 {@code /v1/db/{db}/sql}。
     *
     * @return 执行器；未配置连接时为 null（能力声明与实际一致）
     */
    @Override
    public SqlExecutor getExecutor() {
        if (!isAvailable()) {
            return null;
        }
        return new SonnetdbSqlExecutor();
    }

    /**
     * 按名称取执行器：SonnetDB 只有一份连接，行为等同 {@link #getExecutor()}。
     *
     * @param dataSourceName 数据源名称
     * @return 执行器
     */
    @Override
    public SqlExecutor getExecutor(String dataSourceName) {
        return getExecutor();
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
     * 关闭引擎：释放 HTTP 客户端与数据源登记。
     */
    @Override
    public void close() {
        closeClient();
        super.close();
    }

    // ==================== 工具 ====================

    /**
     * 基于 HTTP 数据面的原生 SQL 执行器。
     */
    private final class SonnetdbSqlExecutor implements SqlExecutor {

        @Override
        public List<Map<String, Object>> query(String sql, Object... params) {
            return requireClient().query(bindLiterals(requireSql(sql), params));
        }

        @Override
        public <T> List<T> query(String sql, Class<T> rowType, Object... params) {
            if (rowType == null) {
                throw new IllegalArgumentException("rowType 不能为空");
            }
            return mapRows(requireClient().sql(bindLiterals(requireSql(sql), params)), rowType);
        }

        @Override
        public List<Map<String, Object>> queryPage(String sql, Pagination pagination, Object... params) {
            if (pagination == null) {
                throw new IllegalArgumentException("分页参数不能为空");
            }
            String statement = bindLiterals(requireSql(sql), params);
            StringBuilder ql = new StringBuilder(statement);
            appendPagination(ql, pagination.getLimit(), pagination.getOffset());
            return requireClient().query(ql.toString());
        }

        @Override
        public int execute(String sql, Object... params) {
            return requireClient().update(bindLiterals(requireSql(sql), params));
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
     * 把结果行映射为实体列表。
     *
     * @param result      执行结果
     * @param entityClass 实体类型
     * @param <T>         实体类型
     * @return 实体列表
     */
    private static <T> List<T> mapRows(SonnetdbSqlResult result, Class<T> entityClass) {
        List<T> out = Wraps.list(result.rows().size());
        for (List<Object> row : result.rows()) {
            out.add(EntityFieldMapper.toEntity(toRowMap(result.columns(), row), entityClass));
        }
        return out;
    }

    /**
     * 列名 + 行值组成「列名 → 值」映射。
     *
     * @param columns 列名
     * @param row     行值
     * @return 行映射
     */
    private static Map<String, Object> toRowMap(List<String> columns, List<Object> row) {
        Map<String, Object> map = new LinkedHashMap<>(columns.size() * 2);
        for (int i = 0; i < columns.size(); i++) {
            map.put(columns.get(i), i < row.size() ? row.get(i) : null);
        }
        return map;
    }

    /**
     * 追加分页子句：{@code LIMIT n [OFFSET m]}。
     *
     * @param sql    语句缓冲
     * @param limit  行数上限，≤0 不限
     * @param offset 跳过行数，≤0 不跳过
     */
    private static void appendPagination(StringBuilder sql, int limit, int offset) {
        int safeLimit = Math.max(limit, 0);
        int safeOffset = Math.max(offset, 0);
        if (safeLimit > 0) {
            sql.append(" LIMIT ").append(safeLimit);
        }
        if (safeOffset > 0) {
            sql.append(" OFFSET ").append(safeOffset);
        }
    }

    /**
     * 把 {@code ?} 占位按顺序替换为 SQL 字面量。
     *
     * <p>SonnetDB 线协议只接受 SQL 字符串（无服务端参数绑定），与服务端 ADO 远程模式一致：
     * 参数在客户端安全转字面量后发送。</p>
     *
     * @param sql  语句
     * @param args 参数
     * @return 内联后的语句
     */
    private static String bindLiterals(String sql, Object[] args) {
        if (StringUtils.isEmpty(sql) || args == null || args.length == 0) {
            return sql;
        }
        StringBuilder out = new StringBuilder(sql.length() + args.length * 8);
        int index = 0;
        for (int i = 0; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (ch == '?' && index < args.length) {
                out.append(toLiteral(args[index++]));
            } else {
                out.append(ch);
            }
        }
        return out.toString();
    }

    /**
     * 值转 SQL 字面量：数值/布尔原样、时间转毫秒、二进制转 Base64、字符串单引号转义。
     *
     * @param value 值
     * @return 字面量
     */
    private static String toLiteral(Object value) {
        if (value == null) {
            return "NULL";
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        if (value instanceof Date date) {
            return Long.toString(date.getTime());
        }
        if (value instanceof Instant instant) {
            return Long.toString(instant.toEpochMilli());
        }
        if (value instanceof byte[] bytes) {
            return quote(Base64.getEncoder().encodeToString(bytes));
        }
        if (value instanceof Enum<?> enumValue) {
            return quote(enumValue.name());
        }
        if (value instanceof TemporalAccessor) {
            return quote(value.toString());
        }
        return quote(String.valueOf(value));
    }

    /**
     * 字符串加单引号并转义内部单引号。
     *
     * @param text 原文
     * @return SQL 字符串字面量
     */
    private static String quote(String text) {
        return '\'' + text.replace("'", "''") + '\'';
    }

    /**
     * 校验语句非空。
     *
     * @param sql SQL 语句
     * @return 去空白后的语句
     */
    private static String requireSql(String sql) {
        if (StringUtils.isBlank(sql)) {
            throw new IllegalArgumentException("SQL 语句不能为空");
        }
        return sql.trim();
    }

    /**
     * 解析实体对应的表名并做标识符白名单校验。
     *
     * @param entityClass 实体类
     * @return 表名
     */
    private String requireTable(Class<?> entityClass) {
        return SqlName.checkSimple(getTableName(entityClass), "表名");
    }

    /**
     * 取字段对应列名：注解列名优先，未标注时驼峰转下划线。
     *
     * @param field 字段
     * @return 列名
     */
    private static String columnOf(Field field) {
        String annotated = EntityFieldMapper.columnOf(field);
        if (!annotated.equals(field.getName())) {
            return annotated;
        }
        return camelToSnake(field.getName());
    }

    /**
     * 驼峰转下划线小写。
     *
     * @param name 原始名
     * @return 下划线命名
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
     * 从数据源封装构造连接配置：地址路径首段为库名，{@code ?token=} 为 Bearer token。
     *
     * @param raw  地址字符串
     * @param data 数据源封装
     * @return 连接配置
     */
    private static SonnetdbSettings toSettings(String raw, EngineDataSource<?> data) {
        String normalized = SonnetdbSettings.normalizeUrl(raw);
        if (normalized == null) {
            throw new IllegalArgumentException("SonnetDB 数据源地址不能为空");
        }
        String base = cutQuery(normalized);
        String database = StringUtils.isNotBlank(data.database())
                ? data.database() : SonnetdbSettings.pathDatabase(base);
        String token = queryParam(normalized, "token");
        return new SonnetdbSettings(SonnetdbSettings.stripPath(base), database, token,
                data.username(), data.password(), null, null);
    }

    /**
     * 去掉地址的查询串与片段。
     *
     * @param url 地址
     * @return 不含查询串的地址
     */
    private static String cutQuery(String url) {
        int query = url.indexOf('?');
        int fragment = url.indexOf('#');
        int cut = query < 0 ? fragment : (fragment < 0 ? query : Math.min(query, fragment));
        return cut < 0 ? url : url.substring(0, cut);
    }

    /**
     * 取查询参数值。
     *
     * @param url  地址
     * @param name 参数名
     * @return 解码后的值；不存在返回 null
     */
    private static String queryParam(String url, String name) {
        int query = url.indexOf('?');
        if (query < 0 || query + 1 >= url.length()) {
            return null;
        }
        String raw = url.substring(query + 1);
        int fragment = raw.indexOf('#');
        if (fragment >= 0) {
            raw = raw.substring(0, fragment);
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            String key = eq < 0 ? pair : pair.substring(0, eq);
            if (!name.equals(key)) {
                continue;
            }
            String value = eq < 0 ? "" : pair.substring(eq + 1);
            return StringUtils.isBlank(value) ? null : URLDecoder.decode(value, StandardCharsets.UTF_8);
        }
        return null;
    }

    /**
     * 取客户端，未配置时显式报错。
     *
     * @return 客户端
     */
    private SonnetdbClient requireClient() {
        SonnetdbClient current = client;
        if (current == null || !current.isConfigured() || isClosed()) {
            throw new IllegalStateException("SonnetDB 未配置可用连接（先 addDataSource）");
        }
        return current;
    }

    /**
     * 关闭客户端（重建数据源时先调用）。
     */
    private void closeClient() {
        SonnetdbClient current = this.client;
        this.client = null;
        if (current != null) {
            current.close();
        }
    }

    /**
     * SonnetDB 数据源封装：只承载地址与凭据，客户端由引擎统一持有。
     */
    private static final class SonnetdbDataSource implements EngineDataSource<String> {

        /**
         * 数据源名称
         */
        private final String name;

        /**
         * 连接配置
         */
        private final SonnetdbSettings settings;

        /**
         * 构造数据源封装。
         *
         * @param name     名称
         * @param settings 连接配置
         */
        SonnetdbDataSource(String name, SonnetdbSettings settings) {
            this.name = name;
            this.settings = settings;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public String getSource() {
            return settings.url();
        }

        @Override
        public EngineDataSource<String> setSource(Object source) {
            throw new UnsupportedOperationException("运行期不支持替换 SonnetDB 数据源，请重新 addDataSource");
        }

        @Override
        public Dialect getDialect() {
            return null;
        }

        @Override
        public EngineDataSource<String> setDialect(Dialect dialect) {
            return this;
        }

        @Override
        public String url() {
            return settings.url();
        }

        @Override
        public String username() {
            return settings.username();
        }

        @Override
        public String password() {
            return settings.password();
        }

        @Override
        public String database() {
            return settings.database();
        }
    }
}
