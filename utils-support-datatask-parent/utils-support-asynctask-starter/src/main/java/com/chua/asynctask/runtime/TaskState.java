package com.chua.asynctask.runtime;

/**
 * 任务状态。
 *
 * <p>状态迁移的合法性集中在 {@link TaskStateMachine}，业务侧只读本枚举，不做状态赋值。
 * 终态一旦写入即不可变更（CAS 保证），后到的终态写入被丢弃。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public enum TaskState {

    /**
     * 已创建: 已受理但尚未进入队列（提交瞬间的中间态）
     */
    CREATED,

    /**
     * 排队中: 已进入 reactor 受理队列，等待执行名额
     */
    QUEUED,

    /**
     * 冷却中: 命中冷却窗口，等待到期后重新排队
     */
    COOLING,

    /**
     * 执行中: 已拿到名额并进入处理器调用
     */
    RUNNING,

    /**
     * 取消中: 已收到取消请求，等待执行线程响应
     */
    CANCELLING,

    /**
     * 成功: 全部重播轮次完成
     */
    SUCCEEDED,

    /**
     * 失败: 处理器或过滤器抛出异常，或返回失败结果
     */
    FAILED,

    /**
     * 超时: 超过 {@code timeout} 未结束，已尝试中断执行线程
     */
    TIMEOUT,

    /**
     * 已取消: 取消请求已生效（未执行或执行线程已退出）
     */
    CANCELLED,

    /**
     * 已跳过: 命中互斥或冷却放弃策略，未执行且不计为失败
     */
    SKIPPED;

    /**
     * 是否终态。
     *
     * @return 终态返回 true
     */
    public boolean terminal() {
        return this == SUCCEEDED || this == FAILED || this == TIMEOUT || this == CANCELLED || this == SKIPPED;
    }
}
