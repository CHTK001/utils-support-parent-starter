package com.chua.common.support.task.clean;

import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 定时触发：按固定间隔执行清理（守护线程，不占用宿主调度器）。
 *
 * <p>参数：{@code interval-ms}（默认 3600000，最小 1000）。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
@Spi(value = "scheduled", order = 40)
@Slf4j
public class ScheduledCleanTrigger implements CleanTrigger {

    /**
     * 调度器（守护线程）。
     */
    private volatile ScheduledExecutorService executor;

    /**
     * 已排期任务。
     */
    private volatile ScheduledFuture<?> future;

    /**
     * 清理间隔毫秒。
     */
    private volatile long intervalMs = 3_600_000L;

    @Override
    public String name() {
        return "scheduled";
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
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "clean-scheduler");
            thread.setDaemon(true);
            return thread;
        });
        future = executor.scheduleWithFixedDelay(() -> {
            try {
                flow.cleanAll();
            } catch (Throwable t) {
                log.warn("[clean] 定时清理失败: {}", t.getMessage());
            }
        }, interval, interval, TimeUnit.MILLISECONDS);
    }

    @Override
    public void stop() {
        ScheduledFuture<?> current = future;
        if (current != null) {
            current.cancel(false);
            future = null;
        }
        ScheduledExecutorService running = executor;
        if (running != null) {
            running.shutdownNow();
            executor = null;
        }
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
