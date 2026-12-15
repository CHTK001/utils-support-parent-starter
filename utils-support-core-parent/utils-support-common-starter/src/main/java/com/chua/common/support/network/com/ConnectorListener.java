package com.chua.common.support.network.com;

/**
 * 串口连接生命周期回调（连接成功 / 失败 / 断开 / 重连）。
 *
 * <p>所有回调默认空实现，调用方只覆写关心的事件。
 * 回调在客户端内部调度线程触发，禁止阻塞。</p>
 *
 * <p>语义边界：{@link #onConnected} 只代表 WS 传输建链完成，
 * 不代表串口已打开——串口真实状态以 {@code c:"state"} 帧为准
 * （见 {@link DataListener#onState}）。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public interface ConnectorListener {

    /**
     * WS 连接建立成功（传输层就绪，串口状态随后由 state 帧确认）。
     */
    default void onConnected() {
    }

    /**
     * 一次连接尝试失败（握手错误 / 超时 / 被拒绝）。
     *
     * @param error 失败原因
     */
    default void onConnectFailed(Throwable error) {
    }

    /**
     * 连接断开（对端关闭或传输错误后收口）。
     *
     * @param code   关闭码（传输错误为 1006）
     * @param reason 关闭原因
     */
    default void onDisconnected(int code, String reason) {
    }

    /**
     * 即将重连（退避等待后发起新一次连接）。
     *
     * @param attempt    本次重连是第几次尝试（从 1 起）
     * @param delayMs    本次退避毫秒
     * @param lastError 最近一次失败原因（可能为 null）
     */
    default void onReconnecting(int attempt, long delayMs, Throwable lastError) {
    }
}
