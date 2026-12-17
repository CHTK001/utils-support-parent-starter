package com.chua.common.support.task.clean;

import com.chua.common.support.spi.annotations.Spi;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 查询触发：每次查询后按最小间隔顺带执行一次清理（默认 60 秒最多一次）。
 *
 * <p>参数：{@code min-interval-ms}（默认 60000，非正表示每次查询都清）。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
@Spi(value = "query", order = 60)
public class QueryCleanTrigger implements CleanTrigger {

    /**
     * 上次清理时刻。
     */
    private final AtomicLong lastCleanAt = new AtomicLong(0L);

    /**
     * 最小间隔毫秒。
     */
    private volatile long minIntervalMs = 60_000L;

    @Override
    public String name() {
        return "query";
    }

    @Override
    public void start(CleanFlow flow, CleanPolicy policy, Map<String, String> options) {
        if (options != null && options.containsKey("min-interval-ms")) {
            minIntervalMs = parseLong(options.get("min-interval-ms"), minIntervalMs);
        }
    }

    @Override
    public void onQuery(CleanFlow flow, CleanPolicy policy) {
        long now = System.currentTimeMillis();
        long last = lastCleanAt.get();
        if (minIntervalMs > 0 && now - last < minIntervalMs) {
            return;
        }
        if (lastCleanAt.compareAndSet(last, now)) {
            flow.cleanAll();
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
