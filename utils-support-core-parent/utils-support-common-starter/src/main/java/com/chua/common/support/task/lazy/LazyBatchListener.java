package com.chua.common.support.task.lazy;

import java.util.List;

/**
 * Lazy 聚合任务批次监听器：窗口刷新/手动 flush/缓冲轮转时接收有序唯一记录。
 *
 * <p>回调运行在触发 flush 的线程上（定时窗口在调度线程、手动 flush 在调用线程）；
 * 监听器抛出的异常：手动 flush 向上传播，定时窗口仅记录错误日志，不打断调度。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@FunctionalInterface
public interface LazyBatchListener {

    /**
     * 接收一个已排序、已去重的批次。
     *
     * @param taskId 任务标识
     * @param batch  有序唯一记录（不可变列表）
     */
    void onBatch(String taskId, List<LazyRecord> batch);
}
