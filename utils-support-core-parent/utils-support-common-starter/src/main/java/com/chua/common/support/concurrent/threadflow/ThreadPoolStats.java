package com.chua.common.support.concurrent.threadflow;

/**
 * 池化快照（不可变值对象）：{@link ThreadPool#stats()} 的返回。
 *
 * @param name               池名称
 * @param type               池形态
 * @param poolSize           当前线程数（非 {@code ThreadPoolExecutor} 为 -1）
 * @param activeCount        正在执行的任务数（不支持时为 -1）
 * @param queueSize          排队任务数（不支持时为 -1）
 * @param completedTaskCount 已完成任务数（不支持时为 -1）
 * @param largestPoolSize    历史最大线程数（不支持时为 -1）
 * @param shutdown           是否已关闭
 * @author CH
 * @since 4.0.0.51
 */
public record ThreadPoolStats(String name, ThreadPoolType type, int poolSize, int activeCount,
                              int queueSize, long completedTaskCount, int largestPoolSize, boolean shutdown) {
}
