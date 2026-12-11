package com.chua.common.support.ai.chat;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentDefinition;
import com.chua.common.support.ai.agent.AgentMode;
import com.chua.common.support.ai.agent.AgentResponse;
import com.chua.common.support.ai.agent.AgentStreamEvent;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * {@link AgentBackedChatClient} 的门户测试：只经 {@code chat} / {@code chatSync} 观测
 * 事件到正文的映射，覆盖「有增量正文」与「只发 COMPLETE」两种实现。
 *
 * @author CH
 */
class AgentBackedChatClientTest {

    /**
     * 有增量正文时只转发增量，不用 COMPLETE 重复补正文。
     */
    @Test
    void forwardsDeltaWithoutDuplicatingCompleteText() {
        Agent agent = agent(input -> Flux.just(
                AgentStreamEvent.reasoningDelta("agent", "AB"),
                AgentStreamEvent.builder().type(AgentStreamEvent.Type.COMPLETE)
                        .agentId("agent").toolOutput("AB").build()));

        List<String> content = chat(agent);

        assertEquals(List.of("AB"), content, "只应有一帧正文，COMPLETE 不得重复");
    }

    /**
     * 只发 COMPLETE 的实现必须补一帧正文，否则编排侧拿到空答复。
     */
    @Test
    void emitsCompleteOutputWhenNoDeltaArrived() {
        Agent agent = agent(input -> Flux.just(
                AgentStreamEvent.builder().type(AgentStreamEvent.Type.COMPLETE)
                        .agentId("agent").toolOutput("FINAL").build()));

        List<String> content = chat(agent);

        assertEquals(List.of("FINAL"), content, "COMPLETE 必须补正文");
    }

    /**
     * COMPLETE 没有输出时不得凭空造正文。
     */
    @Test
    void emitsNothingWhenCompleteHasNoOutput() {
        Agent agent = agent(input -> Flux.just(
                AgentStreamEvent.builder().type(AgentStreamEvent.Type.COMPLETE)
                        .agentId("agent").build()));

        assertEquals(List.of(), chat(agent), "没有输出就不应产生正文帧");
    }

    /**
     * 同步入口同样返回 Agent 的真实输出。
     */
    @Test
    void chatSyncReturnsAgentOutput() {
        Agent agent = agent(input -> Flux.just(
                AgentStreamEvent.builder().type(AgentStreamEvent.Type.COMPLETE)
                        .agentId("agent").toolOutput("SYNC").build()));

        assertEquals("SYNC", new AgentBackedChatClient(() -> agent, "agent").chatSync("P"));
    }

    /* ---------------- fixtures ---------------- */

    /**
     * 收集所有正文帧的内容。
     *
     * @param agent 被测 Agent
     * @return 正文帧内容
     */
    private static List<String> chat(Agent agent) {
        List<String> content = new CopyOnWriteArrayList<>();
        AtomicBoolean completed = new AtomicBoolean();
        new AgentBackedChatClient(() -> agent, "agent").chat("P",
                response -> {
                    if (response.getState() == ChatResponse.State.STREAMING
                            && response.getContent() != null) {
                        content.add(response.getContent());
                    }
                },
                () -> completed.set(true),
                error -> fail("不应失败: " + error));
        assertTrue(completed.get(), "必须收到完成回调");
        return content;
    }

    /**
     * 构造按输入产出事件流的假 Agent。
     *
     * @param streams 事件流工厂
     * @return Agent
     */
    private static Agent agent(Function<String, Flux<AgentStreamEvent>> streams) {
        return new Agent() {
            @Override
            public Agent mode(AgentMode value) {
                return this;
            }

            @Override
            public Set<String> supportedFeatures() {
                return Set.of("mode:SINGLE");
            }

            @Override
            public AgentResponse run(String input) {
                return AgentResponse.builder().output("SYNC").build();
            }

            @Override
            public Flux<AgentStreamEvent> runStream(String input) {
                return streams.apply(input);
            }

            @Override
            public AgentDefinition getDefinition() {
                return AgentDefinition.builder().id("agent").name("agent").build();
            }
        };
    }
}
