package com.chua.common.support.task.clean;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.task.timer.Timer;
import com.chua.common.support.task.timer.TimerTask;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 阈值触发：定期检查「可清理量」，超过阈值才执行清理。
 *
 * <p>参数：{@code interval-ms}（检查间隔，默认 300000）、{@code min-cleanable}
 * （可清理条数阈值，默认 1）。检查本身只读，未过阈值时不产生删除。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
@Spi(value = "threshold", order = 55)
@Slf4j
public class ThresholdCleanTrigger implements CleanTrigger {

    /**
     * 时间轮。
     */
    private volatile Timer timer;

    /**
     * 已排期任务。
     */
    private volatile TimerTask task;

    /**
     * 检查间隔毫秒。
     */
    private volatile long intervalMs = 300_000L;

    /**
     * 可清理条数阈值。
     */
    private volatile long minCleanable = 1L;

    @Override
    public String name() {
        return "threshold";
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
        if (options != null && options.containsKey("min-cleanable")) {
            minCleanable = parseLong(options.get("min-cleanable"), minCleanable);
        }
        long interval = Math.max(1000L, intervalMs);
        stop();
        timer = Timer.newTimer();
        task = timer.scheduleAtFixedRate(() -> {
            try {
                long cleanable = flow.plan().stream().mapToLong(CleanPlan::cleanable).sum();
                if (cleanable >= minCleanable && cleanable > 0) {
                    flow.cleanAll();
                }
            } catch (Throwable t) {
                log.warn("[clean] 阈值清理失败: {}", t.getMessage());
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
