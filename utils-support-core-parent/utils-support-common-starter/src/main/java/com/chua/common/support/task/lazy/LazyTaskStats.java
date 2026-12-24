package com.chua.common.support.task.lazy;

/**
 * Lazy 聚合任务统计快照。
 *
 * @param received   接收的原始输入条数（每次 {@link LazyTask#add(Object)} 计 1）
 * @param normalized 事件插件规范化出的记录条数
 * @param accepted   进入窗口的唯一记录条数（去重后）
 * @param duplicates 窗口内因 id + event + 幂等键重复而丢弃的条数
 * @param failed     数据转换/事件规范化失败次数（按失败的标准数据条目计）
 * @param emitted    已通过 flush/窗口刷新/溢出轮转输出的记录条数
 * @param flushes    非空输出批次数
 * @param pending    当前窗口内待输出记录数
 * @author CH
 * @since 4.0.0.52
 */
public record LazyTaskStats(
        long received,
        long normalized,
        long accepted,
        long duplicates,
        long failed,
        long emitted,
        long flushes,
        int pending) {
}
