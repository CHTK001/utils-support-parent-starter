package com.chua.common.support.task.clean;

import java.util.List;

/**
 * 一次清理调用的汇总（各提供方明细 + 合计）。
 *
 * @param details   各提供方结果
 * @param purged    清理条数合计
 * @param freedBytes 释放字节合计
 * @param failed    失败条数合计
 * @param costMs    总耗时毫秒
 * @author CH
 * @since 4.0.0.53
 */
public record CleanSummary(List<CleanReport> details, long purged, long freedBytes,
                           long failed, long costMs) {

    /**
     * 紧凑构造器：明细不可变，合计按明细重算，避免调用方传错。
     */
    public CleanSummary {
        details = details == null ? List.of() : List.copyOf(details);
        purged = details.stream().mapToLong(CleanReport::purged).sum();
        freedBytes = details.stream().mapToLong(CleanReport::freedBytes).sum();
        failed = details.stream().mapToLong(CleanReport::failed).sum();
        costMs = details.stream().mapToLong(CleanReport::costMs).sum();
    }

    /**
     * 由明细构造汇总（合计自动重算）。
     *
     * @param details 明细
     * @return 汇总
     */
    public static CleanSummary of(List<CleanReport> details) {
        return new CleanSummary(details, 0L, 0L, 0L, 0L);
    }

    /**
     * 空汇总。
     *
     * @return 汇总
     */
    public static CleanSummary empty() {
        return new CleanSummary(List.of(), 0L, 0L, 0L, 0L);
    }
}
