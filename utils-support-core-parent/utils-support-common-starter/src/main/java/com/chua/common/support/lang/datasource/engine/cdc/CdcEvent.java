package com.chua.common.support.lang.datasource.engine.cdc;

import java.util.Map;

/**
 * CDC 变更事件（归一化后的一条行变更）。
 *
 * <p>字段口径与 Debezium 采集现有的 {@code _cdc_op/_cdc_db/_cdc_table/_cdc_ts/before/after}
 * 归一化完全一致，同一事件在两条通道（Engine CDC / PassiveCollector）形状相同，
 * 消费方不必写两套解析。</p>
 *
 * @param op        操作：{@code INSERT} / {@code UPDATE} / {@code DELETE}
 * @param database  来源库名
 * @param table     来源表名
 * @param before    变更前整行（列名 → 值），DELETE/UPDATE 时有值，INSERT 为空
 * @param after     变更后整行，INSERT/UPDATE 时有值，DELETE 为空
 * @param timestamp 事件时间戳（毫秒）
 * @param raw       原始事件文本（Debezium JSON 原样），可空
 */
public record CdcEvent(String op, String database, String table,
                       Map<String, Object> before, Map<String, Object> after,
                       long timestamp, String raw) {

    public CdcEvent {
        before = before == null ? Map.of() : Map.copyOf(before);
        after = after == null ? Map.of() : Map.copyOf(after);
    }
}
