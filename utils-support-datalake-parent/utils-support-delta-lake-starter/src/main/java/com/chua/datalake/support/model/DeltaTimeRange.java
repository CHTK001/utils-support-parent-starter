package com.chua.datalake.support.model;

import java.time.LocalDateTime;

/**
 * 时间旅行区间：时间窗与 seq 窗取交集。
 *
 * <p>任一端为 null 表示不限；时间窗为闭开 {@code [from, to)}，seq 窗为闭开
 * {@code [seqFrom, seqTo)}（seqTo 为 null 表示读到最新）。两个窗同时给时按 AND 收窄，
 * 这是补数/回放最常用的形态（某段时间内的某段位点）。</p>
 *
 * @param from    时间头（闭），null 不限
 * @param to      时间尾（开），null 不限
 * @param seqFrom 位点头（闭），null 不限
 * @param seqTo   位点尾（开），null 不限（读到最新）
 * @author CH
 * @since 4.0.0.52
 */
public record DeltaTimeRange(LocalDateTime from, LocalDateTime to, Long seqFrom, Long seqTo) {

    /** 全量区间（不限）。 */
    public static DeltaTimeRange all() {
        return new DeltaTimeRange(null, null, null, null);
    }

    /** 时间窗区间。 */
    public static DeltaTimeRange ofTime(LocalDateTime from, LocalDateTime to) {
        return new DeltaTimeRange(from, to, null, null);
    }

    /** 位点窗区间（闭开）。 */
    public static DeltaTimeRange ofSeq(Long from, Long to) {
        return new DeltaTimeRange(null, null, from, to);
    }
}
