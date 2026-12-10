package com.chua.asynctask.event;

/**
 * 任务事件类型。
 *
 * @since 4.0.0.51
 * @author CH
 */
public enum TaskEventType {

    /**
     * 任务开始（首次进入执行前）
     */
    START,

    /**
     * 每轮尝试开始执行（含重播轮次）
     */
    EXECUTE,

    /**
     * 进度
     */
    PROGRESS,

    /**
     * 执行期日志行
     */
    LOG,

    /**
     * 任务结束（终态）
     */
    COMPLETE
}
