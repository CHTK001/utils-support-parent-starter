package com.chua.common.support.concurrent.threadflow;

/**
 * 多任务合并策略（整体成败与短路取消的唯一判定口径）。
 *
 * <p>由 {@link ThreadFlow} 的聚合执行与 {@link ThreadScope} 两个实现共用，
 * 判定逻辑集中在 {@link ThreadStrategySupport}，各实现不得各自发明语义。</p>
 *
 * <table border="1">
 *   <caption>策略语义</caption>
 *   <tr><th>策略</th><th>整体成功条件</th><th>是否提前短路取消剩余</th><th>阈值含义</th></tr>
 *   <tr><td>{@link #ALL_SUCCESS}</td><td>全部成功</td><td>是（任一失败即取消）</td><td>无</td></tr>
 *   <tr><td>{@link #ANY_SUCCESS}</td><td>至少一个成功</td><td>是（首个成功即取消）</td><td>无</td></tr>
 *   <tr><td>{@link #ANY_FAIL}</td><td>无任何失败</td><td>是（首个失败即取消）</td><td>无</td></tr>
 *   <tr><td>{@link #N_SUCCESS}</td><td>成功数 ≥ 阈值</td><td>是（达标即取消）</td><td>成功个数</td></tr>
 *   <tr><td>{@link #N_FAIL}</td><td>失败数 &lt; 阈值</td><td>是（失败达阈值即取消）</td><td>失败个数</td></tr>
 *   <tr><td>{@link #ALL_DONE}</td><td>全部完成且无失败</td><td>否（跑完全部，用于"必须都跑一遍"）</td><td>无</td></tr>
 *   <tr><td>{@link #MAJORITY}</td><td>成功数 &gt; 总数一半</td><td>是（胜负已定即取消）</td><td>无</td></tr>
 *   <tr><td>{@link #SUCCESS_PERCENT}</td><td>成功百分比 ≥ 阈值</td><td>是（命中即取消）</td><td>百分数 1~100</td></tr>
 *   <tr><td>{@link #FIRST_COMPLETED}</td><td>最先完成的任务成功</td><td>是（首个落定即取消其余）</td><td>无</td></tr>
 * </table>
 *
 * @author CH
 * @since 2026/08/15
 */
public enum ThreadStrategy {

    /**
     * 全部成功才视为整体成功；任一失败立即取消剩余任务。
     */
    ALL_SUCCESS,

    /**
     * 任意一个任务成功即视为整体成功；首个成功即取消剩余任务。
     */
    ANY_SUCCESS,

    /**
     * 任意一个任务失败即视为整体失败；首个失败即取消剩余任务。
     */
    ANY_FAIL,

    /**
     * 累计 N 个任务失败即视为整体失败（{@link ThreadFlow#threshold(int)} 指定 N）。
     */
    N_FAIL,

    /**
     * 累计 N 个任务成功即视为整体成功（{@link ThreadFlow#threshold(int)} 指定 N）。
     */
    N_SUCCESS,

    /**
     * 全部任务都跑完才收口，全程不因失败取消；整体成功 = 无失败。
     *
     * <p>用于「必须都执行一遍」的场景（清理、上报、批量写），失败不影响其余任务继续执行。</p>
     */
    ALL_DONE,

    /**
     * 多数成功即视为整体成功（成功数 &gt; 总数一半）；胜负已定时取消剩余任务。
     */
    MAJORITY,

    /**
     * 成功百分比达到阈值即视为整体成功（{@link ThreadFlow#threshold(int)} 传 1~100）。
     *
     * <p>例：10 个任务、阈值 80 表示至少 8 个成功。</p>
     */
    SUCCESS_PERCENT,

    /**
     * 最先完成的任务决定整体成败，其余任务立即取消（竞速/冗余调用场景）。
     */
    FIRST_COMPLETED
}
