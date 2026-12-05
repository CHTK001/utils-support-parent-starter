package com.chua.common.support.ai.agent;

import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import com.chua.common.support.utils.StringUtils;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 链式路由 Agent：把多个「自带 ChatClient 的子 Agent 定义」串成一条流水线。
 *
 * <p>与 {@code Agent.subAgent(..) + mode(ROUTER)} 的区别：ROUTER 由主模型临时决定交给谁；
 * RouterAgent 是<b>确定性链式</b>执行——按 {@link #agent(AgentDefinition)} 的注册顺序依次运行，
 * 前一步的输出作为后一步的输入，最终返回最后一步的输出。</p>
 *
 * <p>每个子 Agent 的客户端直接写在 {@link AgentDefinition#getChatClient()} 上，不再需要
 * 额外的 {@code chatClient(id, client)} 绑定；{@link AgentDefinition#getInstruction()} 会在
 * 每次调用前作为 system prompt 注入该步的客户端（链式顺序执行，后一步会覆盖前一步的 system）。</p>
 *
 * <pre>{@code
 *   try (RouterAgent router = RouterAgent.create()
 *           .agent(AgentDefinition.builder().id("planner").name("规划")
 *                   .instruction("拆解任务").chatClient(plannerClient).build())
 *           .agent(AgentDefinition.builder().id("coder").name("编码")
 *                   .instruction("按规划写代码").chatClient(coderClient).build())) {
 *       String answer = router.run("实现一个 LRU 缓存").getOutput();
 *   }
 * }</pre>
 *
 * <p>只支持 {@link AgentMode#PIPELINE}；并行扇出仍走
 * {@link AgentOrchestrationRequest#fanOut(List, String)}。子 Agent 失败、取消、等待审批或
 * 结构化提问时编排立即停止，不会用空结果继续。</p>
 *
 * @author CH
 * @since 4.0.0.54
 */
public final class RouterAgent implements Agent {

    /** 按注册顺序执行的子 Agent 定义。 */
    private final List<AgentDefinition> chain = new ArrayList<>();

    /** 子 Agent 标识到其专属客户端的映射。 */
    private final Map<String, ChatClient> clients = new LinkedHashMap<>();

    private RouterAgent() {
    }

    /**
     * 创建链式路由 Agent。
     *
     * @return 新实例
     */
    public static RouterAgent create() {
        return new RouterAgent();
    }

    /**
     * 追加一个子 Agent；其 {@link AgentDefinition#getChatClient()} 必须非空。
     *
     * @param definition 子 Agent 定义
     * @return 当前实例
     */
    public RouterAgent agent(AgentDefinition definition) {
        if (definition == null) {
            throw new IllegalArgumentException("子 Agent 定义不能为 null");
        }
        String id = definition.getId();
        if (StringUtils.isBlank(id)) {
            throw new IllegalArgumentException("子 Agent 必须设置 id");
        }
        ChatClient client = definition.getChatClient();
        if (client == null) {
            throw new IllegalArgumentException("子 Agent 必须通过 chatClient(..) 绑定客户端: " + id);
        }
        if (clients.containsKey(id)) {
            throw new IllegalArgumentException("子 Agent 标识重复: " + id);
        }
        chain.add(definition);
        clients.put(id, StringUtils.isBlank(definition.getInstruction())
                ? client : new InstructionChatClient(client, definition.getInstruction()));
        return this;
    }

    /**
     * 批量追加子 Agent，保持列表顺序。
     *
     * @param definitions 子 Agent 定义
     * @return 当前实例
     */
    public RouterAgent agents(List<AgentDefinition> definitions) {
        if (definitions != null) {
            for (AgentDefinition definition : definitions) {
                agent(definition);
            }
        }
        return this;
    }

    /**
     * 只接受链式模式；并行扇出请使用 {@link AgentOrchestrationRequest}。
     *
     * @param mode 运行模式
     * @return 当前实例
     */
    @Override
    public Agent mode(AgentMode mode) {
        if (mode != null && mode != AgentMode.PIPELINE) {
            throw new UnsupportedOperationException("RouterAgent 只支持链式 PIPELINE，收到 " + mode);
        }
        return this;
    }

    @Override
    public Set<String> supportedFeatures() {
        return Set.of("mode:PIPELINE", "stream");
    }

    @Override
    public AgentResponse run(String input) {
        requireChain();
        return AgentTaskOrchestrator.run(this, AgentMode.PIPELINE, input,
                List.copyOf(chain), Map.copyOf(clients));
    }

    @Override
    public Flux<AgentStreamEvent> runStream(String input) {
        requireChain();
        return AgentTaskOrchestrator.runStream(this, AgentMode.PIPELINE, input,
                List.copyOf(chain), Map.copyOf(clients));
    }

    /**
     * 未注册子 Agent 时拒绝执行，避免返回空成功。
     */
    private void requireChain() {
        if (chain.isEmpty()) {
            throw new IllegalStateException("RouterAgent 至少需要一个子 Agent");
        }
    }

    /**
     * 在每次调用前把子 Agent 的 instruction 设为该客户端的 system prompt。
     *
     * <p>链式按注册顺序串行，因此每次调用前覆写 system 不会互相干扰；
     * 若多个定义复用同一个客户端，后定义的系统指令会覆盖先定义（链路本身仍按序执行）。</p>
     */
    private static final class InstructionChatClient implements ChatClient {
        private final ChatClient delegate;
        private final String instruction;

        private InstructionChatClient(ChatClient delegate, String instruction) {
            this.delegate = delegate;
            this.instruction = instruction;
        }

        @Override
        public String chatSync(String prompt) {
            delegate.system(instruction);
            return delegate.chatSync(prompt);
        }

        @Override
        public ChatClientSetting getSetting() {
            return delegate.getSetting();
        }

        @Override
        public String getModel() {
            return delegate.getModel();
        }

        @Override
        public String getApiKey() {
            return delegate.getApiKey();
        }

        @Override
        public String getBaseUrl() {
            return delegate.getBaseUrl();
        }
    }
}
