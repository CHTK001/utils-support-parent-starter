package com.chua.asynctask.exception;

/**
 * 异步任务异常基类。
 *
 * @since 4.0.0.51
 * @author CH
 */
public class TaskException extends RuntimeException {

    /**
     * 构造。
     *
     * @param message 说明
     */
    public TaskException(String message) {
        super(message);
    }

    /**
     * 构造。
     *
     * @param message 说明
     * @param cause   原因
     */
    public TaskException(String message, Throwable cause) {
        super(message, cause);
    }
}
