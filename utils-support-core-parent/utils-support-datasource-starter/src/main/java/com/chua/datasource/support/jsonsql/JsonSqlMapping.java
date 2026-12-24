package com.chua.datasource.support.jsonsql;

import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.spi.annotations.Spi;

import java.util.List;
import java.util.Set;

/**
 * JSON→SQL 逻辑名映射 SPI 契约。
 *
 * <p>业务 JSON 只能使用逻辑表名与逻辑字段名；物理表名、列名、字段类型与允许操作
 * 全部由本映射提供。默认实现 {@link EntityJsonSqlMapping} 直接复用
 * {@code EntityFieldMapper} / {@code AbstractEngine#resolveTableName} 的注解解析规则，
 * 不另写第二套 MyBatis 注解解析。</p>
 *
 * <p>取用方式：{@code ServiceProvider.of(JsonSqlMapping.class).getExtension("entity")}。</p>
 *
 * @author CH
 * @since 4.0.0.56
 */
@Spi("entity")
public interface JsonSqlMapping {

    /**
     * 逻辑名与物理名的映射项。
     *
     * @param logical    逻辑名
     * @param physical   物理名
     * @param type       字段类型（string / number / boolean / date / json），表为 null
     * @param primaryKey 是否主键
     * @param queryable  是否允许作为查询条件
     * @param sortable   是否允许排序
     * @param writable   是否允许写入
     */
    record Entry(String logical, String physical, String type,
                 boolean primaryKey, boolean queryable, boolean sortable, boolean writable) {

        /**
         * 紧凑构造器：校验物理标识符。
         */
        public Entry {
            SqlName.checkSimple(physical, "映射目标名");
        }
    }

    /**
     * 取逻辑表映射。
     *
     * @param logicalTable 逻辑表名
     * @return 映射；未登记返回 null
     */
    Entry table(String logicalTable);

    /**
     * 取逻辑字段映射。
     *
     * @param logicalTable 逻辑表名
     * @param logicalField 逻辑字段名
     * @return 映射；未登记返回 null
     */
    Entry field(String logicalTable, String logicalField);

    /**
     * 取某表允许的操作集合（SELECT / COUNT / INSERT / UPDATE / DELETE）。
     *
     * @param logicalTable 逻辑表名
     * @return 允许的操作；null 表示不限制
     */
    Set<String> allowedOperations(String logicalTable);

    /**
     * 注册解析到的实体类（由默认实现使用）。
     *
     * @param entityClasses 实体类
     * @return 当前映射
     */
    default JsonSqlMapping register(Class<?>... entityClasses) {
        return this;
    }

    /**
     * 已登记的逻辑表名（用于错误提示与诊断）。
     *
     * @return 逻辑表名列表
     */
    default List<String> tables() {
        return List.of();
    }
}
