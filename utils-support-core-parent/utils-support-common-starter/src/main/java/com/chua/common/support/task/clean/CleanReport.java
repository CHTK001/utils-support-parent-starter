package com.chua.common.support.task.clean;

/**
 * 一次清理的结果（单个提供方的统计）。
 *
 * @param provider   提供方名称
 * @param scanned    扫描条数
 * @param purged     实际清理条数
 * @param freedBytes 释放字节数（实现无法统计时为 0，不伪造）
 * @param failed     失败条数
 * @param costMs     耗时毫秒
 * @param message    说明或失败原因（可空）
 * @author CH
 * @since 4.0.0.53
 */
public record CleanReport(String provider, long scanned, long purged, long freedBytes,
                          long failed, long costMs, String message) {

    /**
     * 空结果（无事可做）。
     *
     * @param provider 提供方名称
     * @return 结果
     */
    public static CleanReport empty(String provider) {
        return new CleanReport(provider, 0L, 0L, 0L, 0L, 0L, null);
    }

    /**
     * 失败结果（未扫描到任何数据时的明确失败，不静默当成功）。
     *
     * @param provider 提供方名称
     * @param message  失败原因
     * @param costMs   耗时毫秒
     * @return 结果
     */
    public static CleanReport failed(String provider, String message, long costMs) {
        return new CleanReport(provider, 0L, 0L, 0L, 1L, costMs, message);
    }
}
