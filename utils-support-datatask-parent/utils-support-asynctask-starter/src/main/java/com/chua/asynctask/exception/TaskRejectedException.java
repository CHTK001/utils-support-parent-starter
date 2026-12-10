package com.chua.asynctask.exception;

/**
 * 任务被拒绝（队列满或互斥冲突且策略为 REJECT）。
 *
 * @since 4.0.0.51
 * @author CH
 */
public class TaskRejectedException extends TaskException {

    /**
     * 构造。
     *
     * @param message 说明
     */
    public TaskRejectedException(String message) {
        super(message);
    }
}
