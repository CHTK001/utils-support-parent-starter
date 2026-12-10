package com.chua.asynctask.runtime;

/**
 * 任务冲突策略。
 *
 * <p>同一个 {@code exclusiveKey} 已有任务在跑时的处置方式。调度器（如 job 的
 * 「上一轮未结束则跳过本拍」）用它表达并发策略，而不必自己维护「正在运行」集合。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public enum OnConflict {

    /**
     * 跳过: 本次不执行，终态 SKIPPED，不计入失败
     */
    SKIP,

    /**
     * 拒绝: 提交直接失败，抛出 {@code TaskRejectedException}
     */
    REJECT
}
