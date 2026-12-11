package com.chua.datasource.support.dialect;

import java.util.Properties;

/**
 * KingbaseES（人大金仓）方言（PostgreSQL 协议兼容）。
 *
 * <p>金仓走 PostgreSQL 线协议：双引号标识符、{@code ON CONFLICT} upsert、
 * {@code LIMIT/OFFSET} 分页。独立注册是为了台账写 {@code dbType=kingbase} 时能精确取到，
 * 而不是回落 {@code postgresql}。</p>
 *
 * <p>配置来自 {@code META-INF/dialect-env/kingbase.env}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class KingbaseDialect extends SqlDialect {

    /**
     * 版本
     */
    public static final String VERSION = "KingbaseES V8+ (PostgreSQL 协议)";

    /**
     * 构造金仓方言，使用默认属性。
     */
    public KingbaseDialect() {
        super("kingbase");
    }

    /**
     * 构造金仓方言，使用外部属性覆盖 env。
     *
     * @param properties 属性
     */
    public KingbaseDialect(Properties properties) {
        super("kingbase", properties);
    }
}