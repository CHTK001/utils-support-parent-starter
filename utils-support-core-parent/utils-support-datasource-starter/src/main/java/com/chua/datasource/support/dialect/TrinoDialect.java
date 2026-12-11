package com.chua.datasource.support.dialect;

import java.util.Properties;

/**
 * Trino 方言（分布式查询引擎，走 {@code jdbc:trino:}）。
 *
 * <p>Trino 以只读联邦查询为主：支持双引号标识符与 {@code LIMIT/OFFSET}，
 * 不支持事务/upsert/触发器/存储过程，也没有自增列。</p>
 *
 * <p>配置来自 {@code META-INF/dialect-env/trino.env}；驱动前缀已在
 * {@code JdbcDriverUtils} 登记为 {@code io.trino.jdbc.TrinoDriver}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class TrinoDialect extends SqlDialect {

    /**
     * 版本
     */
    public static final String VERSION = "Trino 400+ (分布式查询)";

    /**
     * 构造 Trino 方言，使用默认属性。
     */
    public TrinoDialect() {
        super("trino");
    }

    /**
     * 构造 Trino 方言，使用外部属性覆盖 env。
     *
     * @param properties 属性
     */
    public TrinoDialect(Properties properties) {
        super("trino", properties);
    }
}