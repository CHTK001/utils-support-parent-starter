package com.chua.common.support.task.clean;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.task.timer.Timer;
import com.chua.common.support.task.timer.TimerTask;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 时间轮触发：基于 {@link Timer} 的固定频率清理。
 *
 * <p>与 {@code scheduled} 的差别只在驱动方式（时间轮 vs 线程池调度），
 * 初始化配置二选一即可。参数：{@code interval-ms}（默认 3600000，最小 1000）。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
@Spi(value = "timewheel", order = 45)
@Slf4j
public class TimeWheelCleanTrigger implements CleanTrigger {

    /**
     * 时间轮。
     */
    private volatile Timer timer;

    /**
     * 已排期任务。
     */
    private volatile TimerTask task;

    /**
     * 清理间隔毫秒。
     */
    private volatile long intervalMs = 3_600_000L;

    @Override
    public String name() {
        return "timewheel";
    }

    @Override
    public boolean autoStart() {
        return true;
    }

    @Override
    public void start(CleanFlow flow, CleanPolicy policy, Map<String, String> options) {
        if (options != null && options.containsKey("interval-ms")) {
            intervalMs = parseLong(options.get("interval-ms"), intervalMs);
        }
        long interval = Math.max(1000L, intervalMs);
        stop();
        timer = Timer.newTimer();
        task = timer.scheduleAtFixedRate(() -> {
            try {
                flow.cleanAll();
            } catch (Throwable t) {
                log.warn("[clean] 时间轮清理失败: {}", t.getMessage());
            }
        }, interval, interval, TimeUnit.MILLISECONDS);
    }

    @Override
    public void stop() {
        TimerTask currentTask = task;
        Timer currentTimer = timer;
        if (currentTimer != null && currentTask != null) {
            currentTimer.cancel(currentTask);
        }
        task = null;
        timer = null;
    }

    /**
     * 解析长整型参数，非法值保留默认。
     *
     * @param raw          原始值
     * @param defaultValue 默认值
     * @return 解析结果
     */
    private static long parseLong(String raw, long defaultValue) {
        try {
            return Long.parseLong(raw.trim());
        } catch (Exception e) {
            return defaultValue;
        }
    }
}
