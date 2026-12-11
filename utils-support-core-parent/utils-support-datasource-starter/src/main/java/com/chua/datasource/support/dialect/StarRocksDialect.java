package com.chua.datasource.support.dialect;

import java.util.Properties;

/**
 * StarRocks 方言（MySQL 协议兼容的 MPP 分析库）。
 *
 * <p>与 Doris 同属 MPP 分析库：无事务、无触发器/存储过程，
 * upsert 依赖主键模型而非 {@code ON DUPLICATE KEY UPDATE}，因此声明不支持 upsert。</p>
 *
 * <p>配置来自 {@code META-INF/dialect-env/starrocks.env}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class StarRocksDialect extends SqlDialect {

    /**
     * 版本
     */
    public static final String VERSION = "StarRocks 3.x (MySQL 协议)";

    /**
     * 构造 StarRocks 方言，使用默认属性。
     */
    public StarRocksDialect() {
        super("starrocks");
    }

    /**
     * 构造 StarRocks 方言，使用外部属性覆盖 env。
     *
     * @param properties 属性
     */
    public StarRocksDialect(Properties properties) {
        super("starrocks", properties);
    }
}