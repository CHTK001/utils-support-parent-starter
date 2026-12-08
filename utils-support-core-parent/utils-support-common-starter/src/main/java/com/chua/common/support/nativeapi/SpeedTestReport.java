package com.chua.common.support.nativeapi;

import java.util.List;
import java.util.Objects;

/**
 * 一次测速的完整报告。
 *
 * @param results 逐目标明细（{@link SpeedTestMode#PER_IP} 模式填充）
 * @param summary 汇总（{@link SpeedTestMode#TOTAL} 模式填充）
 * @author CH
 * @since 4.0.0.51
 */
public record SpeedTestReport(List<SpeedTestResult> results, SpeedTestSummary summary) {

    /**
     * 紧凑构造器：不可变拷贝。
     */
    public SpeedTestReport {
        results = List.copyOf(results);
        if (summary == null) {
            summary = SpeedTestSummary.empty();
        }
    }
}