package com.chua.http.support.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * HTTP 参数解析器：只负责入参解析与归一，不发网络请求、不做响应解析、不做实体映射。
 *
 * <p>输入包括 `jdbcUrl`、`DataSourceOptions`、SQL 模板与绑定值、分页与采集条件；
 * 输出统一的 {@link ParsedParams}，供采集与传输层直接消费。</p>
 */
public final class HttpDataParamterParser {

    private HttpDataParamterParser() {
    }

    /**
     * 解析后的 HTTP 数据源参数。
     *
     * @param baseUrl 规范化后的 HTTP 基址（不带尾斜杠）
     * @param database URL 路径中的库名（可空）
     * @param username 用户名（可空）
     * @param password 密码（可空）
     * @param query URL 查询参数（不可变）
     * @param timeoutMs 连接与请求超时（毫秒）
     */
    public record ParsedDataSource(
            String baseUrl,
            String database,
            String username,
            String password,
            Map<String, String> query,
            int timeoutMs
    ) {
        public ParsedDataSource {
            Objects.requireNonNull(baseUrl, "baseUrl 不能为 null");
            query = query == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(query));
        }
    }

    /**
     * 解析后的 SQL 执行参数。
     *
     * @param sql SQL 模板（保留 `?` 占位符）
     * @param params 按顺序的绑定值（可含 null）
     * @param kind QUERY / UPDATE / BATCH
     */
    public record ParsedSql(String sql, List<Object> params, Kind kind) {
        public enum Kind { QUERY, UPDATE, BATCH }

        public ParsedSql {
            Objects.requireNonNull(sql, "sql 不能为 null");
            params = params == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(params));
            kind = kind == null ? classify(sql) : kind;
        }
    }

    /**
     * 解析 HTTP / JDBC HTTP 地址。
     *
     * <p>支持 `http://host:port/db`、`https://...`、`jdbc:http://...`、`jdbc:https://...` 四种形态。
     * 数据库名取路径第一段；查询参数原样保留，`timeout`/`connectTimeout`/`socketTimeout` 会被读取为超时。</p>
     *
     * @param jdbcUrl 原始连接串
     * @param username 显式用户名（null 时取 URL 参数 `user`）
     * @param password 显式密码（null 时取 URL 参数 `password`）
     * @return 解析结果
     */
    public static ParsedDataSource parseDataSource(String jdbcUrl, String username, String password) {
        Objects.requireNonNull(jdbcUrl, "jdbcUrl 不能为 null");
        String raw = jdbcUrl.trim();
        String lower = raw.toLowerCase(Locale.ROOT);
        String httpUrl;
        if (lower.startsWith("jdbc:http://") || lower.startsWith("jdbc:https://")) {
            httpUrl = raw.substring("jdbc:".length());
        } else if (lower.startsWith("http://") || lower.startsWith("https://")) {
            httpUrl = raw;
        } else {
            throw new IllegalArgumentException("HTTP 数据源仅支持 http/https 或 jdbc:http/jdbc:https 地址: " + jdbcUrl);
        }

        int schemeEnd = httpUrl.indexOf("://");
        if (schemeEnd <= 0) {
            throw new IllegalArgumentException("HTTP 数据源地址缺少 scheme: " + jdbcUrl);
        }
        String scheme = httpUrl.substring(0, schemeEnd).toLowerCase(Locale.ROOT);
        String rest = httpUrl.substring(schemeEnd + 3);
        if (rest.isEmpty()) {
            throw new IllegalArgumentException("HTTP 数据源地址缺少 host: " + jdbcUrl);
        }

        String queryString = "";
        int q = rest.indexOf('?');
        if (q >= 0) {
            queryString = rest.substring(q + 1);
            rest = rest.substring(0, q);
        }
        String database = "";
        String authority = rest;
        int slash = rest.indexOf('/');
        if (slash >= 0) {
            authority = rest.substring(0, slash);
            String path = rest.substring(slash + 1);
            int next = path.indexOf('/');
            database = next >= 0 ? path.substring(0, next) : path;
        }
        if (authority.isEmpty()) {
            throw new IllegalArgumentException("HTTP 数据源地址缺少 host: " + jdbcUrl);
        }

        Map<String, String> query = parseQuery(queryString);
        String user = username != null ? username : firstNonBlank(query.get("user"), query.get("username"));
        String pass = password != null ? password : query.get("password");
        int timeoutMs = parseTimeout(query);
        String baseUrl = scheme + "://" + authority;
        return new ParsedDataSource(baseUrl, database == null ? "" : database, user, pass, query, timeoutMs);
    }

    /**
     * 解析 SQL 与绑定参数，并按首个关键字分类。
     *
     * @param sql SQL 模板
     * @param params 绑定值（可空）
     * @return 解析结果
     */
    public static ParsedSql parseSql(String sql, Object... params) {
        Objects.requireNonNull(sql, "sql 不能为 null");
        List<Object> values = new ArrayList<>();
        if (params != null) {
            Collections.addAll(values, params);
        }
        return new ParsedSql(sql.trim(), values, classify(sql));
    }

    /**
     * 按 SQL 首个有效关键字分类。
     */
    public static ParsedSql.Kind classify(String sql) {
        String s = sql == null ? "" : sql.trim();
        while (s.startsWith("(")) {
            s = s.substring(1).trim();
        }
        String head = s.length() > 12 ? s.substring(0, 12).toUpperCase(Locale.ROOT) : s.toUpperCase(Locale.ROOT);
        if (head.startsWith("SELECT") || head.startsWith("WITH") || head.startsWith("SHOW")
                || head.startsWith("DESCRIBE") || head.startsWith("EXPLAIN") || head.startsWith("PRAGMA")) {
            return ParsedSql.Kind.QUERY;
        }
        return ParsedSql.Kind.UPDATE;
    }

    /**
     * 解析查询字符串 `a=1&b=2` 为有序不可变映射（内部使用）。
     */
    static Map<String, String> parseQuery(String query) {
        Map<String, String> out = new LinkedHashMap<>();
        if (query == null || query.isEmpty()) {
            return out;
        }
        for (String part : query.split("&")) {
            if (part.isEmpty()) {
                continue;
            }
            int eq = part.indexOf('=');
            if (eq < 0) {
                out.put(decode(part), "");
            } else {
                out.put(decode(part.substring(0, eq)), decode(part.substring(eq + 1)));
            }
        }
        return out;
    }

    private static String decode(String s) {
        try {
            return java.net.URLDecoder.decode(s, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            return s;
        }
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a;
        }
        return b;
    }

    private static int parseTimeout(Map<String, String> query) {
        String[] keys = {"timeoutMs", "timeout", "connectTimeout", "socketTimeout"};
        for (String key : keys) {
            String v = query.get(key);
            if (v != null && !v.isBlank()) {
                try {
                    int n = Integer.parseInt(v.trim());
                    if (n > 0) {
                        return n;
                    }
                } catch (NumberFormatException ignored) {
                    // 非法超时参数按缺省处理，不把连接串错误放大成数据源装配失败
                }
            }
        }
        return 30_000;
    }
}
