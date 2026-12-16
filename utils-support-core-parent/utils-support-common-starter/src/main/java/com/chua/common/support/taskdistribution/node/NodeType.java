package com.chua.common.support.taskdistribution.node;

/**
 * 节点类型：决定一个节点能不能派发任务、能不能执行任务。
 *
 * <p>派发与执行不是互斥角色——同一个节点可以既派发又执行（{@link #BOTH}，缺省），
 * 这样单机部署与「派发节点掉线后仍能本地执行」都不需要额外配置。</p>
 *
 * <p>约定：</p>
 * <ul>
 *     <li>{@link #DISPATCH}：只能作为派发方发起远端派发，不接工作端任务。</li>
 *     <li>{@link #EXECUTE}：只作为工作端执行，不参与节点选择（不会被选为派发目标）。</li>
 *     <li>{@link #BOTH}：既派发又执行（缺省，保持历史行为）。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
public enum NodeType {

    /**
     * 只派发
     */
    DISPATCH,

    /**
     * 只执行
     */
    EXECUTE,

    /**
     * 既派发又执行（缺省）
     */
    BOTH;

    /**
     * 是否允许作为派发方（发起远端派发）。
     *
     * @return true 表示可以派发
     */
    public boolean canDispatch() {
        return this != EXECUTE;
    }

    /**
     * 是否允许作为工作端执行任务。
     *
     * @return true 表示可以执行
     */
    public boolean canExecute() {
        return this != DISPATCH;
    }

    /**
     * 解析节点类型，空值或非法值回落 {@link #BOTH}。
     *
     * @param value 文本
     * @return 节点类型
     */
    public static NodeType of(String value) {
        if (value == null || value.isBlank()) {
            return BOTH;
        }
        try {
            return NodeType.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException ignored) {
            return BOTH;
        }
    }
}
