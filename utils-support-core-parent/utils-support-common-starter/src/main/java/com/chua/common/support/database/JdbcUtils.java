package com.chua.common.support.database;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

/**
 * JDBC 连接工具。
 *
 * <p>统一收口 {@link DriverManager#getConnection} 的取连接入口：调用方不再各自
 * 直接 {@code DriverManager.getConnection(...)}，而是统一走本工具，便于后续替换
 * 连接池、统一超时与凭据处理。返回值仍由调用方用 try-with-resources 关闭。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public final class JdbcUtils {

    /**
     * 工具类不允许实例化。
     */
    private JdbcUtils() {
    }

    /**
     * 按 JDBC URL 获取连接（URL 内自带账号口令时使用）。
     *
     * @param url JDBC URL
     * @return 数据库连接
     * @throws SQLException 连接失败
     */
    public static Connection getConnection(String url) throws SQLException {
        return DriverManager.getConnection(url);
    }

    /**
     * 按 JDBC URL 与账号口令获取连接。
     *
     * @param url      JDBC URL
     * @param username 用户名
     * @param password 口令
     * @return 数据库连接
     * @throws SQLException 连接失败
     */
    public static Connection getConnection(String url, String username, String password) throws SQLException {
        return DriverManager.getConnection(url, username, password);
    }

    /**
     * 按 JDBC URL 与连接属性获取连接（属性可携带账号口令、时区、只读等驱动级设置）。
     *
     * @param url   JDBC URL
     * @param props 连接属性
     * @return 数据库连接
     * @throws SQLException 连接失败
     */
    public static Connection getConnection(String url, Properties props) throws SQLException {
        return DriverManager.getConnection(url, props);
    }
}