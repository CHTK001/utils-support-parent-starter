package com.chua.common.support.lang.datasource.engine;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 逻辑表的一片物理表：物理表名 + 它覆盖的分片区间。
 *
 * <p>时间型分片：{@code [from, to)} 为闭开区间（秒级精度，{@code to} 为 null 表示开区间/最新片）。
 * 数值型分片：{@code numberFrom}/{@code numberTo} 为闭开整数区间（{@code numberTo} 为
 * {@link Long#MAX_VALUE} 表示末片不限）。两类区间不会同时出现。</p>
 *
 * @param tableName 物理表名（已经过白名单校验可拼接）
 * @param suffix    分片后缀（逻辑表名 + "_" + suffix = tableName）
 * @param from      时间区间头（闭），数值分片为 null
 * @param to        时间区间尾（开），数值分片为 null；null 表示当前片/不限
 * @param numberFrom 数值区间头（闭），时间分片为 null
 * @param numberTo   数值区间尾（开），时间分片为 null
 * @author CH
 * @since 4.0.0.52
 */
public record ShardTable(String tableName, String suffix, LocalDateTime from, LocalDateTime to,
                         Long numberFrom, Long numberTo) {

    /** 单片物理表（不分表时就是逻辑表本身）。 */
    public static ShardTable single(String tableName) {
        return new ShardTable(tableName, "", null, null, null, null);
    }

    /**
     * 是否命中给定分片值（时间型按 {@code [from, to)}、数值型按 {@code [numberFrom, numberTo)}）。
     *
     * @param key 分表键
     * @param value 分片键值
     * @return 命中返回 true
     */
    public boolean contains(ShardKey key, Object value) {
        if (key == null) {
            return true;
        }
        if (key == ShardKey.NUMBER) {
            long n = ShardKey.toNumberKey(value);
            long lo = numberFrom == null ? Long.MIN_VALUE : numberFrom;
            long hi = numberTo == null ? Long.MAX_VALUE : numberTo;
            return n >= lo && n < hi;
        }
        LocalDateTime t = ShardKey.toLocalDateTime(value);
        if (from != null && t.isBefore(from)) {
            return false;
        }
        return to == null || t.isBefore(to);
    }

    /**
     * 物理表名集合快捷提取。
     */
    public static List<String> tableNames(List<ShardTable> shards) {
        return shards == null ? List.of() : shards.stream().map(ShardTable::tableName).toList();
    }
}
