package com.chua.asynctask;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 按处理器的运行指标（耗时直方图 + 成功率）。
 *
 * <p>只保留最近 {@code SAMPLE_CAPACITY} 个耗时样本，用于算 p50/p95/p99；
 * 长期统计走 {@code total/ok/fail} 计数。样本环形覆盖，不做全量保留。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public final class TaskMetrics {

    /**
     * 每处理器耗时样本上限
     */
    private static final int SAMPLE_CAPACITY = 256;

    /**
     * 处理器指标
     */
    private final Map<String, HandlerMetrics> handlers = new ConcurrentHashMap<>();

    /**
     * 记录一次执行结果。
     *
     * @param handler  处理器名
     * @param costMs   耗时
     * @param terminal 终态
     */
    public void record(String handler, long costMs, com.chua.asynctask.runtime.TaskState terminal) {
        if (handler == null) {
            return;
        }
        handlers.computeIfAbsent(handler, ignored -> new HandlerMetrics()).add(costMs, terminal);
    }

    /**
     * 取全部处理器指标。
     *
     * @return 按总次数倒序
     */
    public List<HandlerSnapshot> all() {
        List<HandlerSnapshot> list = new ArrayList<>();
        handlers.forEach((name, metrics) -> list.add(metrics.snapshot(name)));
        list.sort(Comparator.comparingLong(HandlerSnapshot::total).reversed());
        return list;
    }

    /**
     * 取单个处理器指标。
     *
     * @param handler 处理器名
     * @return 快照，未运行过返回 null
     */
    public HandlerSnapshot one(String handler) {
        HandlerMetrics metrics = handler == null ? null : handlers.get(handler);
        return metrics == null ? null : metrics.snapshot(handler);
    }

    /**
     * 清空。
     */
    public void reset() {
        handlers.clear();
    }

    /**
     * 单处理器指标累加器。
     *
     * @since 4.0.0.51
     * @author CH
     */
    private static final class HandlerMetrics {

        /**
         * 总次数
         */
        private final AtomicLong total = new AtomicLong();

        /**
         * 成功次数
         */
        private final AtomicLong ok = new AtomicLong();

        /**
         * 失败次数（含超时）
         */
        private final AtomicLong fail = new AtomicLong();

        /**
         * 取消/跳过次数
         */
        private final AtomicLong other = new AtomicLong();

        /**
         * 耗时样本环形缓冲
         */
        private final long[] samples = new long[SAMPLE_CAPACITY];

        /**
         * 写入位置
         */
        private int cursor;

        /**
         * 记录一次。
         *
         * @param costMs   耗时
         * @param terminal 终态
         */
        synchronized void add(long costMs, com.chua.asynctask.runtime.TaskState terminal) {
            total.incrementAndGet();
            switch (terminal) {
                case SUCCEEDED -> ok.incrementAndGet();
                case FAILED, TIMEOUT -> fail.incrementAndGet();
                default -> other.incrementAndGet();
            }
            samples[cursor] = Math.max(costMs, 0L);
            cursor = (cursor + 1) % SAMPLE_CAPACITY;
        }

        /**
         * 生成快照。
         *
         * @param name 处理器名
         * @return 快照
         */
        synchronized HandlerSnapshot snapshot(String name) {
            int size = (int) Math.min(total.get(), SAMPLE_CAPACITY);
            long[] copy = new long[size];
            if (size == SAMPLE_CAPACITY) {
                System.arraycopy(samples, 0, copy, 0, SAMPLE_CAPACITY);
            } else if (total.get() <= SAMPLE_CAPACITY) {
                System.arraycopy(samples, 0, copy, 0, size);
            } else {
                for (int i = 0; i < size; i++) {
                    copy[i] = samples[(cursor + i) % SAMPLE_CAPACITY];
                }
            }
            long totalValue = total.get();
            java.util.Arrays.sort(copy);
            long p50 = percentile(copy, 0.50);
            long p95 = percentile(copy, 0.95);
            long p99 = percentile(copy, 0.99);
            long avg = 0L;
            for (long value : copy) {
                avg += value;
            }
            if (copy.length > 0) {
                avg = avg / copy.length;
            }
            return new HandlerSnapshot(name, totalValue, ok.get(), fail.get(), other.get(),
                    avg, p50, p95, p99, copy.length);
        }

        /**
         * 分位数（样本已排序）。
         *
         * @param sorted 样本
         * @param ratio  比例
         * @return 分位值
         */
        private static long percentile(long[] sorted, double ratio) {
            if (sorted.length == 0) {
                return 0L;
            }
            int index = (int) Math.ceil(sorted.length * ratio) - 1;
            index = Math.max(0, Math.min(index, sorted.length - 1));
            return sorted[index];
        }
    }
}
