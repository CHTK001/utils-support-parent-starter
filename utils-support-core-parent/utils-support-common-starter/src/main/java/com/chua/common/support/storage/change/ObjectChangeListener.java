package com.chua.common.support.storage.change;

/** 对象变更监听回调。 */
@FunctionalInterface
public interface ObjectChangeListener {

    /**
     * 接收一个对象变更。
     *
     * @param event 变更事件
     */
    void onChange(ObjectChangeEvent event);

    /**
     * 通知监听流异常或发生可能丢失事件的情况；默认忽略，调用方可覆盖做告警/重启。
     *
     * @param error 异常或丢失原因
     */
    default void onError(Throwable error) {
    }
}
