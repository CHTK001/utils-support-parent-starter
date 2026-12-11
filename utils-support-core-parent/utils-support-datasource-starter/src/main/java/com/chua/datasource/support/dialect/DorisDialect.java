package com.chua.datasource.support.dialect;

import java.util.Properties;

/**
 * Apache Doris 方言（MySQL 协议兼容的 MPP 分析库）。
 *
 * <p>Doris 只支持 MySQL 协议的子集：无事务、无触发器/存储过程，
 * upsert 依赖 Unique Key 表模型而非 {@code ON DUPLICATE KEY UPDATE}，
 * 因此这里声明不支持 upsert；分页与引用符与 MySQL 一致。</p>
 *
 * <p>配置来自 {@code META-INF/dialect-env/doris.env}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class DorisDialect extends SqlDialect {

    /**
     * 版本
     */
    public static final String VERSION = "Apache Doris 2.x (MySQL 协议)";

    /**
     * 构造 Doris 方言，使用默认属性。
     */
    public DorisDialect() {
        super("doris");
    }

    /**
     * 构造 Doris 方言，使用外部属性覆盖 env。
     *
     * @param properties 属性
     */
    public DorisDialect(Properties properties) {
        super("doris", properties);
    }
}