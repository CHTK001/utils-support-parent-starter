package com.chua.datasource.support.dialect;

import java.util.Properties;

/**
 * TiDB 方言（MySQL 协议兼容）。
 *
 * <p>TiDB 走 MySQL 线协议，引用符、分页、upsert 语义与 MySQL 一致；
 * 独立注册是为了让台账里 {@code dbType=tidb} 时能精确取到方言，
 * 而不是回落到 {@code mysql}。</p>
 *
 * <p>配置来自 {@code META-INF/dialect-env/tidb.env}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class TiDbDialect extends SqlDialect {

    /**
     * 版本
     */
    public static final String VERSION = "TiDB 6.x+ (MySQL 协议)";

    /**
     * 构造 TiDB 方言，使用默认属性。
     */
    public TiDbDialect() {
        super("tidb");
    }

    /**
     * 构造 TiDB 方言，使用外部属性覆盖 env。
     *
     * @param properties 属性
     */
    public TiDbDialect(Properties properties) {
        super("tidb", properties);
    }
}