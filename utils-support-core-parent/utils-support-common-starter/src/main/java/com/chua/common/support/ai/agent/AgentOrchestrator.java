package com.chua.common.support.ai.agent;

import reactor.core.publisher.Flux;

/**
 * 多 Agent 编排器契约。
 *
 * <p>把多个 {@link Agent} 按 {@link AgentOrchestrationRequest.Mode} 组合执行：</p>
 * <ul>
 *   <li>PIPELINE — 串行链：前一个 Agent 的输出作为后一个的输入；</li>
 *   <li>FAN_OUT — 并行扇出：所有 Agent 执行同一输入，结果按声明顺序聚合。</li>
 * </ul>
 *
 * <p>同步与流式入口使用相同聚合器。流式入口即时转发子 Agent 的工具、思考与轨迹，
 * 子正文保存在对应步骤结果中，最终只发送一次聚合正文与 COMPLETE。
 * 失败、取消、等待审批或结构化提问时停止编排，不以空结果继续执行。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public interface AgentOrchestrator {

    /**
     * 同步编排执行。
     *
     * @param request 编排请求，不应为 null
     * @return 聚合响应；有序子输出保存在 metadata，用量按已知 Token 汇总且不混加不同币种费用
     */
    AgentResponse orchestrate(AgentOrchestrationRequest request);

    /**
     * 流式编排执行。
     *
     * <p>转发各子 Agent 的 THINKING/TOOL/TRACE 进度事件；每个 Agent 的正文保存在
     * 对应的 {@code delegate_*} 工具结果中，子 COMPLETE 不向外重复发送。
     * 所有子任务成功后输出一次有序聚合 REASONING_DELTA 和带聚合用量的 COMPLETE，
     * 因此按正文增量读取的调用方得到的结果与同步入口一致。未知用量保持未知。</p>
     *
     * @param request 编排请求，不应为 null
     * @return 事件流
     */
    Flux<AgentStreamEvent> orchestrateStream(AgentOrchestrationRequest request);
}
