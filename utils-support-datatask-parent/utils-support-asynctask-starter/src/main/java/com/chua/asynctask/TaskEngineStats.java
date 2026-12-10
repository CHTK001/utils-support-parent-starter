package com.chua.asynctask;

/**
 * 任务引擎统计快照。
 *
 * @param accepted  累计受理
 * @param succeeded 累计成功
 * @param failed    累计失败
 * @param timedOut  累计超时
 * @param cancelled 累计取消
 * @param skipped   累计跳过
 * @param rejected  累计拒收
 * @param active    当前在跑
 * @param queued    当前排队（含冷却中）
 * @since 4.0.0.51
 * @author CH
 */
public record TaskEngineStats(
        long accepted,
        long succeeded,
        long failed,
        long timedOut,
        long cancelled,
        long skipped,
        long rejected,
        int active,
        int queued) {
}
