package com.chua.datasource.support.dialect;

import java.util.Properties;

/**
 * GaussDB（华为）方言（PostgreSQL 协议兼容）。
 *
 * <p>GaussDB 的 openGauss/GaussDB(for openGauss) 走 PostgreSQL 线协议：
 * 双引号标识符、{@code ON CONFLICT} upsert、{@code LIMIT/OFFSET} 分页。</p>
 *
 * <p>配置来自 {@code META-INF/dialect-env/gaussdb.env}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class GaussDbDialect extends SqlDialect {

    /**
     * 版本
     */
    public static final String VERSION = "GaussDB / openGauss (PostgreSQL 协议)";

    /**
     * 构造 GaussDB 方言，使用默认属性。
     */
    public GaussDbDialect() {
        super("gaussdb");
    }

    /**
     * 构造 GaussDB 方言，使用外部属性覆盖 env。
     *
     * @param properties 属性
     */
    public GaussDbDialect(Properties properties) {
        super("gaussdb", properties);
    }
}