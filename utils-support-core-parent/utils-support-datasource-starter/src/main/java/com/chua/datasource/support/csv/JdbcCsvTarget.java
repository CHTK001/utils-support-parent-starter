package com.chua.datasource.support.csv;

/**
 * CSV 直灌的目标库连接信息（JDBC URL + 账号 + 口令）。
 *
 * <p>台账里的数据源是「主机 / 端口 / 库名 / 账号 / 口令」多段，调用方必须先拼成可直接
 * 交给 {@code DriverManager} 的形态；本 record 是这条只读出口，让拼装规则留在调用方
 * 一处，SPI 实现只负责按方言灌库。</p>
 *
 * <p>口令由调用方还原为明文；本类型只在服务端内部传递，不下发前端。</p>
 *
 * @param url             可直接使用的 JDBC URL
 * @param username        账号，未设置时为空串而非 null
 * @param password        明文口令，未设置时为空串而非 null
 * @param driverClassName 驱动类名，可为 null（由连接层按 URL 推断）
 * @author CH
 * @since 4.0.0.44
 */
public record JdbcCsvTarget(String url, String username, String password, String driverClassName) {

    /**
     * 紧凑构造器：把 null 账号与口令归一为空串，避免实现类各自判空。
     */
    public JdbcCsvTarget {
        username = username == null ? "" : username;
        password = password == null ? "" : password;
    }
}
