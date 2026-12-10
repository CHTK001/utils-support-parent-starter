package com.chua.asynctask.runtime;

import com.chua.asynctask.exception.IllegalTaskStateException;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 任务状态机：状态迁移的唯一入口。
 *
 * <p>合法性表是硬编码的，不做「谁想改就改」的 open set；非法迁移直接拒绝并抛
 * {@link IllegalTaskStateException}，由调用方记 WARN 与打点，避免状态被静默改坏。
 * 终态的写入用 {@link Task#claimTerminal()} 抢一次，后到的终态丢弃。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public final class TaskStateMachine {

    /**
     * 合法迁移表
     */
    private static final Map<TaskState, Set<TaskState>> LEGAL = new EnumMap<>(TaskState.class);

    static {
        LEGAL.put(TaskState.CREATED, EnumSet.of(TaskState.QUEUED, TaskState.CANCELLED, TaskState.SKIPPED));
        LEGAL.put(TaskState.QUEUED, EnumSet.of(TaskState.COOLING, TaskState.RUNNING, TaskState.CANCELLED,
                TaskState.SKIPPED, TaskState.FAILED));
        LEGAL.put(TaskState.COOLING, EnumSet.of(TaskState.QUEUED, TaskState.RUNNING, TaskState.CANCELLED,
                TaskState.SKIPPED));
        LEGAL.put(TaskState.RUNNING, EnumSet.of(TaskState.RUNNING, TaskState.COOLING, TaskState.SUCCEEDED,
                TaskState.FAILED, TaskState.TIMEOUT, TaskState.CANCELLING, TaskState.CANCELLED));
        LEGAL.put(TaskState.CANCELLING, EnumSet.of(TaskState.CANCELLED, TaskState.FAILED));
        LEGAL.put(TaskState.SUCCEEDED, EnumSet.noneOf(TaskState.class));
        LEGAL.put(TaskState.FAILED, EnumSet.noneOf(TaskState.class));
        LEGAL.put(TaskState.TIMEOUT, EnumSet.noneOf(TaskState.class));
        LEGAL.put(TaskState.CANCELLED, EnumSet.noneOf(TaskState.class));
        LEGAL.put(TaskState.SKIPPED, EnumSet.noneOf(TaskState.class));
    }

    /**
     * 工具类。
     */
    private TaskStateMachine() {
    }

    /**
     * 判断迁移是否合法。
     *
     * @param from 原状态
     * @param to   目标状态
     * @return 合法返回 true
     */
    public static boolean allows(TaskState from, TaskState to) {
        if (from == null || to == null) {
            return false;
        }
        if (from == to) {
            return from == TaskState.RUNNING;
        }
        return LEGAL.getOrDefault(from, EnumSet.noneOf(TaskState.class)).contains(to);
    }

    /**
     * 执行一次迁移。
     *
     * <p>终态写入受 {@link Task#claimTerminal()} 保护：已经写过终态的任务再写终态返回 false，
     * 不抛异常（并发下超时与成功可能同时到达，先到的赢）。</p>
     *
     * @param task 任务
     * @param to   目标状态
     * @return 迁移成功返回 true
     * @throws IllegalTaskStateException 迁移不在合法表内
     */
    public static boolean transit(Task task, TaskState to) {
        TaskState from = task.state();
        if (from == to) {
            return true;
        }
        if (!allows(from, to)) {
            throw new IllegalTaskStateException("非法状态迁移: " + from + " -> " + to + ", taskId=" + task.taskId());
        }
        if (to.terminal()) {
            if (!task.claimTerminal()) {
                return false;
            }
            task.stateRef().set(to);
            task.markFinish();
            return true;
        }
        task.stateRef().set(to);
        return true;
    }
}
