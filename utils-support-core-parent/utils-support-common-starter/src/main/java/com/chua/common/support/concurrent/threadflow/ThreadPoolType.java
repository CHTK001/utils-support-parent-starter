package com.chua.common.support.concurrent.threadflow;

/**
 * 池化类型：{@link ThreadFlow#pool()} 构建器选择的底层线程池形态。
 *
 * @author CH
 * @since 4.0.0.51
 */
public enum ThreadPoolType {

    /**
     * 固定池：核心 = 最大 = {@code coreSize}，有界队列 {@code queueCapacity}。
     */
    FIXED,

    /**
     * 缓存池：核心 0、最大无界、同步队列、空闲 {@code keepAlive} 回收。
     */
    CACHED,

    /**
     * 虚拟线程池：每任务一条虚拟线程（不绑核）。
     */
    VIRTUAL,

    /**
     * 单线程池：1 个工作线程 + 无界队列（串行执行）。
     */
    SINGLE,

    /**
     * 定时池：核心 = {@code coreSize}，支持 {@code schedule*}。
     */
    SCHEDULED,

    /**
     * ForkJoin 公共池（共享单例，不归调用方关闭）。
     */
    FORK_JOIN
}
