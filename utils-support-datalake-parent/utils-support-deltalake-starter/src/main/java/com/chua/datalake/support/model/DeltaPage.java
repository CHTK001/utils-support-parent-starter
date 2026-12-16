package com.chua.datalake.support.model;

import java.util.List;

/**
 * 历史区间分页结果（内存截断口径）：区间内总数、当前页行数与页码。
 *
 * <p>分页在门户层对区间结果做 {@code offset/limit} 截断；区间本身仍走分片扫描与内存
 * 精确过滤（时间窗/位点窗交集），因此 {@code total} 与 {@code countRange} 同口径。
 * 大区间下该口径读全量再截断，仅适合管理台分页浏览；批量补数走全量读接口。</p>
 *
 * @param rows      当前页事件行（按 seq 升序）
 * @param total     区间内事件总数
 * @param pageNum   页码（从 1 起）
 * @param pageSize  每页条数
 * @param totalPages 总页数（pageSize 大于 0 时向上取整）
 *
 * @author CH
 * @since 4.0.0.52
 */
public record DeltaPage(List<DeltaEvent> rows, long total, int pageNum, int pageSize, int totalPages) {

    /** 空页。 */
    public static DeltaPage empty(int pageNum, int pageSize) {
        return new DeltaPage(List.of(), 0, pageNum, pageSize, 0);
    }

    /** 是否还有下一页。 */
    public boolean hasNext() {
        return pageNum < totalPages;
    }
}
