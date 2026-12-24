package com.chua.datasource.support.jsonsql;

/**
 * JSON→SQL 的操作类型。
 *
 * <p>业务 JSON 不携带本字段：操作由调用方入口决定，避免同一份 JSON 既像查询又像修改。</p>
 *
 * @author CH
 * @since 4.0.0.56
 */
public enum JsonSqlOperation {

    /** 查询列表（对应 {@code Table[]}）。 */
    SELECT,
    /** 统计数量（SELECT COUNT(*)）。 */
    COUNT,
    /** 新增一行或多行。 */
    INSERT,
    /** 修改（普通字段为 SET 值，{@code @.where} 为条件）。 */
    UPDATE,
    /** 删除（普通字段为条件）。 */
    DELETE
}
