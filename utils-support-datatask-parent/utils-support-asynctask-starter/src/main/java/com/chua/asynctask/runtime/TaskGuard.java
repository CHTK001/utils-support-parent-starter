package com.chua.asynctask.runtime;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * 任务准入：全局并发名额 + 互斥键 + 冷却节拍。
 *
 * <p>名额<b>必须先占、再迁状态</b>：先写「排队中/执行中」再发现名额拿不到，就会留下
 * 永远不动的幻影行（AI 出图任务踩过这个坑）。占不到这里直接返回原因，由引擎按
 * {@link OnConflict} 决定跳过还是拒绝。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public final class TaskGuard {

    /**
     * 全局并发名额
     */
    private final Semaphore global;

    /**
     * 互斥键 -> 占用信号量（值恒为 1）
     */
    private final Map<String, Semaphore> exclusive = new ConcurrentHashMap<>();

    /**
     * 处理器 -> 配额信号量
     */
    private final Map<String, Semaphore> handlerLimits = new ConcurrentHashMap<>();

    /**
     * 冷却表
     */
    private final TaskCooldown cooldown = new TaskCooldown();

    /**
     * 构造。
     *
     * @param maxRunning 全局最大并发
     */
    public TaskGuard(int maxRunning) {
        this.global = new Semaphore(Math.max(1, maxRunning), true);
    }

    /**
     * 占名额：互斥键 → 处理器配额 → 全局名额，任一步失败都回滚前面占到的。
     *
     * @param task 任务
     * @return 成功返回 null；失败返回原因
     */
    public String acquire(Task task) {
        String key = task.spec().exclusiveKey();
        Semaphore keySemaphore = null;
        if (key != null) {
            keySemaphore = exclusive.computeIfAbsent(key, ignored -> new Semaphore(1, true));
            if (!keySemaphore.tryAcquire()) {
                return "互斥键占用中: " + key;
            }
        }
        Semaphore handlerGate = null;
        int handlerLimit = task.spec().handlerConcurrency();
        if (handlerLimit > 0) {
            handlerGate = handlerLimits.computeIfAbsent(task.spec().handlerName(),
                    ignored -> new Semaphore(handlerLimit, true));
            if (!handlerGate.tryAcquire()) {
                releaseKey(keySemaphore);
                return "处理器配额已满: " + task.spec().handlerName() + " (" + handlerLimit + ")";
            }
        }
        if (!global.tryAcquire()) {
            releaseKey(keySemaphore);
            if (handlerGate != null) {
                handlerGate.release();
            }
            return "并发名额已满";
        }
        return null;
    }

    /**
     * 释放信号量（空安全）。
     *
     * @param semaphore 信号量，可空
     */
    private static void releaseKey(Semaphore semaphore) {
        if (semaphore != null) {
            semaphore.release();
        }
    }

    /**
     * 释放名额。
     *
     * @param task 任务
     */
    public void release(Task task) {
        String key = task.spec().exclusiveKey();
        if (key != null) {
            Semaphore keySemaphore = exclusive.get(key);
            if (keySemaphore != null) {
                keySemaphore.release();
            }
        }
        int handlerLimit = task.spec().handlerConcurrency();
        if (handlerLimit > 0) {
            Semaphore handlerGate = handlerLimits.get(task.spec().handlerName());
            if (handlerGate != null) {
                handlerGate.release();
            }
        }
        global.release();
    }

    /**
     * 剩余冷却时长。
     *
     * @param task 任务
     * @return 毫秒，0 表示可以立即执行
     */
    public long cooldownRemaining(Task task) {
        if (task.spec().coolDown() == null) {
            return 0L;
        }
        return cooldown.remaining(task.spec().cooldownKey(task.taskId()));
    }

    /**
     * 按任务声明的时长武装冷却。
     *
     * @param task 任务
     */
    public void armCooldown(Task task) {
        if (task.spec().coolDown() == null) {
            return;
        }
        cooldown.arm(task.spec().cooldownKey(task.taskId()), task.spec().coolDown().toMillis());
    }

    /**
     * 清除该任务占用的冷却键。
     *
     * @param task 任务
     */
    public void clearCooldown(Task task) {
        cooldown.clear(task.spec().cooldownKey(task.taskId()));
    }

    /**
     * 当前可用名额。
     *
     * @return 数量
     */
    public int available() {
        return global.availablePermits();
    }

    /**
     * 正在使用的互斥键数量。
     *
     * @return 数量
     */
    public int exclusiveSize() {
        return exclusive.size();
    }
}
