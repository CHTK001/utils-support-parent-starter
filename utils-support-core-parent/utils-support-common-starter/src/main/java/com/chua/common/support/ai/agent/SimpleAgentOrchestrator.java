package com.chua.common.support.ai.agent;

import reactor.core.publisher.Flux;

/**
 * 默认多 Agent 编排入口，统一委托公共任务执行内核。
 *
 * <p>PIPELINE 串行传递前序输出，FAN_OUT 最多四个子任务并发且按声明顺序聚合。
 * 同步与流式使用相同聚合器；子工具、思考与轨迹事件即时转发，子正文保存在步骤结果中，
 * 最终正文只输出一次。错误、取消、等待审批或提问均停止编排，不会以空结果继续执行。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public class SimpleAgentOrchestrator implements AgentOrchestrator {

    /** 共享无状态入口。 */
    public static final SimpleAgentOrchestrator INSTANCE = new SimpleAgentOrchestrator();

    @Override
    public AgentResponse orchestrate(AgentOrchestrationRequest request) {
        return AgentTaskOrchestrator.run(request);
    }

    @Override
    public Flux<AgentStreamEvent> orchestrateStream(AgentOrchestrationRequest request) {
        return AgentTaskOrchestrator.runStream(request);
    }
}
