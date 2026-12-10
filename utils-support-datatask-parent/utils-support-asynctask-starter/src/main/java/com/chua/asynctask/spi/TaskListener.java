package com.chua.asynctask.spi;

import com.chua.asynctask.event.TaskEvent;
import com.chua.asynctask.runtime.TaskContext;
import com.chua.asynctask.runtime.TaskState;

/**
 * 任务生命周期监听器。
 *
 * <p>装配层用它把事件接到 Spring 事件、SSE 与 Socket；<b>回调里不要做阻塞重活</b>，
 * 它跑在任务执行线程上。需要重活就转投队列。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public interface TaskListener {

    /**
     * 任务开始（进入执行前一次）。
     *
     * @param context 上下文
     */
    default void onStart(TaskContext context) {
    }

    /**
     * 每轮尝试开始执行。
     *
     * @param context 上下文
     */
    default void onExecute(TaskContext context) {
    }

    /**
     * 任务结束（终态只触发一次）。
     *
     * @param context 上下文
     * @param state   终态
     */
    default void onComplete(TaskContext context, TaskState state) {
    }

    /**
     * 收到任意事件（含进度）。
     *
     * @param event 事件
     */
    default void onEvent(TaskEvent event) {
    }
}
