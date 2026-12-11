package com.chua.common.support.ai.agent;

import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import com.chua.common.support.ai.chat.ChatResponse;
import com.chua.common.support.utils.StringUtils;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 整体编排门面：一个入口统一「主 Agent + 从 Agent」与「多 Agent 协作」两种形态。
 *
 * <p>与 {@link RouterAgent} 的区别在于<b>上下文策略</b>而不是拓扑：</p>
 * <ul>
 *   <li>{@link ContextMode#SHARED}（默认）— 主 Agent 统筹整体上下文。每次调用从 Agent
 *       前，把主 Agent 指令、总体目标与已完成步骤拼成一段上下文；从 Agent 只做一次
 *       chat 调用（chat 模式，不维护自己的对话状态）。</li>
 *   <li>{@link ContextMode#ISOLATED} — 每个 Agent 独立上下文。从 Agent 只拿到本轮任务，
 *       自己保存自己的历史；跨轮只回放自己的历史，看不到其它 Agent 的目标与输出。</li>
 * </ul>
 *
 * <p>两种拓扑复用 {@link AgentTaskOrchestrator}：{@link AgentMode#PIPELINE} 串行（前一步
 * 输出作为后一步任务），{@link AgentMode#FAN_OUT} 并行（所有 Agent 收到同一输入）。</p>
 *
 * <p>如果已经有现成的主 Agent（自带 {@code subAgent(..)} 与 {@code mode(..)}），用
 * {@link #master(Agent)} 直接挂上，{@link #run(String)} / {@link #runStream(String)} 原样
 * 委托给它；此时不能再注册流程内成员，避免两套编排同时生效。</p>
 *
 * <pre>{@code
 *   // 多 Agent：主 Agent 统筹上下文，从 Agent 以 chat 模式参与
 *   try (AgentFlow flow = AgentFlow.create()
 *           .master("保持计划与已完成步骤一致")
 *           .agent(definition("planner", "拆解任务", plannerClient))
 *           .agent(definition("coder", "按规划实现", coderClient))) {
 *       String answer = flow.run("实现一个 LRU 缓存").getOutput();
 *   }
 *
 *   // 主 Agent 主从：直接委托现成 Agent
 *   try (AgentFlow flow = AgentFlow.create().master(leader)) {
 *       flow.run("整理季度报告");
 *   }
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.55
 */
public final class AgentFlow implements Agent {

    /**
     * 上下文策略。
     */
    public enum ContextMode {
        /**
         * 主 Agent 统筹整体上下文：每次从 Agent 调用都注入主指令、总体目标与已完成步骤。
         */
        SHARED,
        /**
         * 每个 Agent 独立上下文：只拿到本轮任务与自己的历史，不共享其它 Agent 的输出。
         */
        ISOLATED
    }

    /**
     * 一条已完成的调用记录。
     *
     * @param agentId 从 Agent 标识
     * @param task    本轮收到的任务文本（未注入上下文前的原始输入）
     * @param output  本轮输出
     */
    public record FlowTurn(String agentId, String task, String output) {
    }

    /** 流程内成员定义（保持注册顺序）。 */
    private final List<AgentDefinition> members = new ArrayList<>();

    /** 成员标识到原始客户端的映射（包装在调用时按上下文策略选择）。 */
    private final Map<String, ChatClient> rawClients = new LinkedHashMap<>();

    /** 成员标识到每个成员独立历史（仅 ISOLATED 使用，跨轮保留）。 */
    private final Map<String, List<FlowTurn>> isolatedHistory = new ConcurrentHashMap<>();

    /** 主 Agent 统筹指令；仅在 {@link ContextMode#SHARED} 下注入。 */
    private volatile String masterInstruction;

    /** 可选的监督者客户端：每次调用前由它把本轮任务改写为成员可执行的任务。 */
    private volatile ChatClient supervisor;

    /** 可选的真实主 Agent；存在时直接委托，不再使用流程内成员。 */
    private Agent masterAgent;

    /** 编排拓扑，只接受 PIPELINE / FAN_OUT。 */
    private AgentMode mode = AgentMode.PIPELINE;

    /** 上下文策略。 */
    private ContextMode contextMode = ContextMode.SHARED;

    /** 整体上下文（按完成顺序，跨轮保留）。 */
    private final List<FlowTurn> transcript = new CopyOnWriteArrayList<>();

    /** 当前轮的总体目标。 */
    private volatile String goal;

    private AgentFlow() {
    }

    /**
     * 创建流程。
     *
     * @return 新实例
     */
    public static AgentFlow create() {
        return new AgentFlow();
    }

    /**
     * 绑定现成的主 Agent（自带子 Agent 与模式），执行时原样委托。
     *
     * @param agent 主 Agent
     * @return 当前实例
     */
    public AgentFlow master(Agent agent) {
        this.masterAgent = Objects.requireNonNull(agent, "master agent");
        return this;
    }

    /**
     * 设置主 Agent 的统筹指令，注入到共享上下文（{@link ContextMode#SHARED}）。
     *
     * @param instruction 统筹指令，可为空
     * @return 当前实例
     */
    public AgentFlow master(String instruction) {
        this.masterInstruction = instruction;
        return this;
    }

    /**
     * 启用模型驱动的任务改写：每次成员调用前，由监督者按整体上下文把本轮任务改写成
     * 该成员要执行的任务；改写为空时回退原文，不改编排的失败语义。
     *
     * <p>默认不启用。<b>每次成员调用多一次模型请求</b>，按需开启；监督者只看到整体
     * 上下文与待改写任务，不直接产出成员答复。</p>
     *
     * @param client 监督者客户端，传 null 关闭
     * @return 当前实例
     */
    public AgentFlow supervisor(ChatClient client) {
        this.supervisor = client;
        return this;
    }

    /**
     * 是否启用了模型驱动的任务改写。
     *
     * @return 启用时为 true
     */
    public boolean supervised() {
        return supervisor != null;
    }

    /**
     * 追加一个流程内成员；其 {@link AgentDefinition#getChatClient()} 必须非空。
     *
     * @param definition 成员定义
     * @return 当前实例
     */
    public AgentFlow agent(AgentDefinition definition) {
        if (definition == null) {
            throw new IllegalArgumentException("成员定义不能为 null");
        }
        ChatClient client = definition.getChatClient();
        if (client == null) {
            throw new IllegalArgumentException("成员必须通过 chatClient(..) 绑定客户端: "
                    + definition.getId());
        }
        return register(definition, client);
    }

    /**
     * 追加一个「完整 Agent」成员，按 chat 模式接入编排：每轮由工厂新建实例，
     * 因此 FAN_OUT 并行与多轮复用都不会撞单活回合限制。
     *
     * @param definition 成员定义（标识、指令、描述）
     * @param factory    Agent 工厂，每轮调用一次，不能为 null
     * @return 当前实例
     */
    public AgentFlow agent(AgentDefinition definition, java.util.function.Supplier<Agent> factory) {
        if (definition == null) {
            throw new IllegalArgumentException("成员定义不能为 null");
        }
        java.util.Objects.requireNonNull(factory, "agent factory");
        return register(definition, new com.chua.common.support.ai.chat.AgentBackedChatClient(
                factory, definition.getId()));
    }

    /**
     * 追加一个固定 Agent 实例作为成员（按 chat 模式接入）。
     *
     * <p>固定实例只适合严格串行调用；并发（FAN_OUT）或重复运行请改用
     * {@link #agent(AgentDefinition, java.util.function.Supplier)}。</p>
     *
     * @param agent 成员 Agent
     * @return 当前实例
     */
    public AgentFlow agent(Agent agent) {
        java.util.Objects.requireNonNull(agent, "member agent");
        AgentDefinition definition = agent.getDefinition();
        if (definition == null || StringUtils.isBlank(definition.getId())) {
            throw new IllegalArgumentException("成员 Agent 必须带 id 的定义");
        }
        return register(definition, com.chua.common.support.ai.chat.AgentBackedChatClient.of(
                agent, definition.getId()));
    }

    /**
     * 注册成员并校验标识唯一。
     *
     * @param definition 成员定义
     * @param client     实际客户端
     * @return 当前实例
     */
    private AgentFlow register(AgentDefinition definition, ChatClient client) {
        String id = definition.getId();
        if (StringUtils.isBlank(id)) {
            throw new IllegalArgumentException("成员必须设置 id");
        }
        if (rawClients.containsKey(id)) {
            throw new IllegalArgumentException("成员标识重复: " + id);
        }
        members.add(definition);
        rawClients.put(id, client);
        isolatedHistory.put(id, new CopyOnWriteArrayList<>());
        return this;
    }

    /**
     * 批量追加成员，保持列表顺序。
     *
     * @param definitions 成员定义
     * @return 当前实例
     */
    public AgentFlow agents(List<AgentDefinition> definitions) {
        if (definitions != null) {
            for (AgentDefinition definition : definitions) {
                agent(definition);
            }
        }
        return this;
    }

    /**
     * 设置编排拓扑，只接受 {@link AgentMode#PIPELINE} 与 {@link AgentMode#FAN_OUT}。
     *
     * @param value 拓扑
     * @return 当前实例
     */
    @Override
    public AgentFlow mode(AgentMode value) {
        if (value != null && value != AgentMode.PIPELINE && value != AgentMode.FAN_OUT) {
            throw new UnsupportedOperationException("AgentFlow 只支持 PIPELINE / FAN_OUT，收到 " + value);
        }
        if (value != null) {
            this.mode = value;
        }
        return this;
    }

    /**
     * 设置上下文策略。
     *
     * @param value 策略，null 视为 SHARED
     * @return 当前实例
     */
    public AgentFlow contextMode(ContextMode value) {
        this.contextMode = value == null ? ContextMode.SHARED : value;
        return this;
    }

    /**
     * 当前上下文策略。
     *
     * @return 策略
     */
    public ContextMode contextMode() {
        return contextMode;
    }

    /**
     * 当前编排拓扑。
     *
     * @return 拓扑
     */
    public AgentMode mode() {
        return mode;
    }

    /**
     * 已绑定的真实主 Agent。
     *
     * @return 主 Agent 或 null
     */
    public Agent master() {
        return masterAgent;
    }

    /**
     * 整体上下文快照（按完成顺序）。
     *
     * @return 不可变列表
     */
    public List<FlowTurn> transcript() {
        return List.copyOf(transcript);
    }

    /**
     * 清空整体上下文与所有成员的独立历史。
     */
    public void reset() {
        transcript.clear();
        goal = null;
        for (List<FlowTurn> history : isolatedHistory.values()) {
            history.clear();
        }
    }

    @Override
    public Set<String> supportedFeatures() {
        if (masterAgent != null) {
            return masterAgent.supportedFeatures();
        }
        return Set.of("mode:PIPELINE", "mode:FAN_OUT", "stream",
                "context:" + contextMode.name().toLowerCase(Locale.ROOT));
    }

    @Override
    public AgentResponse run(String input) {
        if (masterAgent != null) {
            requireNoMembers("master(Agent)");
            return masterAgent.run(input);
        }
        requireMembers();
        goal = input;
        AgentResponse response = AgentTaskOrchestrator.run(this, mode, input,
                List.copyOf(members), effectiveClients());
        response.getMetadata().put("flow.mode", mode.name());
        response.getMetadata().put("flow.contextMode", contextMode.name());
        response.getMetadata().put("flow.turns", transcript.size());
        return response;
    }

    @Override
    public Flux<AgentStreamEvent> runStream(String input) {
        if (masterAgent != null) {
            requireNoMembers("master(Agent)");
            return masterAgent.runStream(input);
        }
        requireMembers();
        goal = input;
        return AgentTaskOrchestrator.runStream(this, mode, input,
                List.copyOf(members), effectiveClients());
    }

    /**
     * 没有注册成员时拒绝执行，避免返回空成功。
     */
    private void requireMembers() {
        if (members.isEmpty()) {
            throw new IllegalStateException("AgentFlow 至少需要一个成员，"
                    + "或通过 master(Agent) 绑定现成主 Agent");
        }
    }

    /**
     * 真实主 Agent 与流程内成员互斥，避免两套编排叠加。
     *
     * @param source 调用方式
     */
    private void requireNoMembers(String source) {
        if (!members.isEmpty()) {
            throw new IllegalStateException(source + " 与流程内成员不能同时使用："
                    + "主 Agent 已自带子 Agent 编排，请二选一");
        }
    }

    /**
     * 按成员定义构造按当前上下文策略生效的客户端。
     *
     * @return 成员标识到客户端的映射
     */
    private Map<String, ChatClient> effectiveClients() {
        Map<String, ChatClient> effective = new LinkedHashMap<>();
        for (AgentDefinition definition : members) {
            effective.put(definition.getId(), new FlowChatClient(this, definition,
                    rawClients.get(definition.getId())));
        }
        return Map.copyOf(effective);
    }

    /**
     * 共享上下文提示词。
     *
     * @param instruction 成员指令
     * @param task        本轮任务
     * @return 注入后的提示词
     */
    private String sharedPrompt(String instruction, String task) {
        StringBuilder builder = new StringBuilder(256);
        builder.append("[统筹上下文]\n");
        if (StringUtils.isNotBlank(masterInstruction)) {
            builder.append("# 主 Agent 指令: ").append(masterInstruction).append('\n');
        }
        builder.append("# 总体目标: ").append(goal == null ? "" : goal).append('\n');
        if (StringUtils.isNotBlank(instruction)) {
            builder.append("# 本轮角色: ").append(instruction).append('\n');
        }
        List<FlowTurn> turns = transcript;
        if (!turns.isEmpty()) {
            builder.append("# 已完成步骤:\n");
            int index = 1;
            for (FlowTurn turn : turns) {
                builder.append(index++).append(". ").append(turn.agentId())
                        .append(": ").append(turn.output()).append('\n');
            }
        }
        builder.append("[本轮任务]\n").append(task == null ? "" : task);
        return builder.toString();
    }

    /**
     * 监督者任务改写提示词。
     *
     * @param agentId     成员标识
     * @param instruction 成员指令
     * @param task        待改写任务
     * @return 提示词
     */
    private String planPrompt(String agentId, String instruction, String task) {
        StringBuilder builder = new StringBuilder(256);
        builder.append("[统筹规划]\n");
        if (StringUtils.isNotBlank(masterInstruction)) {
            builder.append("# 主 Agent 指令: ").append(masterInstruction).append('\n');
        }
        builder.append("# 总体目标: ").append(goal == null ? "" : goal).append('\n');
        builder.append("# 当前成员: ").append(agentId);
        if (StringUtils.isNotBlank(instruction)) {
            builder.append("（").append(instruction).append("）");
        }
        builder.append('\n');
        List<FlowTurn> turns = transcript;
        if (!turns.isEmpty()) {
            builder.append("# 已完成步骤:\n");
            int index = 1;
            for (FlowTurn turn : turns) {
                builder.append(index++).append(". ").append(turn.agentId())
                        .append(": ").append(turn.output()).append('\n');
            }
        }
        builder.append("[待改写任务]\n").append(task == null ? "" : task).append('\n');
        builder.append("[要求]\n只输出该成员本轮要执行的任务文本，不要解释。");
        return builder.toString();
    }

    /**
     * 独立上下文提示词：只含本成员自己的历史。
     *
     * @param instruction 成员指令
     * @param task        本轮任务
     * @param history     本成员历史
     * @return 提示词
     */
    private static String isolatedPrompt(String instruction, String task, List<FlowTurn> history) {
        StringBuilder builder = new StringBuilder(128);
        if (StringUtils.isNotBlank(instruction)) {
            builder.append("[角色]\n").append(instruction).append("\n\n");
        }
        if (!history.isEmpty()) {
            builder.append("[历史对话]\n");
            for (FlowTurn turn : history) {
                builder.append("用户: ").append(turn.task()).append('\n');
                builder.append("助手: ").append(turn.output()).append('\n');
            }
            builder.append('\n');
        }
        builder.append("[本轮]\n").append(task == null ? "" : task);
        return builder.toString();
    }

    /**
     * 成员客户端：每次调用按流程当前上下文策略构造提示词，并记录本轮结果。
     *
     * <p>包装器本身不持有对话状态，历史保存在 {@link AgentFlow} 里，因此运行中切换
     * {@link ContextMode} 会从下一次调用开始生效。</p>
     */
    private static final class FlowChatClient implements ChatClient {
        private final AgentFlow flow;
        private final AgentDefinition definition;
        private final ChatClient delegate;

        private FlowChatClient(AgentFlow flow, AgentDefinition definition, ChatClient delegate) {
            this.flow = flow;
            this.definition = definition;
            this.delegate = delegate;
        }

        @Override
        public String chatSync(String prompt) {
            String output = delegate.chatSync(compose(prompt));
            finish(prompt, output);
            return output;
        }

        @Override
        public void chat(String prompt, Consumer<ChatResponse> consumer,
                         Runnable onComplete, Consumer<Throwable> onError) {
            StringBuilder text = new StringBuilder();
            delegate.chat(compose(prompt), response -> {
                append(text, response);
                consumer.accept(response);
            }, () -> {
                finish(prompt, text.toString());
                onComplete.run();
            }, onError);
        }

        /**
         * 按当前上下文策略构造实际提示词。
         *
         * @param task 本轮任务
         * @return 提示词
         */
        private String compose(String task) {
            String effective = task;
            if (flow.supervisor != null) {
                String planned = flow.supervisor.chatSync(flow.planPrompt(definition.getId(),
                        definition.getInstruction(), task));
                if (StringUtils.isNotBlank(planned)) {
                    effective = planned;
                }
            }
            if (flow.contextMode == ContextMode.ISOLATED) {
                return isolatedPrompt(definition.getInstruction(), effective,
                        flow.isolatedHistory.get(definition.getId()));
            }
            return flow.sharedPrompt(definition.getInstruction(), effective);
        }

        /**
         * 记录本轮输出：整体上下文总是记录；独立上下文另存本成员私有历史。
         *
         * @param task   原始任务
         * @param output 输出
         */
        private void finish(String task, String output) {
            FlowTurn turn = new FlowTurn(definition.getId(), task, output == null ? "" : output);
            flow.transcript.add(turn);
            if (flow.contextMode == ContextMode.ISOLATED) {
                flow.isolatedHistory.get(definition.getId()).add(turn);
            }
        }

        @Override
        public ChatClientSetting getSetting() {
            return delegate.getSetting();
        }

        @Override
        public String getModel() {
            return delegate.getModel();
        }
    }

    /**
     * 累积流式正文；STOP 帧不重复计入。
     *
     * @param text     正文缓冲
     * @param response 响应帧
     */
    private static void append(StringBuilder text, ChatResponse response) {
        if (response == null || response.getContent() == null) {
            return;
        }
        if (response.getState() == ChatResponse.State.STOP) {
            return;
        }
        text.append(response.getContent());
    }
}
