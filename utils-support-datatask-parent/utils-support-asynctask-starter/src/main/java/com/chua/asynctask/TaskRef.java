package com.chua.asynctask;

import com.chua.asynctask.runtime.TaskState;

/**
 * 任务引用（提交受理后的即时回执）。
 *
 * <p>只包含「怎么找到这个任务」的定位信息，不含运行态；要读进度/结果用
 * {@link TaskEngine#find(String)}。提交返回即受理，<b>不代表任务已执行完成</b>。</p>
 *
 * @param taskId      任务标识
 * @param taskTraceId 链路标识（一条链路上所有任务共享）
 * @param state       受理时的状态，正常为 {@code QUEUED}
 * @since 4.0.0.51
 * @author CH
 */
public record TaskRef(String taskId, String taskTraceId, TaskState state) {
}
