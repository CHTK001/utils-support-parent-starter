package com.chua.common.support.nativeapi;

import java.util.List;
import java.util.Objects;

import com.chua.common.support.nativeapi.SpeedTestResult;
import com.chua.common.support.nativeapi.SpeedTestStatus;

/**
 * 测速汇总（总计模式的结果）。
 *
 * <p>{@link #aggregateBitsPerSecond()} 是各成功目标吞吐量的合计值；失败目标不计入。</p>
 *
 * @param aggregateBitsPerSecond 合计吞吐量（bit/s）
 * @param averageBitsPerSecond  成功目标吞吐量均值（bit/s）；无成功目标为 0
 * @param total                 目标总数
 * @param success               成功数
 * @param failed                失败数
 * @author CH
 * @since 4.0.0.51
 */
public record SpeedTestSummary(long aggregateBitsPerSecond,
                              double averageBitsPerSecond,
                              int total,
                              int success,
                              int failed) {

    /**
     * 紧凑构造器：计数一致性。
     */
    public SpeedTestSummary {
        if (total < 0 || success < 0 || failed < 0 || success + failed != total) {
            throw new IllegalArgumentException("计数不一致");
        }
        if (aggregateBitsPerSecond < 0 || averageBitsPerSecond < 0) {
            throw new IllegalArgumentException("数值域非法");
        }
    }

    /**
     * 由逐目标结果构造汇总。
     *
     * @param results 全部结果
     * @return 汇总（合计吞吐、均值、计数）
     */
    public static SpeedTestSummary of(List<SpeedTestResult> results) {
        long aggregate = 0L;
        int success = 0;
        int failed = 0;
        for (SpeedTestResult result : results) {
            if (result.status() == SpeedTestStatus.SUCCESS) {
                aggregate += result.bitsPerSecond();
                success++;
            } else {
                failed++;
            }
        }
        double average = success == 0 ? 0.0 : (double) aggregate / success;
        return new SpeedTestSummary(aggregate, average, results.size(), success, failed);
    }

    /**
     * 空汇总（无目标可测）。
     *
     * @return 全 0 汇总
     */
    public static SpeedTestSummary empty() {
        return new SpeedTestSummary(0L, 0.0, 0, 0, 0);
    }
}