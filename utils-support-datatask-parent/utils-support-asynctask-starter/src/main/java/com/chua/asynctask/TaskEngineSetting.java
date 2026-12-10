package com.chua.asynctask;

import java.time.Duration;

/**
 * 任务引擎配置（构造器式，避免核心模块依赖 Spring）。
 *
 * @since 4.0.0.51
 * @author CH
 */
public final class TaskEngineSetting {

    /**
     * 节点标识
     */
    private String nodeId = "local";

    /**
     * 全局最大并发
     */
    private int maxRunning = 16;

    /**
     * 受理队列容量
     */
    private int queueCapacity = 1024;

    /**
     * 默认超时（任务未声明时使用），空表示不限
     */
    private Duration defaultTimeout;

    /**
     * 完成记录保留条数
     */
    private int retainCompleted = 1000;

    /**
     * 构造。
     */
    public TaskEngineSetting() {
    }

    /**
     * 节点标识。
     *
     * @return 标识
     */
    public String nodeId() {
        return nodeId;
    }

    /**
     * 设置节点标识。
     *
     * @param value 标识
     * @return 当前配置
     */
    public TaskEngineSetting nodeId(String value) {
        this.nodeId = value == null || value.isBlank() ? "local" : value;
        return this;
    }

    /**
     * 全局最大并发。
     *
     * @return 并发
     */
    public int maxRunning() {
        return maxRunning;
    }

    /**
     * 设置全局最大并发。
     *
     * @param value 并发
     * @return 当前配置
     */
    public TaskEngineSetting maxRunning(int value) {
        this.maxRunning = value <= 0 ? 16 : value;
        return this;
    }

    /**
     * 队列容量。
     *
     * @return 容量
     */
    public int queueCapacity() {
        return queueCapacity;
    }

    /**
     * 设置队列容量。
     *
     * @param value 容量
     * @return 当前配置
     */
    public TaskEngineSetting queueCapacity(int value) {
        this.queueCapacity = value <= 0 ? 1024 : value;
        return this;
    }

    /**
     * 默认超时。
     *
     * @return 超时，可为空
     */
    public Duration defaultTimeout() {
        return defaultTimeout;
    }

    /**
     * 设置默认超时。
     *
     * @param value 超时
     * @return 当前配置
     */
    public TaskEngineSetting defaultTimeout(Duration value) {
        this.defaultTimeout = value == null || value.isZero() || value.isNegative() ? null : value;
        return this;
    }

    /**
     * 完成记录保留条数。
     *
     * @return 条数
     */
    public int retainCompleted() {
        return retainCompleted;
    }

    /**
     * 设置完成记录保留条数。
     *
     * @param value 条数
     * @return 当前配置
     */
    public TaskEngineSetting retainCompleted(int value) {
        this.retainCompleted = value < 0 ? 1000 : value;
        return this;
    }
}
