package com.chua.clickhouse.support.engine;

import com.chua.common.support.utils.StringUtils;

/**
 * ClickHouse 引擎的公共地址解析工具（{@link ClickHouseSeriesEngine} 与
 * {@link com.chua.clickhouse.support.collector.ClickHouseActiveCollector} 共用）。
 *
 * <p>只做一件事：把 {@code jdbc:clickhouse://host:port/db}、{@code http://host:port}、
 * {@code host:port} 三种写法归一到 {@code [host, port, database]}，供
 * {@link ClickHouseEngine#addDataSource(String, String, int, String, String, String)} 使用。
 * 解析逻辑只此一份，避免两处实现漂移。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class ClickHouseEngineSupport {

    /**
     * JDBC URL 前缀
     */
    private static final String JDBC_PREFIX = "jdbc:clickhouse://";

    /**
     * ClickHouse 默认 HTTP 端口
     */
    private static final int DEFAULT_PORT = 8123;

    /**
     * 工具类不允许实例化
     */
    private ClickHouseEngineSupport() {
    }

    /**
     * 从 JDBC/HTTP URL 解析 {@code [host, port, database]}。
     *
     * <p>端口缺省 8123；数据库取 URL 路径，缺省取 {@code database} 参数，再缺省 {@code default}。</p>
     *
     * @param url      连接地址
     * @param database 配置的数据库名（可空）
     * @return 三元组 [host, port(字符串), database]
     */
    public static String[] parseJdbcUrl(String url, String database) {
        String trimmed = url.trim();
        for (String prefix : new String[]{JDBC_PREFIX, "http://", "https://"}) {
            if (trimmed.startsWith(prefix)) {
                trimmed = trimmed.substring(prefix.length());
                break;
            }
        }
        // 去掉查询参数与路径
        int query = trimmed.indexOf('?');
        if (query >= 0) {
            trimmed = trimmed.substring(0, query);
        }
        String path = null;
        int slash = trimmed.indexOf('/');
        if (slash >= 0) {
            path = trimmed.substring(slash + 1);
            trimmed = trimmed.substring(0, slash);
        }
        String host = trimmed;
        int port = DEFAULT_PORT;
        int colon = trimmed.lastIndexOf(':');
        if (colon >= 0 && colon < trimmed.length() - 1) {
            String portText = trimmed.substring(colon + 1);
            if (portText.chars().allMatch(Character::isDigit)) {
                host = trimmed.substring(0, colon);
                port = Integer.parseInt(portText);
            }
        }
        String db = StringUtils.isNotBlank(path) ? path : database;
        if (StringUtils.isBlank(db)) {
            db = "default";
        }
        return new String[]{host, String.valueOf(port), db};
    }
}