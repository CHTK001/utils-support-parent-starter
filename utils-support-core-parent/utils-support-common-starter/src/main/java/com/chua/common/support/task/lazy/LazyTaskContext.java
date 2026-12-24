package com.chua.common.support.task.lazy;

/**
 * Lazy 聚合任务的执行上下文：供数据转换插件与事件插件读取任务标识与本次处理时间。
 *
 * @param taskId       任务标识
 * @param plugin       事件插件名（自动路由时为命中的插件名）
 * @param converter    数据转换器名（自动选择时为 map/json/bean；显式配置时为其名称）
 * @param now          本次处理的当前时间（毫秒时间戳，供缺失事件时间兜底）
 * @author CH
 * @since 4.0.0.52
 */
public record LazyTaskContext(String taskId, String plugin, String converter, long now) {

    /**
     * 紧凑构造器：任务标识必填。
     *
     * @param taskId    任务标识
     * @param plugin    事件插件名
     * @param converter 数据转换器名
     * @param now       当前时间（毫秒）
     */
    public LazyTaskContext {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("LazyTaskContext.taskId 不能为空");
        }
    }
}
