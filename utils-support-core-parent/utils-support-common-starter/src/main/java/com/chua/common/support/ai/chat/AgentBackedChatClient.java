package com.chua.common.support.ai.chat;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentResponse;
import com.chua.common.support.ai.agent.AgentStreamEvent;
import com.chua.common.support.utils.StringUtils;

import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 把任意 {@link Agent} 适配成 {@link ChatClient}，使其能作为其它 Agent 的子 Agent 参与编排。
 *
 * <p>{@code AgentTaskOrchestrator} 执行子任务的契约是 {@code ChatClient}
 * （{@code task.client().chat(..)}），而 CLI 类 Agent 只实现 {@code Agent}。
 * 本适配器补上这层壳。</p>
 *
 * <h3>为什么每轮新建 Agent</h3>
 * <p>{@code AbstractCliAgent} 用 CAS 保证「同一实例不能并发跑两轮」，并发或复用实例会直接抛
 * {@code IllegalStateException}。因此这里接收的是<b>工厂</b>而不是实例：每次 {@link #chatSync}
 * 或 {@link #chat} 都新建一个，用完即关。这样 FAN_OUT 并行执行多个子任务也不会互相踩。</p>
 *
 * <h3>会话连续性</h3>
 * <p>每轮新建意味着原生会话 ID 不会自动延续。需要多轮记忆时，由工厂内部把上一轮的
 * sessionId 与 runtime state 传给新实例（见 {@link Supplier} 的使用方）。</p>
 *
 * <h3>与 {@link AgentChatClient} 的区别</h3>
 * <p>后者把 {@code chatSync} 的结果包成单帧（START → STREAMING → STOP），不是真流式；
 * 本类覆盖 {@code chat} 直接消费 {@code runStream} 的增量事件，因此思考、工具步骤
 * 都能实时转成 {@link ChatResponse}。</p>
 *
 * @author CH
 */
public final class AgentBackedChatClient implements ChatClient {

    /** 每轮新建 Agent 的工厂。 */
    private final Supplier<Agent> factory;

    /** 展示用模型名。 */
    private final String model;

    /**
     * 构造。
     *
     * @param factory Agent 工厂，每轮调用一次，不能为 null
     * @param model   展示用模型名，可为空
     */
    public AgentBackedChatClient(Supplier<Agent> factory, String model) {
        this.factory = Objects.requireNonNull(factory, "factory");
        this.model = StringUtils.isBlank(model) ? "agent" : model;
    }

    /**
     * 用固定实例构造；每次调用都会使用同一个 Agent。
     *
     * <p><b>注意</b>：本构造不解决单活回合冲突，只适合严格串行调用的场景。
     * 并发或重复调用请改用工厂版本。</p>
     *
     * @param agent 固定 Agent 实例
     * @param model 展示用模型名
     * @return 适配器
     */
    public static AgentBackedChatClient of(Agent agent, String model) {
        Objects.requireNonNull(agent, "agent");
        return new AgentBackedChatClient(() -> agent, model);
    }

    /**
     * 同步调用一轮。
     *
     * @param prompt 用户输入
     * @return 助手输出
     */
    @Override
    public String chatSync(String prompt) {
        Agent agent = factory.get();
        try {
            AgentResponse response = agent.run(prompt);
            return response == null || response.getOutput() == null ? "" : response.getOutput();
        } finally {
            closeQuietly(agent);
        }
    }

    /**
     * 流式调用一轮，把 Agent 事件映射为 {@link ChatResponse}。
     *
     * @param prompt     用户输入
     * @param consumer   增量回调
     * @param onComplete 完成回调
     * @param onError    失败回调
     */
    @Override
    public void chat(String prompt, Consumer<ChatResponse> consumer,
                     Runnable onComplete, Consumer<Throwable> onError) {
        Agent agent;
        try {
            agent = factory.get();
        } catch (RuntimeException e) {
            consumer.accept(ChatResponse.builder()
                    .state(ChatResponse.State.ERROR)
                    .errorMessage(e.getMessage())
                    .build());
            onError.accept(e);
            return;
        }
        try {
            consumer.accept(ChatResponse.builder().state(ChatResponse.State.START).build());
            agent.runStream(prompt).subscribe(
                    event -> forward(event, consumer),
                    error -> {
                        consumer.accept(ChatResponse.builder()
                                .state(ChatResponse.State.ERROR)
                                .errorMessage(error.getMessage())
                                .build());
                        onError.accept(error);
                    },
                    () -> {
                        consumer.accept(ChatResponse.builder().state(ChatResponse.State.STOP).build());
                        onComplete.run();
                    });
        } catch (RuntimeException e) {
            consumer.accept(ChatResponse.builder()
                    .state(ChatResponse.State.ERROR)
                    .errorMessage(e.getMessage())
                    .build());
            onError.accept(e);
        } finally {
            closeQuietly(agent);
        }
    }

    /**
     * 把一条 Agent 事件转成 ChatResponse。
     *
     * @param event    Agent 事件
     * @param consumer 增量回调
     */
    private static void forward(AgentStreamEvent event, Consumer<ChatResponse> consumer) {
        if (event == null || event.getType() == null) {
            return;
        }
        switch (event.getType()) {
            case REASONING_DELTA -> {
                if (StringUtils.isNotEmpty(event.getDelta())) {
                    consumer.accept(ChatResponse.builder()
                            .state(ChatResponse.State.STREAMING)
                            .content(event.getDelta())
                            .build());
                }
            }
            case THINKING_DELTA -> {
                if (StringUtils.isNotEmpty(event.getDelta())) {
                    consumer.accept(ChatResponse.builder()
                            .state(ChatResponse.State.STREAMING)
                            .reasoningContent(event.getDelta())
                            .build());
                }
            }
            case TOOL_START -> consumer.accept(ChatResponse.builder()
                    .state(ChatResponse.State.STREAMING)
                    .build());
            case TOOL_RESULT -> consumer.accept(ChatResponse.builder()
                    .state(ChatResponse.State.STREAMING)
                    .build());
            case COMPLETE -> {
                if (event.getUsage() != null) {
                    consumer.accept(ChatResponse.builder()
                            .state(ChatResponse.State.STREAMING)
                            .usage(event.getUsage())
                            .build());
                }
            }
            default -> {
                // TRACE 等事件不对应 ChatResponse，忽略
            }
        }
    }

    /**
     * 静默关闭，关闭失败不影响调用结果。
     *
     * @param agent Agent 实例
     */
    private static void closeQuietly(Agent agent) {
        try {
            agent.close();
        } catch (RuntimeException ignored) {
            // 关闭失败不改变本轮结果
        }
    }

    /** @return 展示用模型名 */
    @Override
    public String getModel() {
        return model;
    }

    /** @return 客户端标识，供编排层区分同模型的不同子 Agent */
    @Override
    public String getApiKey() {
        return null;
    }

    /** @return 基址；Agent 适配器无固定基址 */
    @Override
    public String getBaseUrl() {
        return null;
    }
}