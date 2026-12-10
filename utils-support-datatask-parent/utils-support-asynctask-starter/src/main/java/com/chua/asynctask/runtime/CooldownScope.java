package com.chua.asynctask.runtime;

/**
 * 冷却作用域。
 *
 * <p>决定「冷却键」取任务本身还是处理器名：任务级冷却只约束同一个任务实例的连续重播，
 * 处理器级冷却约束同类任务全局互斥（如打同一个上游接口的导出任务）。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public enum CooldownScope {

    /**
     * 任务级: 冷却键 = taskId，只约束同一任务的重播间隔
     */
    TASK,

    /**
     * 处理器级: 冷却键 = handler 名，约束同类任务全局间隔
     */
    HANDLER
}
