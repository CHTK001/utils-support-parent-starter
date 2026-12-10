package com.chua.asynctask.exception;

/**
 * 非法状态迁移（状态机拒绝）。
 *
 * @since 4.0.0.51
 * @author CH
 */
public class IllegalTaskStateException extends TaskException {

    /**
     * 构造。
     *
     * @param message 说明
     */
    public IllegalTaskStateException(String message) {
        super(message);
    }
}
