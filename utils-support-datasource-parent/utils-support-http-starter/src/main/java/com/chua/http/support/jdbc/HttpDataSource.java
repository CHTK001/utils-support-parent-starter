package com.chua.http.support.jdbc;

import com.chua.http.support.engine.HttpDataParamterParser;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Objects;
import java.util.Properties;
import java.util.logging.Logger;

/**
 * HTTP 数据源：实现 {@code javax.sql.DataSource}，每次取连接时新建一条
 * {@link HttpConnection}，内部共用同一套 SQL-over-HTTP 通道（解析/采集/传输/转换）。
 *
 * <p>构造参数与 {@link HttpDriver} 的 `jdbcUrl` 形态一致；
 * {@code user}/{@code password} 属性优先于 URL 查询参数。</p>
 */
public class HttpDataSource implements DataSource {

    private final HttpDataParamterParser.ParsedDataSource parsed;
    private final String url;
    private PrintWriter logWriter;
    private int loginTimeout;

    /**
     * 构造 HTTP 数据源。
     *
     * @param url `http(s)://...` 或 `jdbc:http(s)://...`
     * @param username 用户名（null 时取 URL 参数）
     * @param password 密码（null 时取 URL 参数）
     */
    public HttpDataSource(String url, String username, String password) {
        this.parsed = HttpDataParamterParser.parseDataSource(
                Objects.requireNonNull(url, "url 不能为 null"), username, password);
        String base = parsed.baseUrl();
        String db = parsed.database();
        this.url = (db == null || db.isEmpty()) ? base : base + "/" + db;
    }

    /** 已解析的连接参数。 */
    public HttpDataParamterParser.ParsedDataSource parsed() {
        return parsed;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return new HttpConnection(parsed);
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        if (username == null && password == null) {
            return getConnection();
        }
        HttpDataParamterParser.ParsedDataSource effective = HttpDataParamterParser.parseDataSource(
                url, username != null ? username : parsed.username(),
                password != null ? password : parsed.password());
        return new HttpConnection(effective);
    }

    @Override
    public PrintWriter getLogWriter() {
        return logWriter;
    }

    @Override
    public void setLogWriter(PrintWriter out) {
        this.logWriter = out;
    }

    @Override
    public void setLoginTimeout(int seconds) {
        this.loginTimeout = seconds;
    }

    @Override
    public int getLoginTimeout() {
        return loginTimeout;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        throw new SQLFeatureNotSupportedException("HTTP 数据源不支持父记录器");
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface != null && iface.isInstance(this)) {
            return iface.cast(this);
        }
        throw new SQLException("HttpDataSource 不支持解包为 " + iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return iface != null && iface.isInstance(this);
    }

    /** 连接串（含库名）。 */
    public String url() {
        return url;
    }

    /** 用户名。 */
    public String username() {
        return parsed.username();
    }

    /** 密码。 */
    public String password() {
        return parsed.password();
    }

    /** 与给定 Properties 合并出有效连接参数（供 Driver 使用）。 */
    static HttpDataParamterParser.ParsedDataSource merge(String url, Properties info) {
        String user = info == null ? null : info.getProperty("user");
        String pass = info == null ? null : info.getProperty("password");
        return HttpDataParamterParser.parseDataSource(url, user, pass);
    }
}
