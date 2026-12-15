package com.chua.http.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.dialect.Pagination;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.engine.executor.SqlExecutor;
import com.chua.common.support.lang.datasource.engine.wrapper.DeleteSql;
import com.chua.common.support.lang.datasource.engine.wrapper.JoinClause;
import com.chua.common.support.lang.datasource.engine.wrapper.LambdaQueryWrapper;
import com.chua.common.support.lang.datasource.engine.wrapper.QuerySql;
import com.chua.common.support.lang.datasource.engine.wrapper.UpdateSql;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.datasource.support.engine.AbstractEngine;
import com.chua.http.support.jdbc.HttpDataSource;
import com.chua.http.support.jdbc.HttpDriver;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * HTTP 数据源引擎门面：复用 {@link AbstractEngine} 的包装器、拦截器与插入渲染，
 * 把完整 SELECT / UPDATE / DELETE / COUNT 全部下推到 SQL-over-HTTP 网关执行。
 *
 * <p>五层分工固定为：{@link HttpDataParamterParser} 解析入参 → {@link HttpDataCollector}
 * 采集 → {@link HttpDataTransfer} 传输 → {@link HttpDataParser} 解析响应 →
 * {@link HttpDataConverter} 格式与实体转换。本类只做编排与 SQL 形状拼装，
 * 不直接发 HTTP、不解析信封、不做行值归一。</p>
 *
 * <p>数据源身份：{@link #addDataSource(String, String)} 接受
 * `http://host:port/db`、`https://...`、`jdbc:http://...`、`jdbc:https://...` 四种形态；
 * 同时提供 {@code java.sql.Driver} 适配（{@link HttpDriver} / {@link HttpDataSource}），
 * 与本引擎共用同一条执行通道。</p>
 */
@Spi("http")
public class HttpEngine extends AbstractEngine {

    private final Map<String, HttpSqlExecutor> executorCache = new ConcurrentHashMap<>();

    /**
     * 添加 HTTP 数据源（便捷重载：地址 + 账密）。
     *
     * @param name 数据源名称
     * @param jdbcUrl `http(s)://...` 或 `jdbc:http(s)://...`
     * @return 当前引擎
     */
    public Engine addDataSource(String name, String jdbcUrl) {
        return addDataSource(name, jdbcUrl, null, null);
    }

    /**
     * 添加 HTTP 数据源（便捷重载：地址 + 账密）。
     *
     * @param name 数据源名称
     * @param jdbcUrl `http(s)://...` 或 `jdbc:http(s)://...`
     * @param username 用户名（null 时取 URL 参数）
     * @param password 密码（null 时取 URL 参数）
     * @return 当前引擎
     */
    public Engine addDataSource(String name, String jdbcUrl, String username, String password) {
        Objects.requireNonNull(name, "name 不能为 null");
        Objects.requireNonNull(jdbcUrl, "jdbcUrl 不能为 null");
        HttpDataParamterParser.ParsedDataSource parsed =
                HttpDataParamterParser.parseDataSource(jdbcUrl, username, password);
        HttpEngineDataSource ds = new HttpEngineDataSource(name, parsed, Dialect.require("mysql"));
        return super.addDataSource(name, ds);
    }

    /**
     * 注册 JDBC 适配数据源：把 {@link HttpDataSource} 作为底层源登记，
     * 执行器仍走 HTTP 通道（底层源类型不同不影响 {@link #getExecutor(String)} 的绑定判定）。
     */
    public Engine addDataSource(String name, HttpDataSource dataSource) {
        Objects.requireNonNull(name, "name 不能为 null");
        Objects.requireNonNull(dataSource, "dataSource 不能为 null");
        if (!dataSource.url().startsWith("http")) {
            throw new IllegalArgumentException("HttpDataSource 地址必须以 http/https 开头（可带 jdbc: 前缀）: "
                    + dataSource.url());
        }
        HttpDataParamterParser.ParsedDataSource parsed = HttpDataParamterParser.parseDataSource(
                dataSource.url(), dataSource.username(), dataSource.password());
        HttpEngineDataSource ds = new HttpEngineDataSource(name, parsed, Dialect.require("mysql"));
        return super.addDataSource(name, ds);
    }

    /** 当前默认数据源的方言。 */
    private Dialect dialect() {
        String name = getDefaultDataSourceName();
        if (name == null) {
            return null;
        }
        EngineDataSource<?> ds = getDataSource(name);
        return ds != null ? ds.getDialect() : null;
    }

    /** 取指定数据源的采集器；非 HTTP 数据源返回 null。 */
    private HttpDataCollector collectorOf(String name) {
        EngineDataSource<?> ds = getDataSource(name);
        if (ds instanceof HttpEngineDataSource httpDs) {
            return new HttpDataCollector(httpDs.transfer());
        }
        return null;
    }

    /** 取默认数据源的采集器。 */
    private HttpDataCollector collector() {
        HttpDataCollector c = collectorOf(getDefaultDataSourceName());
        if (c == null) {
            throw new IllegalStateException("HTTP 数据源未配置或类型不匹配: " + getDefaultDataSourceName());
        }
        return c;
    }

    @Override
    public SqlExecutor getExecutor(String n) {
        HttpDataCollector collector = collectorOf(n);
        if (collector == null) {
            return null;
        }
        return executorCache.computeIfAbsent(n == null ? "" : n,
                key -> new HttpSqlExecutor(collector, n));
    }

    @Override
    public SqlExecutor getExecutor() {
        return getExecutor(getDefaultDataSourceName());
    }

    @Override
    public boolean supportsSql() {
        return getExecutor() != null;
    }

    @Override
    protected boolean supportsNativePaging(Class<?> entityClass) {
        // 内存存储中存在数据时回退内存分页，与 JdbcEngine 同口径（store 语义不被绕过）
        List<?> memoryData = getData(entityClass);
        if (memoryData != null && !memoryData.isEmpty()) {
            return false;
        }
        return collectorOf(getDefaultDataSourceName()) != null;
    }

    @Override
    protected <T> List<T> executeQueryFull(QuerySql<T> sql) {
        List<?> memoryData = getData(sql.entityClass());
        if (!sql.hasJoins() && memoryData != null && !memoryData.isEmpty()) {
            return super.executeQueryFull(sql);
        }
        String fullSql = buildSelectSql(sql, true);
        List<Object> params = mergedParams(sql, false);
        HttpDataParamterParser.ParsedSql parsed = HttpDataParamterParser.parseSql(
                fullSql, params.toArray(new Object[0]));
        HttpDataParser.ParsedResult result = collector().collectQuery(parsed);
        List<T> out = Wraps.list();
        for (Map<String, Object> row : result.rows()) {
            out.add(HttpDataConverter.toEntity(row, sql.entityClass()));
        }
        return out;
    }

    @Override
    protected <T> List<T> executeNewQuery(String where, Object[] params, Class<T> entityClass, int limit, int offset) {
        // 抽象基类要求：按 WHERE 片段拼完整 SELECT 下推；分页参数已在 executeQueryFull  handled，
        // 这里 limit/offset 仅在直接调用时生效（与 JdbcEngine 同口径）
        String tableName = resolveTableName(entityClass);
        StringBuilder sb = new StringBuilder("SELECT * FROM ").append(tableName);
        if (where != null && !where.isBlank()) {
            sb.append(" WHERE ").append(where);
        }
        if (limit > 0) {
            sb.append(" LIMIT ").append(limit).append(" OFFSET ").append(Math.max(offset, 0));
        }
        HttpDataParser.ParsedResult result = collector().collectQuery(
                HttpDataParamterParser.parseSql(sb.toString(), params == null ? new Object[0] : params));
        List<T> out = Wraps.list();
        for (Map<String, Object> row : result.rows()) {
            out.add(HttpDataConverter.toEntity(row, entityClass));
        }
        return out;
    }

    @Override
    protected <T> long executeCount(LambdaQueryWrapper<T> wrapper) {
        QuerySql<T> sql = wrapper.buildSql();
        String countSql;
        if (sql.hasJoins() && !sql.hasSelect() && !sql.hasGroupBy()) {
            countSql = buildSelectSql(sql, false, "COUNT(*)");
        } else {
            String baseSql = buildSelectSql(sql, false);
            countSql = "SELECT COUNT(*) FROM (" + baseSql + ") t_count";
        }
        List<Object> params = mergedParams(sql, false);
        HttpDataParser.ParsedResult result = collector().collectQuery(
                HttpDataParamterParser.parseSql(countSql, params.toArray(new Object[0])));
        if (result.rows().isEmpty()) {
            return 0L;
        }
        Object v = result.rows().get(0).values().stream().findFirst().orElse(null);
        if (v instanceof Number num) {
            return num.longValue();
        }
        if (v != null) {
            try {
                return Long.parseLong(String.valueOf(v));
            } catch (NumberFormatException ignored) {
                return 0L;
            }
        }
        return 0L;
    }

    @Override
    public <T> int executeUpdate(UpdateSql<T> sql) {
        String tableName = resolveTableName(sql.entityClass());
        StringBuilder sb = new StringBuilder("UPDATE ").append(tableName)
                .append(" SET ").append(sql.setClause());
        if (sql.hasWhere()) {
            sb.append(" WHERE ").append(sql.whereClause());
        }
        String updateSql = sb.toString();
        Object[] params = sql.params() == null ? new Object[0] : sql.params().toArray(new Object[0]);
        return interceptUpdate(sql.whereClause(), params, () ->
                collector().collectUpdate(HttpDataParamterParser.parseSql(updateSql, params)));
    }

    @Override
    public <T> int executeDelete(DeleteSql<T> sql) {
        String tableName = resolveTableName(sql.entityClass());
        StringBuilder sb = new StringBuilder("DELETE FROM ").append(tableName);
        if (sql.hasWhere()) {
            sb.append(" WHERE ").append(sql.whereClause());
        }
        String deleteSql = sb.toString();
        Object[] params = sql.params() == null ? new Object[0] : sql.params().toArray(new Object[0]);
        return interceptUpdate(sql.whereClause(), params, () ->
                collector().collectUpdate(HttpDataParamterParser.parseSql(deleteSql, params)));
    }

    @Override
    public int[] batchSql(String ql, List<Object[]> batchParams) {
        if (batchParams == null || batchParams.isEmpty()) {
            return new int[0];
        }
        Object[] first = batchParams.get(0) == null ? new Object[0] : batchParams.get(0);
        int[][] holder = new int[1][];
        interceptUpdate(ql, first, () -> {
            int[] r = collector().collectBatch(ql, batchParams);
            holder[0] = r;
            return r.length > 0 ? r[r.length - 1] : 0;
        });
        return holder[0];
    }

    /** 合并 WHERE + HAVING 参数（不含游标：HTTP 网关按页码分页，游标页由调用方自行拼谓词）。 */
    private <T> List<Object> mergedParams(QuerySql<T> sql, boolean includeCursor) {
        List<Object> all = Wraps.list(sql.params() == null ? List.of() : sql.params());
        if (sql.hasHaving() && sql.havingParams() != null) {
            all.addAll(sql.havingParams());
        }
        return all;
    }

    /** 按 QuerySql 拼完整 SELECT（与 JdbcEngine.buildSelectSql 同形状，仅去掉 keyset 分支）。 */
    private <T> String buildSelectSql(QuerySql<T> sql, boolean includeOrderAndPaging) {
        return buildSelectSql(sql, includeOrderAndPaging, null);
    }

    private <T> String buildSelectSql(QuerySql<T> sql, boolean includeOrderAndPaging, String projectionOverride) {
        String tableName = resolveTableName(sql.entityClass());
        StringBuilder sb = new StringBuilder("SELECT ");
        if (projectionOverride != null) {
            sb.append(projectionOverride);
        } else {
            List<String> columns = sql.selectColumns();
            if (columns != null && !columns.isEmpty()) {
                sb.append(String.join(", ", columns));
            } else if (sql.hasGroupBy()) {
                sb.append(sql.groupByColumn());
            } else {
                sb.append('*');
            }
        }
        sb.append(" FROM ").append(tableName);
        if (sql.joins() != null) {
            for (JoinClause join : sql.joins()) {
                sb.append(" ").append(join.joinType()).append(" JOIN ")
                        .append(join.renderTable()).append(" ON ").append(join.onCondition());
            }
        }
        if (sql.hasWhere()) {
            sb.append(" WHERE ").append(sql.whereClause());
        }
        if (sql.hasGroupBy()) {
            sb.append(" GROUP BY ").append(sql.groupByColumn());
        }
        if (sql.hasHaving()) {
            sb.append(" HAVING ").append(sql.havingClause());
        }
        String core = sb.toString();
        if (includeOrderAndPaging && sql.hasOrderBy()) {
            core = core + " ORDER BY " + String.join(", ", sql.orderBys());
        }
        if (includeOrderAndPaging && sql.limit() > 0) {
            core = wrapPagination(core, sql.limit(), sql.offset());
        }
        return core;
    }

    private String wrapPagination(String coreSql, int limit, int offset) {
        Dialect d = dialect();
        if (d == null || d.supportsLimit()) {
            return coreSql + " LIMIT " + limit + " OFFSET " + offset;
        }
        if (offset % limit == 0) {
            Pagination pagination = new Pagination()
                    .setPageNum(offset / limit + 1)
                    .setPageSize(limit);
            return d.processSql(coreSql, pagination);
        }
        throw new UnsupportedOperationException("当前方言（" + d.protocol()
                + "）不支持任意偏移分页，offset 必须是 limit 的整数倍: limit=" + limit + ", offset=" + offset);
    }
}
