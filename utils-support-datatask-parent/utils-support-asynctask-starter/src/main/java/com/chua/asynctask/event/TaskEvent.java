package com.chua.asynctask.event;

import com.chua.asynctask.runtime.TaskState;

/**
 * 任务事件（生命周期与进度的统一载体）。
 *
 * <p>SSE / Socket 推送与持久化都以本对象为唯一来源，业务侧不要各自再拼一套通知结构。</p>
 *
 * @param taskId      任务标识
 * @param taskTraceId 链路标识
 * @param type        事件类型
 * @param state       事件发生时的任务状态
 * @param attempt     第几轮尝试（从 1 开始；非执行期事件为 0）
 * @param percent     进度百分比（非进度事件为 -1）
 * @param phase       阶段名，可为空
 * @param message     消息/日志正文，可为空
 * @param timestamp   事件时间戳（毫秒）
 * @param seq         事件序号（单调递增，SSE 断线续传的游标）
 * @since 4.0.0.51
 * @author CH
 */
public record TaskEvent(
        String taskId,
        String taskTraceId,
        TaskEventType type,
        TaskState state,
        int attempt,
        int percent,
        String phase,
        String message,
        long timestamp,
        long seq) {

    /**
     * 补上序号。
     *
     * @param value 序号
     * @return 新事件
     */
    public TaskEvent withSeq(long value) {
        return new TaskEvent(taskId, taskTraceId, type, state, attempt, percent, phase, message, timestamp, value);
    }
}
