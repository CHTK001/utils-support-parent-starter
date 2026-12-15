package com.chua.http.support.jdbc;

import com.chua.http.support.engine.HttpDataParamterParser;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Locale;
import java.util.Properties;
import java.util.logging.Logger;

/**
 * HTTP JDBC 驱动：认领 `http://...`、`https://...`、`jdbc:http://...`、`jdbc:https://...` 四种地址。
 *
 * <p>通过 {@code META-INF/services/java.sql.Driver} 自动注册；
 * 也可显式 {@code DriverManager.registerDriver(new HttpDriver())} 或
 * {@code Class.forName("com.chua.http.support.jdbc.HttpDriver")} 触发静态注册。
 * 连接内部走自研 SQL-over-HTTP 协议，与 {@code HttpEngine} 共用同一通道。</p>
 */
public final class HttpDriver implements Driver {

    static {
        try {
            java.sql.DriverManager.registerDriver(new HttpDriver());
        } catch (SQLException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** 是否认领该地址。 */
    public static boolean accepts(String url) {
        if (url == null) {
            return false;
        }
        String lower = url.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("jdbc:http://") || lower.startsWith("jdbc:https://")
                || lower.startsWith("http://") || lower.startsWith("https://");
    }

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
        if (!accepts(url)) {
            return null;
        }
        try {
            HttpDataParamterParser.ParsedDataSource parsed = HttpDataSource.merge(url, info);
            return new HttpConnection(parsed);
        } catch (IllegalArgumentException e) {
            throw new SQLException(e.getMessage(), e);
        }
    }

    @Override
    public boolean acceptsURL(String url) {
        return accepts(url);
    }

    @Override
    public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) throws SQLException {
        DriverPropertyInfo user = new DriverPropertyInfo("user", info == null ? null : info.getProperty("user"));
        user.description = "HTTP 数据源用户名（x-oauth-token 头）";
        user.required = false;
        DriverPropertyInfo password = new DriverPropertyInfo("password", info == null ? null : info.getProperty("password"));
        password.description = "HTTP 数据源密码（Authorization Bearer）";
        password.required = false;
        password.choices = null;
        DriverPropertyInfo timeout = new DriverPropertyInfo("timeoutMs", info == null ? null : info.getProperty("timeoutMs"));
        timeout.description = "连接与请求超时（毫秒）";
        timeout.required = false;
        return new DriverPropertyInfo[]{user, password, timeout};
    }

    @Override
    public int getMajorVersion() {
        return 1;
    }

    @Override
    public int getMinorVersion() {
        return 0;
    }

    @Override
    public boolean jdbcCompliant() {
        return false;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        throw new SQLFeatureNotSupportedException("HTTP 驱动不支持父记录器");
    }
}
