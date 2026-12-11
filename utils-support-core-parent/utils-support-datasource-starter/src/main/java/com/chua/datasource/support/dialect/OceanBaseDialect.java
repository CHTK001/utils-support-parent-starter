package com.chua.datasource.support.dialect;

import java.util.Properties;

/**
 * OceanBase 方言（MySQL 模式）。
 *
 * <p>OceanBase 有 MySQL 与 Oracle 两种模式；本方言只覆盖 MySQL 模式（引用符反引号、
 * {@code ON DUPLICATE KEY UPDATE}、{@code LIMIT/OFFSET}）。Oracle 模式请用 oracle 方言。</p>
 *
 * <p>配置来自 {@code META-INF/dialect-env/oceanbase.env}；驱动前缀
 * {@code jdbc:oceanbase:} 已在 {@code JdbcDriverUtils} 登记。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class OceanBaseDialect extends SqlDialect {

    /**
     * 版本
     */
    public static final String VERSION = "OceanBase 4.x (MySQL 模式)";

    /**
     * 构造 OceanBase 方言，使用默认属性。
     */
    public OceanBaseDialect() {
        super("oceanbase");
    }

    /**
     * 构造 OceanBase 方言，使用外部属性覆盖 env。
     *
     * @param properties 属性
     */
    public OceanBaseDialect(Properties properties) {
        super("oceanbase", properties);
    }
}