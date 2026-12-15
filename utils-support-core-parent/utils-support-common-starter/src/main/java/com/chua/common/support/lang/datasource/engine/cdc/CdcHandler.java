package com.chua.common.support.lang.datasource.engine.cdc;

/**
 * CDC 事件回调：订阅期间每条变更事件回调一次。
 *
 * <p>抛异常视为消费失败：实现方不推进位点（至少一次语义，与 PassiveCollector 同口径），
 * 重启后该事件会重投；调用方不要在回调里做不可幂等的副作用。</p>
 */
@FunctionalInterface
public interface CdcHandler {

    /**
     * 处理一条变更事件。
     *
     * @param event 变更事件（非 null）
     * @throws Exception 消费失败时抛出，实现方据此不推进位点
     */
    void handle(CdcEvent event) throws Exception;
}
