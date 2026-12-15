package com.chua.common.support.network.com;

/**
 * 串口数据面回调（原始字节与控制帧）。
 *
 * <p>所有回调默认空实现。回调由客户端分发线程依次触发，
 * 实现方不得阻塞（耗时工作请自行转交线程池）。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public interface DataListener {

    /**
     * 收到串口原始字节（服务端二进制帧）。
     *
     * @param data 字节（每次回调为独立副本）
     */
    default void onData(byte[] data) {
    }

    /**
     * 收到服务端状态帧（{@code c:"state"}）：open/closed/failed/disconnected。
     *
     * @param state  状态名
     * @param error  错误文本（无错为 null）
     * @param raw    原始帧文本
     */
    default void onState(String state, String error, String raw) {
    }

    /**
     * 收到信号回读帧（{@code c:"signals"}）。
     *
     * @param raw 原始帧文本
     */
    default void onSignals(String raw) {
    }

    /**
     * 收到服务端错误帧（{@code c:"error"}）。
     *
     * @param code 错误码
     * @param msg  可读原因
     * @param raw  原始帧文本
     */
    default void onError(String code, String msg, String raw) {
    }

    /**
     * 收到日志帧（{@code c:"log"}，含 {@code missed} 丢弃计数）。
     *
     * @param raw 原始帧文本
     */
    default void onLog(String raw) {
    }

    /**
     * 收到审批请求（{@code c:"approval"}，id 已由代理改写）。
     *
     * @param raw 原始帧文本
     */
    default void onApproval(String raw) {
    }

    /**
     * 收到审批回执广播（{@code c:"approved"}）。
     *
     * @param raw 原始帧文本
     */
    default void onApproved(String raw) {
    }

    /**
     * 收到控制权帧（{@code c:"control"}）。
     *
     * @param controller true=本连接是控制者，false=只读
     * @param raw        原始帧文本
     */
    default void onControl(boolean controller, String raw) {
    }

    /**
     * 收到参数回读帧（{@code c:"params"}，setParams 成功后服务端回读生效值）。
     *
     * @param raw 原始帧文本
     */
    default void onParams(String raw) {
    }

    /**
     * 收到端口清单帧（{@code c:"ports"}，含 current 与 items 真实枚举）。
     *
     * @param raw 原始帧文本
     */
    default void onPorts(String raw) {
    }
}
