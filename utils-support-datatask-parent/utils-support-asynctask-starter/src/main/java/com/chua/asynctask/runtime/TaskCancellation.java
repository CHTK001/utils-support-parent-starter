package com.chua.asynctask.runtime;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 任务取消令牌。
 *
 * <p>两段式：先置标志（协作式退出），再中断执行线程（兜底）。执行线程在开始前绑定，
 * 结束前解绑；绑定发生在取消之后时立即补一次中断，避免「取消早于线程启动」的窗口漏掉。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public final class TaskCancellation {

    /**
     * 取消标志
     */
    private final AtomicBoolean cancelled = new AtomicBoolean();

    /**
     * 执行线程
     */
    private volatile Thread worker;

    /**
     * 是否已被取消。
     *
     * @return 已取消返回 true
     */
    public boolean isCancelled() {
        return cancelled.get();
    }

    /**
     * 请求取消：置标志并中断当前执行线程。
     */
    public void cancel() {
        cancelled.set(true);
        Thread current = worker;
        if (current != null) {
            current.interrupt();
        }
    }

    /**
     * 绑定执行线程。
     *
     * @param thread 执行线程
     */
    public void bind(Thread thread) {
        this.worker = thread;
        if (cancelled.get() && thread != null) {
            thread.interrupt();
        }
    }

    /**
     * 解绑执行线程。
     */
    public void unbind() {
        this.worker = null;
    }
}
