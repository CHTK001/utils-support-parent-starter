package com.chua.common.support.task.clean;

import com.chua.common.support.spi.annotations.Spi;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 写后触发：每累计写入 N 条后执行一次清理。
 *
 * <p>参数：{@code every-n}（默认 1000，非正表示不按写入触发）。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
@Spi(value = "on-write", order = 50)
public class OnWriteCleanTrigger implements CleanTrigger {

    /**
     * 写入累计。
     */
    private final AtomicInteger counter = new AtomicInteger(0);

    /**
     * 触发阈值。
     */
    private volatile int everyN = 1000;

    @Override
    public String name() {
        return "on-write";
    }

    @Override
    public void start(CleanFlow flow, CleanPolicy policy, Map<String, String> options) {
        if (options != null && options.containsKey("every-n")) {
            everyN = parseInt(options.get("every-n"), everyN);
        }
    }

    @Override
    public void onWrite(CleanFlow flow, CleanPolicy policy, int written) {
        if (everyN <= 0 || written <= 0) {
            return;
        }
        int total = counter.addAndGet(written);
        if (total >= everyN) {
            counter.addAndGet(-everyN);
            flow.cleanAll();
        }
    }

    /**
     * 解析整型参数，非法值保留默认。
     *
     * @param raw          原始值
     * @param defaultValue 默认值
     * @return 解析结果
     */
    private static int parseInt(String raw, int defaultValue) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (Exception e) {
            return defaultValue;
        }
    }
}
