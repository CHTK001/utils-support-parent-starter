package com.chua.asynctask;

/**
 * 单处理器指标快照。
 *
 * @param handler 处理器名
 * @param total   总执行次数
 * @param ok      成功次数
 * @param fail    失败次数（含超时）
 * @param other   取消/跳过次数
 * @param avgMs   平均耗时（按保留样本）
 * @param p50Ms   p50 耗时
 * @param p95Ms   p95 耗时
 * @param p99Ms   p99 耗时
 * @param samples 参与统计的样本数
 * @since 4.0.0.51
 * @author CH
 */
public record HandlerSnapshot(
        String handler,
        long total,
        long ok,
        long fail,
        long other,
        long avgMs,
        long p50Ms,
        long p95Ms,
        long p99Ms,
        int samples) {

    /**
     * 成功率（0~1）。
     *
     * @return 成功率
     */
    public double successRate() {
        long done = ok + fail;
        return done == 0 ? 0.0 : (double) ok / done;
    }
}
