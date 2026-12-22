package com.chua.common.support.stream.change;

/** 持久化事件流监听器。 */
@FunctionalInterface
public interface StreamChangeListener {

    /** 处理一条事件；抛异常表示本条未成功消费，消费组实现不会确认它。 */
    void onChange(StreamChangeEvent event) throws Exception;

    /** 监听循环异常回调。 */
    default void onError(Throwable error) {
    }
}
