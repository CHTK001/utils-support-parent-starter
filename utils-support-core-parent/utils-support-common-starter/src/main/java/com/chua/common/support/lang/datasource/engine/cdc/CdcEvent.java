package com.chua.common.support.lang.datasource.engine.cdc;

import java.util.Collections;
import java.util.LinkedHashMap;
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
        before = immutableCopy(before);
        after = immutableCopy(after);
    }

    /**
     * 不可变拷贝，允许值为 {@code null}。
     *
     * <p>不能用 {@link Map#copyOf}：Debezium 的事件行里存在 null 列值（例如 REPLICA IDENTITY
     * DEFAULT 的 DELETE 事件，非键列不在 before 里或为 null），{@code Map.copyOf} 遇到 null
     * 值会直接抛 NPE，让整条 CDC 事件回调失败（2026-12-15 实测定因）。</p>
     *
     * @param source 源行，可为 null
     * @return 不可变副本
     */
    private static Map<String, Object> immutableCopy(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }
}
