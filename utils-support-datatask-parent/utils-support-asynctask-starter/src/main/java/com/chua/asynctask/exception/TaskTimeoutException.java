package com.chua.asynctask.exception;

/**
 * 任务超时。
 *
 * @since 4.0.0.51
 * @author CH
 */
public class TaskTimeoutException extends TaskException {

    /**
     * 构造。
     *
     * @param message 说明
     */
    public TaskTimeoutException(String message) {
        super(message);
    }
}
