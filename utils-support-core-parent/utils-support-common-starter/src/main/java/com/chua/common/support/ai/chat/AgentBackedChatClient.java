package com.chua.common.support.ai.chat;

import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentResponse;
import com.chua.common.support.ai.agent.AgentRuntimeStateProvider;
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
     * 构造一个<b>多轮会话连续</b>的适配器。
     *
     * <p>每轮仍新建 Agent（避开单活回合限制），但两件事保证原生会话续得上：</p>
     * <ol>
     *   <li>固定 {@code businessSession}：CLI 侧的状态命名空间由
     *       {@code (provider, workspace, agentId, businessSession, model, endpoint, keyHash)}
     *       推导，businessSession 为空时会退化成每次随机 UUID，会话必断；</li>
     *   <li>共享 {@code stateProvider}：原生会话 ID 存在该 provider 的租约里，
     *       同一 provider + 同一 businessSession 才能在下轮 {@code loadSessionId()} 读回。</li>
     * </ol>
     *
     * <p>两者缺一不可——只给 businessSession 而每轮换新 provider，租约目录不同，
     * 仍然读不到上轮的会话 ID。</p>
     *
     * @param factory        每轮新建 Agent 的工厂，需自行设置 workspace 等不变配置
     * @param stateProvider  由调用方持有并跨轮复用，不能为 null
     * @param businessSession 业务会话标识，不能为空
     * @param model          展示用模型名
     * @return 适配器
     */
    public static AgentBackedChatClient sessionScoped(Supplier<Agent> factory,
                                                     AgentRuntimeStateProvider stateProvider,
                                                     String businessSession, String model) {
        Objects.requireNonNull(factory, "factory");
        Objects.requireNonNull(stateProvider, "stateProvider");
        if (StringUtils.isBlank(businessSession)) {
            throw new IllegalArgumentException("sessionScoped 需要非空 businessSession，"
                    + "否则每轮会退化成随机命名空间、会话无法延续");
        }
        return new AgentBackedChatClient(() -> {
            Agent agent = factory.get();
            agent.sessionId(businessSession);
            agent.runtimeStateProvider(stateProvider);
            return agent;
        }, model);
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
            // 订阅是异步的：不能在本方法返回前关闭子 Agent，否则流还没执行就被关闭，
            // 编排侧只会拿到空答复。关闭推迟到流终止（完成或失败）时。
            java.util.concurrent.atomic.AtomicBoolean sawContent =
                    new java.util.concurrent.atomic.AtomicBoolean();
            agent.runStream(prompt).subscribe(
                    event -> forward(event, consumer, sawContent),
                    error -> {
                        consumer.accept(ChatResponse.builder()
                                .state(ChatResponse.State.ERROR)
                                .errorMessage(error.getMessage())
                                .build());
                        onError.accept(error);
                        closeQuietly(agent);
                    },
                    () -> {
                        consumer.accept(ChatResponse.builder().state(ChatResponse.State.STOP).build());
                        onComplete.run();
                        closeQuietly(agent);
                    });
        } catch (RuntimeException e) {
            consumer.accept(ChatResponse.builder()
                    .state(ChatResponse.State.ERROR)
                    .errorMessage(e.getMessage())
                    .build());
            onError.accept(e);
            closeQuietly(agent);
        }
    }

    /**
     * 把一条 Agent 事件转成 ChatResponse。
     *
     * <p>只发 COMPLETE（没有增量正文）的实现按最终输出补一帧正文，否则编排侧会拿到空答复。</p>
     *
     * @param event      Agent 事件
     * @param consumer   增量回调
     * @param sawContent 是否已经转发过正文增量
     */
    private static void forward(AgentStreamEvent event, Consumer<ChatResponse> consumer,
                                java.util.concurrent.atomic.AtomicBoolean sawContent) {
        if (event == null || event.getType() == null) {
            return;
        }
        switch (event.getType()) {
            case REASONING_DELTA -> {
                if (StringUtils.isNotEmpty(event.getDelta())) {
                    sawContent.set(true);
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
                if (!sawContent.get() && StringUtils.isNotEmpty(event.getToolOutput())) {
                    sawContent.set(true);
                    consumer.accept(ChatResponse.builder()
                            .state(ChatResponse.State.STREAMING)
                            .content(event.getToolOutput())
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