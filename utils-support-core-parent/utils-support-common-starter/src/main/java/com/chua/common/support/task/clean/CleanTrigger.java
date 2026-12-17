package com.chua.common.support.task.clean;

import java.util.Map;

/**
 * 清理触发 SPI：决定「什么时候执行清理」，与「清理什么」的 {@link CleanProvider} 分离。
 *
 * <p>多个触发实现可同时启用（初始化配置里列多个名字），由 {@link CleanFlow} 统一启停。
 * 实现分两类：</p>
 * <ul>
 *   <li>{@link #autoStart()} = true：由 {@code start(...)} 自行驱动（定时、时间轮、阈值轮询）；</li>
 *   <li>{@link #autoStart()} = false：由业务链路回调（查询、写入、手动端点）。</li>
 * </ul>
 *
 * <p>SPI 索引：{@code META-INF/extensions/com.chua.common.support.task.clean.CleanTrigger}。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
public interface CleanTrigger {

    /**
     * 触发器名称（SPI 别名，如 {@code scheduled} / {@code query} / {@code on-write}）。
     *
     * @return 名称
     */
    String name();

    /**
     * 是否由触发器自行驱动（true 时 {@link CleanFlow} 会在启动阶段调用 {@link #start}）。
     *
     * @return 自驱动返回 true
     */
    default boolean autoStart() {
        return false;
    }

    /**
     * 启动触发器。
     *
     * @param flow    清理编排器（用于执行清理）
     * @param policy  清理策略
     * @param options 初始化配置（可为空；实现按自己的键读取，如 {@code interval-ms}、{@code every-n}）
     */
    default void start(CleanFlow flow, CleanPolicy policy, Map<String, String> options) {
    }

    /**
     * 停止触发器并释放资源（幂等）。
     */
    default void stop() {
    }

    /**
     * 写入回调：存储每写入一批数据后调用，供 {@code on-write} 类触发器计数。
     *
     * @param flow    清理编排器
     * @param policy  清理策略
     * @param written 本次写入条数
     */
    default void onWrite(CleanFlow flow, CleanPolicy policy, int written) {
    }

    /**
     * 查询回调：存储每次查询后调用，供 {@code query} 类触发器顺带清理。
     *
     * @param flow   清理编排器
     * @param policy 清理策略
     */
    default void onQuery(CleanFlow flow, CleanPolicy policy) {
    }
}
