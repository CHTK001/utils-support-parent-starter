package com.chua.http.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.dialect.Pagination;
import com.chua.common.support.lang.datasource.engine.executor.SqlExecutor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * HTTP SQL 执行器：实现 {@link SqlExecutor} 的查询/更新/分页/批量五方法。
 *
 * <p>执行链路固定为：参数解析（{@link HttpDataParamterParser}）→ 采集（{@link HttpDataCollector}）
 * → 传输（{@link HttpDataTransfer}）→ 响应解析（{@link HttpDataParser}）→ 格式转换（{@link HttpDataConverter}）。
 * 本类只做语句分发与分页包装，不直接发 HTTP、不解析信封。</p>
 */
public class HttpSqlExecutor implements SqlExecutor {

    private final HttpDataCollector collector;
    private final String dataSourceName;

    /**
     * 构造绑定指定数据源的执行器。
     *
     * @param collector 采集器（已绑定传输通道）
     * @param dataSourceName 数据源名称（仅用于错误定位）
     */
    public HttpSqlExecutor(HttpDataCollector collector, String dataSourceName) {
        this.collector = Objects.requireNonNull(collector, "collector 不能为 null");
        this.dataSourceName = dataSourceName;
    }

    @Override
    public List<Map<String, Object>> query(String sql, Object... params) {
        HttpDataParamterParser.ParsedSql parsed = HttpDataParamterParser.parseSql(sql, params);
        HttpDataParser.ParsedResult result = collector.collectQuery(parsed);
        return new ArrayList<>(result.rows());
    }

    @Override
    public <T> List<T> query(String sql, Class<T> rowType, Object... params) {
        HttpDataParser.ParsedResult result = collector.collectQuery(HttpDataParamterParser.parseSql(sql, params));
        List<T> out = Wraps.list();
        for (Map<String, Object> row : result.rows()) {
            out.add(HttpDataConverter.toEntity(row, rowType));
        }
        return out;
    }

    @Override
    public List<Map<String, Object>> queryPage(String sql, Pagination pagination, Object... params) {
        Objects.requireNonNull(pagination, "pagination 不能为 null");
        long total = count(sql, params);
        pagination.setTotal(total);
        String pageSql = sql.trim();
        int pageNum = Math.max(1, pagination.getPageNum());
        int pageSize = Math.max(1, pagination.getPageSize());
        int offset = (pageNum - 1) * pageSize;
        if (offset > 0 || pageSize > 0) {
            String upper = pageSql.toUpperCase();
            if (!upper.contains(" LIMIT ") && !upper.endsWith(" LIMIT")) {
                pageSql = pageSql + " LIMIT " + pageSize + " OFFSET " + offset;
            }
        }
        return query(pageSql, params);
    }

    @Override
    public int execute(String sql, Object... params) {
        return collector.collectUpdate(HttpDataParamterParser.parseSql(sql, params));
    }

    @Override
    public int[] batch(String sql, List<Object[]> batchParams) {
        if (batchParams == null || batchParams.isEmpty()) {
            return new int[0];
        }
        try {
            return collector.collectBatch(sql, batchParams);
        } catch (HttpDataParser.HttpDataException e) {
            throw new IllegalStateException("HTTP 批量执行失败: " + sql + " -> " + e.getMessage(), e);
        }
    }

    private long count(String sql, Object... params) {
        String countSql = "SELECT COUNT(*) AS c FROM (" + trimTrailingOrderBy(sql.trim()) + ") t";
        List<Map<String, Object>> rows = query(countSql, params);
        if (rows.isEmpty()) {
            return 0L;
        }
        Object v = rows.get(0).values().stream().findFirst().orElse(null);
        if (v instanceof Number n) {
            return n.longValue();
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

    private static String trimTrailingOrderBy(String sql) {
        String upper = sql.toUpperCase();
        int idx = upper.lastIndexOf(" ORDER BY ");
        if (idx < 0) {
            return sql;
        }
        // 只裁最外层尾部 ORDER BY；子查询内的 ORDER BY 不在尾部结构中，保留原样由服务端裁定
        String tail = sql.substring(idx + 1);
        if (tail.indexOf(')') >= 0) {
            return sql;
        }
        return sql.substring(0, idx).trim();
    }

    /** 绑定的数据源名称。 */
    public String dataSourceName() {
        return dataSourceName;
    }

    /** 仅供测试与诊断读取当前采集器是否仍可用的只读视图。 */
    public HttpDataCollector collector() {
        return collector;
    }
}
