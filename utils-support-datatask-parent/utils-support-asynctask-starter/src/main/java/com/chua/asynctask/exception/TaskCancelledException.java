package com.chua.asynctask.exception;

/**
 * 任务已取消（处理器协作式退出时抛出）。
 *
 * @since 4.0.0.51
 * @author CH
 */
public class TaskCancelledException extends TaskException {

    /**
     * 构造。
     *
     * @param message 说明
     */
    public TaskCancelledException(String message) {
        super(message);
    }
}
