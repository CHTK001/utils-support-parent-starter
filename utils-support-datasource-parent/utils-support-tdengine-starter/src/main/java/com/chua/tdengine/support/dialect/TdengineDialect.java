package com.chua.tdengine.support.dialect;

import com.chua.datasource.support.dialect.SqlDialect;

/**
 * TDengine 方言（配置驱动）。
 *
 * <p>读取 {@code META-INF/dialect-env/tdengine.env}：标识符用反引号、
 * 原生 {@code LIMIT n OFFSET m} 分页、不支持通用 upsert（时序库按「同时间戳覆盖」写入）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class TdengineDialect extends SqlDialect {

    /**
     * 版本
     */
    public static final String VERSION = "TDengine 3.x";

    /**
     * 构造 TDengine 方言，使用默认属性。
     */
    public TdengineDialect() {
        super("tdengine");
    }
}