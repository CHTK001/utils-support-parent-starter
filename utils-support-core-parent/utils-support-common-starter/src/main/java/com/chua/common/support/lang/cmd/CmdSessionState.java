package com.chua.common.support.lang.cmd;

/**
 * 命令会话的生命周期状态。
 *
 * <p>状态迁移只允许单向推进，任何实现都不得把已进入终态（{@link #CLOSED} / {@link #TIMED_OUT}）
 * 的会话改回活动状态：</p>
 *
 * <pre>{@code
 * PENDING -> RUNNING -> CLOSING -> CLOSED
 *                    \-> TIMED_OUT
 * }</pre>
 *
 * <p>{@link #CLOSING} 表示关闭已经发起但尚未确认进程退出；对调用方而言它仍然是活动会话，
 * 只有 {@link #isTerminal()} 为 {@code true} 时才能认为进程已经结束。</p>
 *
 * @author CH
 * @since 2026/11/30
 */
public enum CmdSessionState {

    /**
     * 已创建、尚未拉起进程。
     */
    PENDING,

    /**
     * 进程已拉起，正在运行。
     */
    RUNNING,

    /**
     * 关闭已发起，等待进程退出。
     */
    CLOSING,

    /**
     * 进程正常结束或已被主动关闭。
     */
    CLOSED,

    /**
     * 因超时被强制执行关闭。
     */
    TIMED_OUT;

    /**
     * 是否为终态（终态会话不再接受新的关闭请求，输出也不再增长）。
     *
     * @return 终态返回 {@code true}
     */
    public boolean isTerminal() {
        return this == CLOSED || this == TIMED_OUT;
    }

    /**
     * 是否为活动状态（进程可能仍在运行或正在关闭）。
     *
     * @return 活动状态返回 {@code true}
     */
    public boolean isActive() {
        return !isTerminal();
    }
}
