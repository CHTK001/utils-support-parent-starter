package com.chua.datasource.support.dialect;

import java.util.Properties;

/**
 * 达梦 DM8 方言（国产数据库，JDBC 驱动 {@code dm.jdbc.driver.DmDriver}）。
 *
 * <p>达梦语法接近 Oracle：双引号标识符、{@code VARCHAR/CLOB/BLOB/DATETIME} 类型；
 * DM8 起支持 {@code LIMIT n OFFSET m} 分页（同时保留 Oracle 式 {@code ROWNUM}）。
 * upsert 走 {@code MERGE INTO}，与通用 {@code ON DUPLICATE KEY / ON CONFLICT} 模板不同，
 * 因此声明不支持 upsert，避免生成错误 SQL。</p>
 *
 * <p>配置来自 {@code META-INF/dialect-env/dm.env}；驱动前缀 {@code jdbc:dm:}
 * 已在 {@code JdbcDriverUtils} 登记。</p>
 *
 * <p><b>未实测</b>：本机没有达梦实例，类型映射与分页按官方语法编写，真实链路未联调。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class DmDialect extends SqlDialect {

    /**
     * 版本
     */
    public static final String VERSION = "达梦 DM8";

    /**
     * 构造达梦方言，使用默认属性。
     */
    public DmDialect() {
        super("dm");
    }

    /**
     * 构造达梦方言，使用外部属性覆盖 env。
     *
     * @param properties 属性
     */
    public DmDialect(Properties properties) {
        super("dm", properties);
    }
}