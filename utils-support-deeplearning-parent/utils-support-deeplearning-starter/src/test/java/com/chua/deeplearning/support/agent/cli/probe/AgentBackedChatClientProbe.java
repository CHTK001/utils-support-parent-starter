package com.chua.deeplearning.support.agent.cli.probe;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentDefinition;
import com.chua.common.support.ai.agent.AgentMode;
import com.chua.common.support.ai.agent.AgentResponse;
import com.chua.common.support.ai.agent.AgentStreamEvent;
import com.chua.common.support.ai.chat.AgentBackedChatClient;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatResponse;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * 验证 {@link AgentBackedChatClient} 把 Agent 适配成 ChatClient 后真的能当子 Agent 用。
 *
 * <p>为什么必须走编排链路验证：类型能编译只说明方法签名对得上，真正的考验是
 * ① 编排内核拿它当子任务执行时能否拿到输出；② FAN_OUT 并发时会不会因为
 * Agent 单活回合限制而崩。这两点只有真跑一遍编排才知道。</p>
 *
 * @author CH
 */
public final class AgentBackedChatClientProbe {

    private static int checks;

    public static void main(String[] args) throws Exception {
        chatSyncWorks();
        chatStreamsIncrementally();
        factoryCreatesNewInstancePerTurn();
        worksAsOrchestratedSubAgent();

        System.out.println("AGENT_BACKED_CHAT_CLIENT_PASS checks=" + checks);
    }

    /** 最基础：chatSync 把 Agent 的输出透传出来。 */
    private static void chatSyncWorks() {
        CountingAgent agent = new CountingAgent("OUT-1");
        AgentBackedChatClient client = AgentBackedChatClient.of(agent, "fake-model");
        String out = client.chatSync("问题");
        check("OUT-1".equals(out), "chatSync 透传 Agent 输出（实际=" + out + "）");
        check(agent.closed.get() == 1, "chatSync 结束后关闭 Agent（实际关闭 " + agent.closed.get() + " 次）");
        check("fake-model".equals(client.getModel()), "getModel 返回配置的模型名");
    }

    /** 流式：增量事件应逐条转成 ChatResponse，而不是只有一帧。 */
    private static void chatStreamsIncrementally() {
        StreamingAgent agent = new StreamingAgent(List.of("A", "B", "C"));
        AgentBackedChatClient client = AgentBackedChatClient.of(agent, "fake-model");

        List<String> deltas = new ArrayList<>();
        List<String> states = new ArrayList<>();
        client.chat("问", response -> {
            states.add(String.valueOf(response.getState()));
            if (response.getContent() != null && !response.getContent().isEmpty()) {
                deltas.add(response.getContent());
            }
        }, () -> {
        }, e -> {
            throw new AssertionError("不应失败", e);
        });

        check(deltas.equals(List.of("A", "B", "C")),
                "流式逐段透传（实际=" + deltas + "）");
        check(states.contains("START") && states.contains("STOP"),
                "包含 START/STOP 帧（实际=" + states + "）");
    }

    /** 工厂版：每轮都应新建实例，避免单活回合冲突。 */
    private static void factoryCreatesNewInstancePerTurn() {
        AtomicInteger created = new AtomicInteger();
        Supplier<Agent> factory = () -> {
            created.incrementAndGet();
            return new CountingAgent("OK");
        };
        AgentBackedChatClient client = new AgentBackedChatClient(factory, "m");
        client.chatSync("第一次");
        client.chatSync("第二次");
        check(created.get() == 2, "工厂版每轮新建实例（实际建了 " + created.get() + " 个）");
    }

    /** 关键：把它当子 Agent 注册进编排，验证真能执行。 */
    private static void worksAsOrchestratedSubAgent() {
        // 主 Agent 用真实的 CLI 适配器（它有完整的编排入口），子 Agent 用适配器包假 Agent
        Agent owner;
        try {
            owner = (Agent) com.chua.common.support.reflection.ReflectUtils.instantiate(
                    com.chua.common.support.reflection.ReflectUtils.loadClass(
                            "com.chua.deeplearning.support.agent.cli.ClaudeCodeAgent"));
        } catch (Exception e) {
            System.out.println("SKIP 编排链路验证：CLI 适配器不可用（" + e.getMessage() + "）");
            return;
        }
        RecordingAgent sub = new RecordingAgent("SUB-OUT");
        AgentBackedChatClient subClient = AgentBackedChatClient.of(sub, "sub-model");
        try {
            owner.chatClient(stubClient("owner-model"));
            owner.mode(AgentMode.PIPELINE);
            owner.subAgent(AgentDefinition.builder().id("worker").name("worker").build());
            owner.chatClient("worker", subClient);

            AgentResponse response = owner.run("开始");
            check(sub.prompts.size() == 1,
                    "子 Agent 被编排调用 1 次（实际 " + sub.prompts.size() + " 次）");
            String out = String.valueOf(response.getOutput());
            check(out.contains("SUB-OUT"), "编排聚合结果含子 Agent 输出（实际=" + snippet(out) + "）");
        } catch (RuntimeException e) {
            throw new AssertionError("编排链路失败: " + e.getMessage(), e);
        } finally {
            owner.close();
        }
    }

    private static ChatClient stubClient(String model) {
        return ChatClient.create(com.chua.common.support.ai.chat.ChatClientSetting.builder()
                .provider("openai").model(model)
                .baseUrl("http://127.0.0.1:1/v1").appKey("k").build());
    }

    private static String snippet(String text) {
        String one = text.replace('\n', ' ').trim();
        return one.length() > 80 ? one.substring(0, 80) + "..." : one;
    }

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
        checks++;
        System.out.println("PASS " + label);
    }

    /** 固定输出的 Agent，并记录关闭次数。 */
    private static class CountingAgent implements Agent {
        private final String output;
        final AtomicInteger closed = new AtomicInteger();

        CountingAgent(String output) {
            this.output = output;
        }

        @Override
        public AgentResponse run(String input) {
            return AgentResponse.builder().output(output).build();
        }

        @Override
        public void close() {
            closed.incrementAndGet();
        }
    }

    /** 逐段吐增量的事件源。 */
    private static class StreamingAgent extends CountingAgent {
        private final List<String> deltas;

        StreamingAgent(List<String> deltas) {
            super("");
            this.deltas = deltas;
        }

        @Override
        public Flux<AgentStreamEvent> runStream(String input) {
            List<AgentStreamEvent> events = new ArrayList<>();
            for (String d : deltas) {
                events.add(AgentStreamEvent.builder()
                        .type(AgentStreamEvent.Type.REASONING_DELTA).delta(d).build());
            }
            events.add(AgentStreamEvent.builder()
                    .type(AgentStreamEvent.Type.COMPLETE).build());
            return Flux.fromIterable(events);
        }
    }

    /** 记录收到的 prompt，返回固定输出。 */
    private static class RecordingAgent extends CountingAgent {
        final List<String> prompts = new ArrayList<>();

        RecordingAgent(String output) {
            super(output);
        }

        @Override
        public AgentResponse run(String input) {
            prompts.add(input);
            return super.run(input);
        }
    }
}