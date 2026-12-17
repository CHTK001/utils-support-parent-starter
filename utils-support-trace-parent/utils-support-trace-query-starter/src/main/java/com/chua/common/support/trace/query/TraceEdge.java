package com.chua.common.support.trace.query;

/**
 * 服务链路关系边（不可变值对象）：从本地出发的一条「来源 → 目标」调用关系。
 *
 * <p>由 {@link TraceQuery#topology(int)} 从已记录节点聚合而来：来源取节点属性 {@code service}
 * （缺省为 {@code local}），目标取属性 {@code peer}（缺省为节点名称 {@code name}）。
 * 只做本地视角汇总，不还原服务端拓扑（那需要跨实例数据）。</p>
 *
 * @param from        来源（本机服务/应用标识）
 * @param to          目标（下游服务、库、队列、外部 API …）
 * @param calls       调用次数
 * @param errors      异常次数
 * @param avgCostMillis 平均耗时（毫秒，已结束节点才算）
 * @param lastSeen    最近一次调用的开始时刻（毫秒时间戳）
 * @author CH
 * @since 4.0.0.51
 */
public record TraceEdge(String from, String to, long calls, long errors, long avgCostMillis, long lastSeen) {

    /**
     * 错误率（0~1）。
     *
     * @return 错误率；无调用返回 0
     */
    public double errorRate() {
        return calls <= 0 ? 0D : (double) errors / calls;
    }
}
