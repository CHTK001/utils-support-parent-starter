package com.chua.asynctask.runtime;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 任务冷却表：记录「某个键最早可以再次执行」的时刻。
 *
 * <p>为什么不用 {@code CooldownGate}：那个原语是「失败驱动的路由冷却」——
 * 冷却时长由失败次数套退避策略算出来，且一个门只有一个全局 base/max。
 * 任务冷却恰恰是「计划内的固定节拍」，每个任务自带时长，复用会逼着调用方
 * 为一堆不同时长各建一个门，反而更难维护。这里就是一张按固定时长武装的表。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public final class TaskCooldown {

    /**
     * 键 -> 可再次执行的时间戳
     */
    private final Map<String, Long> until = new ConcurrentHashMap<>();

    /**
     * 剩余冷却时长，顺带清理已到期记录。
     *
     * @param key 冷却键
     * @return 剩余毫秒，无冷却返回 0
     */
    public long remaining(String key) {
        if (key == null) {
            return 0L;
        }
        Long value = until.get(key);
        if (value == null) {
            return 0L;
        }
        long left = value - System.currentTimeMillis();
        if (left <= 0L) {
            until.remove(key, value);
            return 0L;
        }
        return left;
    }

    /**
     * 武装冷却。
     *
     * @param key   冷却键
     * @param millis 冷却毫秒，非正数表示清除
     */
    public void arm(String key, long millis) {
        if (key == null) {
            return;
        }
        if (millis <= 0L) {
            until.remove(key);
            return;
        }
        until.put(key, System.currentTimeMillis() + millis);
    }

    /**
     * 清除冷却。
     *
     * @param key 冷却键
     */
    public void clear(String key) {
        if (key != null) {
            until.remove(key);
        }
    }

    /**
     * 当前受控键数量。
     *
     * @return 数量
     */
    public int size() {
        return until.size();
    }
}
