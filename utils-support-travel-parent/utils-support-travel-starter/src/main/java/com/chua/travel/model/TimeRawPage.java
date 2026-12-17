package com.chua.travel.model;

import java.util.List;

/**
 * 分页结果。
 *
 * @param rows     当前页记录（按 seq 升序）
 * @param total    命中总数
 * @param pageNum  页码（从 1 起）
 * @param pageSize 每页条数
 * @author CH
 * @since 4.0.0.53
 */
public record TimeRawPage(List<TimeRawRecord> rows, long total, int pageNum, int pageSize) {

    /**
     * 紧凑构造器：行列表不可变。
     */
    public TimeRawPage {
        rows = rows == null ? List.of() : List.copyOf(rows);
    }

    /**
     * 空页。
     *
     * @return 空页
     */
    public static TimeRawPage empty() {
        return new TimeRawPage(List.of(), 0L, 1, 20);
    }

    /**
     * 总页数。
     *
     * @return 总页数（至少 1）
     */
    public int totalPages() {
        if (pageSize <= 0) {
            return 1;
        }
        return Math.max(1, (int) ((total + pageSize - 1) / pageSize));
    }

    /**
     * 是否还有下一页。
     *
     * @return 有下一页返回 true
     */
    public boolean hasNext() {
        return (long) pageNum * pageSize < total;
    }
}
