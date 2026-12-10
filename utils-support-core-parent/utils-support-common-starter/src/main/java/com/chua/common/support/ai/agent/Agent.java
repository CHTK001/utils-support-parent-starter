package com.chua.common.support.ai.agent;

import com.chua.common.support.ai.agent.goal.GoalStatus;
import com.chua.common.support.ai.agent.goal.GoalTracker;
import com.chua.common.support.ai.agent.goal.SessionGoal;
import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.DecisionsClient;
import com.chua.common.support.ai.memory.MemoryConfig;
import com.chua.common.support.ai.memory.MemoryManager;
import com.chua.common.support.ai.mcp.McpManager;
import com.chua.common.support.ai.skill.SkillDefinition;
import com.chua.common.support.ai.skill.SkillHandler;
import com.chua.common.support.ai.skill.SkillManager;
import com.chua.common.support.spi.ServiceProvider;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import reactor.core.publisher.Flux;
import com.chua.common.support.utils.StringUtils;

/**
 * AI Agent 接口
 *
 * <p>提供统一的Agent执行抽象，支持多 Agent 编排、MCP 工具调用、技能系统和大模型对话。
 * 实现类通过 SPI 机制按 provider 名称注册，调用方通过工厂方法获取实例。
 *
 * <p><b>系统架构</b></p>
 * <pre>
 * ┌─────────────────────────────────────────────────────────────┐
 * │                        Agent 接口                           │
 * │  run() / runAsync()  ← 同步/异步执行入口                     │
 * ├─────────────────────────────────────────────────────────────┤
 * │  配置层（链式调用）                                           │
 * │  .chatClient(client)         ← 主 Agent 的 ChatClient       │
 * │  .chatClient("id", client)   ← 子 Agent 专属 ChatClient     │
 * │  .mcpManager(mcp)            ← 全局 MCP 工具                │
 * │  .mcpManager("id", mcp)      ← 子 Agent 专属 MCP            │
 * │  .skillManager(skill)        ← 全局技能                      │
 * │  .skillManager("id", skill)  ← 子 Agent 专属技能             │
 * │  .subAgent(definition)       ← 注册子 Agent                  │
 * │  .memoryConfig(config)       ← 记忆体配置                    │
 * ├─────────────────────────────────────────────────────────────┤
 * │  执行层                                                      │
 * │  SINGLE        → 主 Agent 直连，忽略子 Agent                  │
 * │  ROUTER        → 主 Agent LLM 选择子 Agent → 框架委派执行     │
 * │  AUTO          → 同 ROUTER，LLM 自由度更大                    │
 * │  PIPELINE      → 所有子 Agent 按序执行（任务链）               │
 * │  FAN_OUT       → 所有子 Agent 并行执行（结果合并）             │
 * │  PLAN_AND_EXECUTE → 主 Agent 先规划再执行                     │
 * ├─────────────────────────────────────────────────────────────┤
 * │  基础设施                                                    │
 * │  ChatClient     ← 大模型通信（OpenAI/Claude/智谱/文心等 15+） │
 * │  McpManager     ← MCP 工具管理（代码分析/搜索/数据库等）      │
 * │  SkillManager   ← 技能管理（天气/翻译/SQL 等自定义能力）      │
 * │  MemoryManager  ← 长期记忆（对话总结/检索/备份）              │
 * └─────────────────────────────────────────────────────────────┘
 * </pre>
 *
 * <p><b>主从路由流程（ROUTER/AUTO 模式）</b></p>
 * <pre>{@code
 *   用户输入
 *     → 主 Agent ChatClient(system=路由表)
 *     → LLM 输出: "使用 dev-agent 执行"
 *     → 框架 extractAgentId() 解析出 "dev-agent"
 *     → 取出 dev-agent 的 ChatClient + MCP + Skill
 *     → 用 dev-agent 的 system prompt 重新执行
 *     → 返回结果
 * }</pre>
 *
 * <p><b>记忆体流程</b></p>
 * <pre>{@code
 *   Agent.run(input)
 *     → initMemoryIfNeeded()           首次创建 MemoryManager + 注册 MCP 插件
 *     → execute(input)                 正常执行
 *     → autoSaveMemory(input, output)  对话结束后 AI 总结 → 已配置的记忆存储
 *     → 下次对话 search(keyword)       检索相关记忆 → 注入上下文
 * }</pre>
 *
 * <p>多 Agent 编排示例：
 * <pre>{@code
 *   AgentResponse response = Agent.create("agentscope")
 *       .chatClient(mainChatClient)
 *       .subAgent(AgentDefinition.builder()
 *           .id("dev-agent").name("开发助手").description("代码开发专家")
 *           .instruction("你是一名资深开发工程师").build())
 *       .subAgent(AgentDefinition.builder()
 *           .id("search-agent").name("搜索助手").description("联网搜索专家")
 *           .instruction("你是一名信息检索专家").build())
 *       .run("帮我查一下今天北京的天气");
 * }</pre>
 *
 * <p>多模型编排示例（不同子 Agent 使用不同大模型）：
 * <pre>{@code
 *   AgentResponse response = Agent.create("agentscope")
 *       .chatClient(mainChatClient)                    // 主 Agent 使用 gpt-4o
 *       .chatClient("dev-agent", devChatClient)        // 开发 Agent 使用 deepseek-coder
 *       .chatClient("search-agent", searchChatClient)  // 搜索 Agent 使用 gpt-4o-mini
 *       .subAgent(AgentDefinition.builder()
 *           .id("dev-agent").name("开发助手").description("代码开发专家").build())
 *       .subAgent(AgentDefinition.builder()
 *           .id("search-agent").name("搜索助手").description("联网搜索专家").build())
 *       .run("帮我写一个快速排序");
 * }</pre>
 *
 * @author CH
 * @since 2026/07/15
 */
public interface Agent extends AutoCloseable {

    /**
     * 返回实现真实支持的可配置能力；查询不得启动运行时或发起网络请求。
     *
     * @return 能力标识，如 {@code mode:SINGLE}、{@code decision-risk}
     */
    default Set<String> supportedFeatures() {
        return Set.of();
    }

    /**
     * 当前运行时是否具备执行所需的本地条件。
     *
     * @return true 表示可用
     */
    default boolean available() {
        return true;
    }

    /**
     * 返回运行时不可用的原因。
     *
     * @return 不可用原因，可用时为 null
     */
    default String unavailableReason() {
        return null;
    }

    /**
     * 设置异步子任务的上下文捕获器；在发起编排的线程捕获，再包裹每个工作任务。
     * @param capture 捕获当前调用上下文的工厂，不得返回 null
     * @return 当前实例
     */
    default Agent executionContext(java.util.function.Supplier<java.util.function.UnaryOperator<Runnable>> capture) {
        throw new UnsupportedOperationException("当前 Agent 不支持编排上下文传递");
    }

    /**
     * 在当前调用线程捕获身份等宿主上下文；底层不依赖具体业务或框架。
     * @return 任务包装器
     */
    default java.util.function.UnaryOperator<Runnable> captureExecutionContext() {
        return java.util.function.UnaryOperator.identity();
    }

    /**
     * 创建指定 provider 的 Agent
     *
     * @param provider 实现提供者名称，如 "agentscope"
     * @return Agent 实例
     */
    static Agent create(String provider) {
        return ServiceProvider.of(Agent.class).getNewExtension(provider);
    }

    /**
     * 创建指定 provider 的 Agent（带配置参数）
     *
     * @param provider 实现提供者名称
     * @param args     创建参数
     * @return Agent 实例
     */
    static Agent create(String provider, Object args) {
        return ServiceProvider.of(Agent.class).getNewExtension(provider, args);
    }

    /**
     * 同步执行 Agent
     *
     * <p>阻塞等待 Agent 执行完成并返回结果。
     *
     * @param input 用户输入
     * @return Agent 执行结果
     */
    AgentResponse run(String input);

    /**
     * 异步执行 Agent
     *
     * <p>非阻塞，立即返回 CompletableFuture。适用于 Web 场景、批量调用等。
     * 默认实现基于 {@link #run(String)} 包装为异步任务。
     * 实现类可覆写以提供真正的异步执行（如使用 ChatClient.chatAsync）。
     *
     * @param input 用户输入
     * @return 异步任务，完成时返回 Agent 执行结果
     */
    default CompletableFuture<AgentResponse> runAsync(String input) {
        return CompletableFuture.supplyAsync(() -> run(input));
    }

    /**
     * 流式执行 Agent
     *
     * <p>返回响应式事件流，实时推送正文/思考增量、工具步骤与聚合用量，
     * 用于将 Agent 运行时桥接为逐字流式对话。
     *
     * <p>默认实现基于阻塞 {@link #run(String)} 包装：执行完成后一次性下发正文与聚合用量。
     * 实现类应覆写为真正的流式执行（如桥接底层 ChatClient 的流式 chunk）。
     *
     * @param input 用户输入
     * @return 流式事件 Flux
     */
    default Flux<AgentStreamEvent> runStream(String input) {
        return Flux.defer(() -> {
            AgentResponse response;
            try {
                response = run(input);
            } catch (Exception e) {
                return Flux.just(AgentStreamEvent.builder()
                        .type(AgentStreamEvent.Type.ERROR)
                        .toolOutput(e.getMessage())
                        .timestamp(System.currentTimeMillis())
                        .build());
            }
            List<AgentStreamEvent> events = Wraps.list();
            String output = response != null ? response.getOutput() : "";
            if (StringUtils.isNotEmpty(output)) {
                events.add(AgentStreamEvent.reasoningDelta(null, output));
            }
            events.add(AgentStreamEvent.builder()
                    .type(AgentStreamEvent.Type.COMPLETE)
                    .usage(response != null ? response.getUsage() : null)
                    .timestamp(System.currentTimeMillis())
                    .build());
            return Flux.fromIterable(events);
        });
    }

    /**
     * 回传结构化提问的答案并恢复执行。
     *
     * <p>{@link #runStream(String)} 因 {@link AgentStreamEvent.Type#QUESTION_REQUEST}
     * 暂停后，调用方把用户答案交回本方法，实现应把答案回复给运行时并从暂停点继续。
     *
     * <p>默认实现不支持结构化提问，返回 ERROR 事件而不是静默忽略。
     *
     * @param replyId 提问请求 ID（QUESTION_REQUEST 原样带回）
     * @param answers 用户答案，顺序与提问顺序一致
     * @return 恢复后的流式事件 Flux
     */
    default Flux<AgentStreamEvent> answerQuestion(String replyId, List<AgentQuestionAnswer> answers) {
        return Flux.just(AgentStreamEvent.builder()
                .type(AgentStreamEvent.Type.ERROR)
                .toolOutput("当前 Agent 实现不支持结构化提问恢复")
                .timestamp(System.currentTimeMillis())
                .build());
    }

    /**
     * 设置单条工具结果的截断阈值。
     *
     * <p>超大目录清单/文件内容会撑爆下一轮 prompt，实现应在把工具结果写回上下文前截断：
     * 超过 {@code maxChars} 时只保留前 {@code headChars} 个字符作为预览。
     *
     * <p>默认实现不具备该能力，抛 {@link UnsupportedOperationException}，避免“设置了但没生效”。
     *
     * @param maxChars  触发截断的字符数上限
     * @param headChars 截断后保留的预览字符数
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent toolResultEviction(int maxChars, int headChars) {
        throw new UnsupportedOperationException("当前 Agent 实现不支持工具结果截断配置");
    }

    /**
     * 是否允许恢复被暂停的待执行工具（人工确认 / 结构化提问）。
     *
     * <p>关闭后，{@link #resumeStream(String, List)} 与 {@link #answerQuestion(String, List)}
     * 必须直接返回错误事件，要求调用方重新发起运行。
     *
     * <p>默认实现不具备暂停/恢复能力，抛 {@link UnsupportedOperationException}。
     *
     * @param enabled 是否启用
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent pendingToolRecovery(boolean enabled) {
        throw new UnsupportedOperationException("当前 Agent 实现不支持待执行工具恢复");
    }

    /**
     * 绑定一个会话目标（Issue），供 {@link #runGoal()} 反复推进。
     *
     * <p>默认实现不支持目标循环，抛 {@link UnsupportedOperationException}。
     *
     * @param goal 目标快照，不能为 null
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent goal(SessionGoal goal) {
        throw new UnsupportedOperationException("当前 Agent 实现不支持目标循环");
    }

    /**
     * 挂接一个已存在的目标状态机（会话级目标接力推进）。
     *
     * <p>默认实现不支持目标循环，抛 {@link UnsupportedOperationException}。
     *
     * @param tracker 目标状态机，不能为 null
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent attachGoal(GoalTracker tracker) {
        throw new UnsupportedOperationException("当前 Agent 实现不支持目标循环");
    }

    /**
     * 设置目标循环的轮次硬上限（至少 1）。
     *
     * @param maxRounds 轮次上限
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent goalMaxRounds(int maxRounds) {
        throw new UnsupportedOperationException("当前 Agent 实现不支持目标循环");
    }

    /**
     * 设置单次暂停等待上限。
     *
     * @param pauseTimeoutMillis 毫秒；小于等于 0 表示一直等待
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent goalPauseTimeout(long pauseTimeoutMillis) {
        throw new UnsupportedOperationException("当前 Agent 实现不支持目标循环");
    }

    /**
     * 是否已绑定目标。
     *
     * @return 已绑定返回 true
     */
    default boolean hasGoal() {
        return false;
    }

    /**
     * 当前目标状态；未绑定目标时返回 null。
     *
     * @return 展示投影；未绑定返回 null
     */
    default GoalStatus goalStatus() {
        return null;
    }

    /**
     * 暂停当前目标。
     *
     * @return 暂停后的展示投影
     */
    default GoalStatus pauseGoal() {
        throw new UnsupportedOperationException("当前 Agent 实现不支持目标循环");
    }

    /**
     * 恢复当前目标。
     *
     * @return 恢复后的展示投影
     */
    default GoalStatus resumeGoal() {
        throw new UnsupportedOperationException("当前 Agent 实现不支持目标循环");
    }

    /**
     * 取消当前目标。
     *
     * @param reason 取消原因
     * @return 取消后的展示投影
     */
    default GoalStatus cancelGoal(String reason) {
        throw new UnsupportedOperationException("当前 Agent 实现不支持目标循环");
    }

    /**
     * 围绕已绑定的目标反复推进，直到完成/失败/取消或到达轮次上限。
     *
     * @return 结束时的展示投影
     */
    default GoalStatus runGoal() {
        throw new UnsupportedOperationException("当前 Agent 实现不支持目标循环");
    }

    /**
     * 恢复执行：回传用户对人工确认（human-in-the-loop）的决策。
     *
     * <p>当 {@link #runStream(String)} 因等待用户确认（CONFIRMATION_REQUEST）而正常暂停后，
     * 调用方在用户点击「批准 / 拒绝」后调用本方法，携带 replyId 与各工具的决策，
     * Agent 据此恢复：批准则继续执行（如规划模式进入 BUILD），拒绝则回到上一阶段（如继续 PLAN）。
     *
     * <p>默认实现不支持恢复，直接返回错误事件；支持人工确认的实现应覆写本方法。
     *
     * @param replyId   待确认请求回复 ID（CONFIRMATION_REQUEST 原样带回）
     * @param decisions 各待确认工具的决策
     * @return 恢复后的流式事件 Flux
     */
    default Flux<AgentStreamEvent> resumeStream(String replyId, List<ConfirmationDecision> decisions) {
        return resumeStream(replyId, decisions, null);
    }

    /**
     * 携带用户修改意见恢复人工确认（如规划模式点「需要修改」）。
     *
     * <p>{@code feedback} 非空时，实现应把修改意见注入 Agent 上下文，使模型据此重新规划；
     * 为空时退化为普通批准 / 拒绝恢复。默认实现不支持恢复，直接返回错误事件。
     *
     * @param replyId   待确认请求回复 ID（CONFIRMATION_REQUEST 原样带回）
     * @param decisions 各待确认工具的决策
     * @param feedback  用户修改意见（可空）
     * @return 恢复后的流式事件 Flux
     */
    default Flux<AgentStreamEvent> resumeStream(String replyId, List<ConfirmationDecision> decisions,
                                               String feedback) {
        return Flux.just(AgentStreamEvent.builder()
                .type(AgentStreamEvent.Type.ERROR)
                .toolOutput("当前 Agent 实现不支持人工确认恢复")
                .timestamp(System.currentTimeMillis())
                .build());
    }

    /**
     * 设置执行模式
     *
     * <p>决定 Agent 如何处理用户输入以及如何使用已注册的子 Agent。
     * 不同模式对子 Agent 的使用方式差异很大，选择合适的模式至关重要。
     *
     * <p><b>各模式对子 Agent 的处理方式</b></p>
     * <pre>{@code
     * ┌──────────────────┬──────────┬──────────────────────────────────────────┐
     * │ 模式              │ 使用子Agent │ 主从处理方式                               │
     * ├──────────────────┼──────────┼──────────────────────────────────────────┤
     * │ SINGLE           │ 否        │ 忽略所有子 Agent，主 Agent 直接处理        │
     * │ ROUTER           │ 是        │ 主 Agent LLM 选择子 Agent → 框架委派执行   │
     * │ AUTO             │ 是        │ 同 ROUTER，LLM 自主决定是否委派            │
     * │ PIPELINE         │ 是        │ 所有子 Agent 按序执行，前输出=后输入        │
     * │ FAN_OUT          │ 是        │ 所有子 Agent 并行执行，结果合并             │
     * │ PLAN_AND_EXECUTE │ 否        │ 主 Agent 先规划再执行，不委派子 Agent       │
     * └──────────────────┴──────────┴──────────────────────────────────────────┘
     * }</pre>
     *
     * <p><b>执行流程</b></p>
     * <pre>{@code
     *   SINGLE:       用户 → [主 Agent] → 输出
     *   ROUTER:       用户 → [主 Agent LLM(路由表)] → 选中子 Agent → [子 Agent] → 输出
     *   AUTO:         用户 → [主 Agent LLM(路由表+工具+技能)] → 自主决策 → 输出
     *   PIPELINE:     用户 → [Agent1] → [Agent2] → [Agent3] → 输出
     *   FAN_OUT:      用户 → [Agent1] ─┐
     *                            [Agent2] ─┼→ 合并 → 输出
     *                            [Agent3] ─┘
     *   PLAN_EXECUTE: 用户 → [规划] → 计划 → [执行] → 输出
     * }</pre>
     *
     * <p><b>适用场景</b></p>
     * <pre>{@code
     *   SINGLE           → 简单问答，无需多 Agent 协作
     *   ROUTER           → 多 Agent 智能分派（代码→dev-agent，搜索→search-agent）
     *   AUTO             → 通用场景，LLM 灵活决策
     *   PIPELINE         → 多步骤任务链（需求→架构→编码→测试）
     *   FAN_OUT          → 多角度分析（Java专家 + Python专家 同时分析）
     *   PLAN_AND_EXECUTE → 复杂任务分解，先拆解再逐步处理
     * }</pre>
     *
     * @param mode 执行模式，默认 {@link AgentMode#AUTO}
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent mode(AgentMode mode) {
        return this;
    }

    /**
     * 设置大模型对话客户端
     *
     * <p>Agent 内部使用该客户端与大模型通信。
     *
     * @param chatClient 大模型对话客户端
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent chatClient(ChatClient chatClient) {
        return this;
    }

    /**
     * 设置大模型对话客户端（按 Agent 标识）
     *
     * <p>不同子 Agent 可使用不同的大模型。
     *
     * @param agentId    Agent 标识
     * @param chatClient 大模型对话客户端
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent chatClient(String agentId, ChatClient chatClient) {
        return this;
    }

    /**
     * 设置协议转换连接器。
     *
     * <p>连接器把调用方协议转换到上游协议（Chat / Responses / Claude / Gemini），
     * 让同一 Agent 能使用只提供某一协议的网关。实现一般在 {@code chatClient(..)}
     * 时用 {@code TransferChatClient.wrap(..)} 包一层；原生 CLI 运行时自行发起网络
     * 请求，不适用连接器，会抛 {@link UnsupportedOperationException}。</p>
     *
     * @param connector 协议转换连接器
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent connector(com.chua.common.support.network.server.transfer.TransferConnector connector) {
        throw new UnsupportedOperationException("当前 Agent 不支持协议转换连接器");
    }

    /**
     * 当前协议转换连接器。
     *
     * @return 连接器实例；未设置返回 null
     */
    default com.chua.common.support.network.server.transfer.TransferConnector connector() {
        return null;
    }

    /**
     * 设置 MCP 管理器（全局）
     *
     * <p>为所有 Agent 设置共享的 MCP 管理器。
     * 子 Agent 若通过 {@link #mcpManager(String, McpManager)} 配置了专属管理器，则优先使用专属的。
     *
     * @param mcpManager MCP 管理器
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent mcpManager(McpManager mcpManager) {
        return this;
    }

    /**
     * 设置 MCP 管理器（按 Agent 标识）
     *
     * <p>为指定子 Agent 配置独立的 MCP 管理器，该子 Agent 仅能调用此管理器中的工具。
     * 未配置专属管理器的子 Agent 将回退到全局 MCP 管理器。
     *
     * @param agentId    子 Agent 标识
     * @param mcpManager 该子 Agent 专属的 MCP 管理器
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent mcpManager(String agentId, McpManager mcpManager) {
        return this;
    }

    /**
     * 设置技能管理器（全局）
     *
     * <p>为所有 Agent 设置共享的技能管理器。
     * 子 Agent 若通过 {@link #skillManager(String, SkillManager)} 配置了专属管理器，则优先使用专属的。
     *
     * @param skillManager 技能管理器
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent skillManager(SkillManager skillManager) {
        return this;
    }

    /**
     * 设置技能管理器（按 Agent 标识）
     *
     * <p>为指定子 Agent 配置独立的技能管理器，该子 Agent 仅能执行此管理器中的技能。
     * 未配置专属管理器的子 Agent 将回退到全局技能管理器。
     *
     * @param agentId      子 Agent 标识
     * @param skillManager 该子 Agent 专属的技能管理器
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent skillManager(String agentId, SkillManager skillManager) {
        return this;
    }

    /**
     * 注册子 Agent 定义
     *
     * <p>主 Agent 通过此方法注册子 Agent，运行时将自动在 system prompt 中
     * 注入子 Agent 的路由说明，使大模型能够智能分派任务。
     *
     * @param subAgent 子 Agent 定义
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent subAgent(AgentDefinition subAgent) {
        return this;
    }

    /**
     * 注册技能定义
     *
     * @param name        技能名称
     * @param description 技能描述
     * @param handler     技能处理器
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent skill(String name, String description, SkillHandler handler) {
        return this;
    }

    /**
     * 注册一个进程内工具（function calling）
     *
     * <p>与 {@link #skill(String, String, SkillHandler)} 的区别：技能是「提示 + 处理器」，
     * 工具是「函数签名 + Schema + 处理器」，模型按 Schema 生成结构化参数调用。
     * 同名工具后注册者覆盖先注册者。</p>
     *
     * <p>实现类应尽可能兑现：无法直接在本进程执行工具的运行时（例如 opencode 这类
     * 独立进程后端），由适配层经进程内 MCP 桥（宿主 JVM 内的
     * {@code AgentToolMcpServer}）暴露给子进程，执行仍在本进程完成；仅在确实无法
     * 桥接时才抛 {@link UnsupportedOperationException} 并说明替代做法。</p>
     *
     * @param tool 工具定义
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent tool(AgentTool tool) {
        throw new UnsupportedOperationException("当前 Agent 实现不支持注册进程内工具");
    }

    /**
     * 批量注册进程内工具
     *
     * @param tools 工具定义列表，null 或空表示不注册
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent tools(List<AgentTool> tools) {
        if (tools == null) {
            return this;
        }
        for (AgentTool tool : tools) {
            if (tool != null) {
                tool(tool);
            }
        }
        return this;
    }

    /**
     * 已注册的进程内工具
     *
     * <p>只返回本进程内可执行、由 {@link #tool(AgentTool)} 注册的工具；
     * MCP / 技能等由后端自管的工具面不在此列（用 {@link #disableTool(String)} 仍可关闭）。</p>
     *
     * @return 工具定义列表，未注册时为空列表
     */
    default List<AgentTool> tools() {
        return List.of();
    }

    /**
     * 按名称关闭一个工具
     *
     * <p>用于在下发前裁剪工具面：无论是本进程注册的工具、MCP 工具还是后端原生工具，
     * 只要名称匹配就不再提供给模型。实现类必须真正生效，无法生效时抛
     * {@link UnsupportedOperationException}。</p>
     *
     * @param toolName 工具名称
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent disableTool(String toolName) {
        throw new UnsupportedOperationException("当前 Agent 实现不支持按名称禁用工具");
    }

    /**
     * 设置是否启用 MCP 工具
     *
     * <p>关闭后 Agent 退化为纯路由模型，不加载任何 MCP 工具和技能工具。
     *
     * @param mcp 是否启用（默认 true）
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent mcp(boolean mcp) {
        return this;
    }

    /**
     * 设置工具调用最大迭代次数
     *
     * <p>控制 LLM → 工具调用 → LLM 循环的最大轮数。
     * 达到上限后即使仍有工具调用请求也直接返回最终结果。
     * 默认 5 轮，设为 0 或负数表示不限制（请谨慎使用）。
     *
     * <p>也可在 {@link AgentDefinition} 中为每个 Agent 独立配置：
     * <pre>{@code
     *   AgentDefinition.builder()
     *       .id("dev-agent")
     *       .maxToolIterations(8)
     *       .build();
     * }</pre>
     *
     * <p>注意：0 或负数表示“业务上不限制”，但实现类仍会再加一层硬性安全上限，
     * 真正不限的循环是没有意义也没法收场的。需要主动结束一轮执行请用
     * {@link #interrupt()}，需要识别“原地打转”请用 {@link #loopGuard(AgentLoopGuard)}。
     *
     * @param maxIterations 最大迭代次数，0 或负数表示不限制
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent maxToolIterations(int maxIterations) {
        return this;
    }

    /**
     * 注入会话护栏（死循环判定 + 中断信号）
     *
     * <p>由上层（网关 / 会话编排）注入并持有，实现类在执行过程中：
     * <ul>
     *   <li>turn 开始时调用 {@link AgentLoopGuard#reset()}</li>
     *   <li>每次工具调用前调用 {@link AgentLoopGuard#recordToolCall(String, String)}，
     *       返回 true 时停止继续调用工具并以「死循环」收尾</li>
     *   <li>循环点上检测 {@link AgentLoopGuard#isInterrupted()}，为 true 时收尾退出</li>
     * </ul>
     * 默认实现忽略注入，仅保证旧实现不被破坏；本仓库的三个实现（opencode /
     * langchain4j / agentscope）均已覆盖。
     *
     * @param guard 会话护栏，可为 null（表示不启用）
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent loopGuard(AgentLoopGuard guard) {
        return this;
    }

    /**
     * 获取当前会话护栏
     *
     * <p>供 {@link #interrupt()}、{@link #isInterrupted()} 的默认实现使用。
     * 未注入时返回 null。
     *
     * @return 会话护栏，未注入时返回 null
     */
    default AgentLoopGuard loopGuard() {
        return null;
    }

    /**
     * 要求中断本轮执行
     *
     * <p>可从任意线程调用：置位护栏的中断信号，实现类在自己的循环点收尾退出。
     * 能拿到系统资源的实现必须同时释放资源——
     * opencode 实现会强杀子进程（即“关掉那个 cmd”），
     * agentscope 实现会关闭当前 Harness，langchain4j 实现会跳出 ReAct 循环。
     *
     * <p>默认实现只置位护栏信号，不碰资源；实现了真实资源释放的实现应覆盖本方法。
     *
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent interrupt() {
        AgentLoopGuard guard = loopGuard();
        if (guard != null) {
            guard.interrupt();
        }
        return this;
    }

    /**
     * 本轮执行是否已被要求中断
     *
     * @return true 表示已收到中断请求
     */
    default boolean isInterrupted() {
        AgentLoopGuard guard = loopGuard();
        return guard != null && guard.isInterrupted();
    }

    /**
     * 设置记忆体配置
     *
     * <p>配置文本限制、总结客户端及宿主存储。启用记忆但未提供存储时，
     * 实现只使用当前 Agent 的进程内记忆；持久化由宿主显式配置。
     *
     * @param memoryConfig 记忆体配置
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent memoryConfig(MemoryConfig memoryConfig) {
        return this;
    }

    /**
     * 设置最大重试次数
     *
     * <p>Agent 执行失败时自动重试。
     * <ul>
     *   <li>-1 = 无限重试</li>
     *   <li>0 = 不重试（默认）</li>
     *   <li>N = 重试 N 次</li>
     * </ul>
     *
     * @param maxRetries 最大重试次数
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent maxRetries(int maxRetries) {
        return this;
    }

    /**
     * 设置重试退避策略
     *
     * <p>控制重试间隔的退避方式。
     * <ul>
     *   <li>FIXED     — 固定间隔，每次等待相同时间</li>
     *   <li>LINEAR    — 线性递增，第 N 次等待 N × baseDelay</li>
     *   <li>EXPONENTIAL — 指数退避，第 N 次等待 baseDelay × 2^N</li>
     * </ul>
     *
     * @param strategy 退避策略
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent retryBackoff(AgentRetryConfig.BackoffStrategy strategy) {
        return this;
    }

    /**
     * 设置重试退避基础延迟
     *
     * @param baseDelayMillis 基础延迟（毫秒）
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent retryBaseDelay(long baseDelayMillis) {
        return this;
    }

    /**
     * 设置完整重试配置
     *
     * @param retryConfig 重试配置
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent retryConfig(AgentRetryConfig retryConfig) {
        return this;
    }

    /**
     * 获取记忆管理器
     *
     * <p>返回当前 Agent 的记忆管理器实例。若未启用记忆体则返回 null。
     * Agent 实现类在对话结束后应自动调用 {@link MemoryManager#saveFromConversation}
     * 保存对话记忆。
     *
     * @return 记忆管理器，未启用则返回 null
     */
    default MemoryManager getMemoryManager() {
        return null;
    }

    /**
     * 设置上下文压缩配置
     *
     * <p>配置上下文压缩的阈值、偏差矫正轮次、压缩 ChatClient 等。
     * 未设置时压缩功能不生效（默认）。
     *
     * <p>两阶段压缩策略：
     * <ol>
     *   <li>首次压缩 — 消息数达到阈值时保存完整上下文为基线快照，再执行压缩</li>
     *   <li>偏差矫正 — 基线建立后每 N 轮，读取基线快照总结后与当前上下文做偏差矫正</li>
     * </ol>
     *
     * @param compressionConfig 压缩配置
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent compressionConfig(AgentCompressionConfig compressionConfig) {
        return this;
    }

    /**
     * 获取上下文压缩配置
     *
     * <p>返回当前 Agent 的上下文压缩配置。若未设置则返回 null（压缩不生效）。
     *
     * @return 压缩配置，未设置则返回 null
     */
    default AgentCompressionConfig compressionConfig() {
        return null;
    }

    /**
     * 设置是否启用 Plan 规划模式
     *
     * <p>开启后 Agent 可先规划再执行（对应 AgentScope {@code enablePlanMode}）。
     * 默认为 false。
     *
     * @param plan 是否启用规划
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent plan(boolean plan) {
        return this;
    }

    /**
     * 设置是否在运行开始时即进入 Plan 只读模式。
     *
     * <p>仅调用 {@link #plan(boolean)} 只会「注册」Plan 工具与中间件，模型仍需自行调用
     * {@code plan_enter} 才会真正只读；本方法置 true 后，实现类应在 {@link #run(String)} /
     * {@link #runStream(String)} 实际调用模型前，对同一个运行上下文预先进入 Plan，
     * 使首轮即处于只读状态（不产生文件写入、命令执行等副作用）。
     * 置 true 时通常也应同时启用 {@link #plan(boolean)}。
     *
     * @param active 是否首轮即进入 Plan 只读模式，默认 false
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent startInPlanMode(boolean active) {
        return this;
    }

    /**
     * 设置默认会话标识（defaultSessionId）。
     *
     * <p>AgentScope 的 ReActAgent 按 sessionId 维护/读取 Agent 状态（如进入 Plan 模式时
     * 需要读取 AgentState）；未设置时相关操作会抛「sessionId must not be null」。
     * 通常传入业务会话 ID，使同一对话跨轮复用状态。
     *
     * @param sessionId 会话标识，不应为 null
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent sessionId(String sessionId) {
        return this;
    }

    /**
     * 注入宿主持有的运行状态存储；底层不默认创建持久状态。
     *
     * @param provider 宿主提供者，null 表示不配置
     * @return 当前实例
     * @throws UnsupportedOperationException 当前实现不支持状态提供者且参数非 null
     */
    default Agent runtimeStateProvider(AgentRuntimeStateProvider provider) {
        if (provider != null) {
            throw new UnsupportedOperationException("当前 Agent 不支持宿主运行状态存储");
        }
        return this;
    }

    /**
     * 设置工作目录（workspace）。
     *
     * <p>Agent 的文件类工具（write_file / list_files 等）与 shell 工具将以该目录为根，
     * 相对路径都在该目录下解析。通常由系统设置「通用设置 - 工作目录基路径」结合会话标识
     * 解析得到；不设置时由底层使用其默认工作目录。
     *
     * @param workspace 工作目录绝对路径，不应为 null
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent workspace(String workspace) {
        return this;
    }

    /**
     * 设置决策客户端（会话配置的决策模型）。
     *
     * <p>决策模型走「System one / decisions」协议（{@link DecisionsClient}，
     * {@code POST /v1/systemone} 或 {@code /v1/decisions}），与对话用 {@link ChatClient}
     * 是两套接口。会话配置了决策模型时由门面挂载，供 Agent 的决策类工具按选择调用。
     * 不支持决策能力的实现必须拒绝非空客户端，避免配置被静默忽略。</p>
     *
     * @param decisionsClient 调用方持有的决策客户端；null 表示清除配置
     * @return 当前 Agent 实例，支持链式调用
     * @throws UnsupportedOperationException 当前实现不支持注入非空决策客户端
     */
    default Agent decisionsClient(DecisionsClient decisionsClient) {
        if (decisionsClient != null) {
            throw new UnsupportedOperationException("当前 Agent 不支持决策客户端");
        }
        return this;
    }

    /**
     * 配置决策模型的风险审批与决策工具能力。
     *
     * <p>调用方拥有注入的决策客户端，Agent 关闭时不得关闭该客户端。
     * 不支持决策能力的实现必须明确拒绝启用配置。</p>
     *
     * @param config 决策配置，null 等同于禁用
     * @return 当前 Agent
     */
    default Agent decisionConfig(AgentDecisionConfig config) {
        if (config != null && config.enabled()) {
            throw new UnsupportedOperationException("当前 Agent 不支持决策配置");
        }
        return this;
    }

    /**
     * 返回当前决策配置。
     *
     * @return 决策配置，默认禁用
     */
    default AgentDecisionConfig decisionConfig() {
        return AgentDecisionConfig.disabled();
    }

    /**
     * 是否允许 shell 工具。
     *
     * <p>与文件类工具不同：文件工具走路径白名单（{@code PathPolicy}），
     * 而 shell 是一条命令字符串，能靠前缀改写拦住的东西有限——{@code cat /etc/passwd}、
     * {@code curl} 外发这类都绕得过去。因此对「不准出工作间」的账号，
     * 正确的做法是把这条通道整个关掉，而不是指望路径规则兜住。</p>
     *
     * <p>默认 {@code true} 表示沿用底层默认（底层默认开启 shell，只在 Plan 模式关闭）。
     * 实现方若不支持 shell 控制，可沿用本默认实现（无副作用）。</p>
     *
     * @param enabled false 表示禁用 shell 工具
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent shellTool(boolean enabled) {
        return this;
    }

    /**
     * 设置规划最大子任务数
     *
     * <p>限制 Plan 模式下单次计划可拆分的最大子任务数量。
     * 0 或负数表示使用框架默认值。
     *
     * @param planMaxTask 最大子任务数
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent planMaxTask(int planMaxTask) {
        return this;
    }

    /**
     * 设置是否打印架构配置（默认开启）。
     *
     * <p>开启后，Agent 运行前（在 {@link #run(String)} 内部）会在控制台输出完整架构图，
     * 包括主 Agent、子 Agent、ChatClient 映射等，便于确认配置正确。在 {@link Agent}
     * 实现中，此信息在实际调用大模型前打印一次。
     *
     * @param printConfig 是否启用，默认 true
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent printConfig(boolean printConfig) {
        return this;
    }

    /**
     * 设置是否开启系统提示词树形打印（默认关闭）。
     *
     * <p>开启后，Agent 运行前（在 {@link #run(String)} 内部）会输出主 Agent 和所有
     * 子 Agent 的系统提示词（system prompt），并以树形结构展示，方便调试和排查问题。
     * 主 Agent 提示词若包含子 Agent，会在 {@link com.chua.common.support.ai.agent.AgentSystemPromptBuilder}
     * 构建阶段自动追加路由表；在 {@link Agent} 中，调用大模型前会一次性输出整棵树。
     *
     * @param debug 是否启用，默认 false
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent debug(boolean debug) {
        return this;
    }

    /**
     * 设置调试 Hook
     *
     * <p>在调用前后、推理、工具执行、错误等阶段回调，用于日志/监控。
     *
     * @param debugHook 调试回调，null 表示不启用
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent debugHook(AgentDebugHook debugHook) {
        return this;
    }

    /**
     * 设置当前 Agent 的定义（主 Agent 元信息）。
     *
     * <p>设置后，{@link #getDefinition()} 可返回此实例，
     * 并且架构图与系统提示词树（在 {@link Agent} 中）会展示更多细节。
     * 若主 Agent 需要被子 Agent 路由表感知，建议使用 {@link AgentDefinition#leader} 设为 true。
     *
     * @param definition Agent 定义
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent definition(AgentDefinition definition) {
        return this;
    }

    /**
     * 设置规划 Hook
     *
     * <p>在进入规划、写出计划、退出规划等阶段回调。
     *
     * @param planHook 规划回调，null 表示不启用
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent planHook(AgentPlanHook planHook) {
        return this;
    }

    /**
     * 获取已注册的子 Agent 定义列表
     *
     * <p>返回所有通过 {@link #subAgent(AgentDefinition)} 注册的子 Agent。
     * 实现类应维护内部列表并返回不可修改的副本。
     *
     * @return 子 Agent 定义列表，若无注册则返回空列表
     */
    default List<AgentDefinition> getSubAgents() {
        return List.of();
    }

    /**
     * 获取主 Agent 定义
     *
     * <p>返回当前 Agent 的定义信息。实现类应在构造时保存 AgentDefinition 并返回。
     *
     * @return Agent 定义，若未设置则返回 null
     */
    default AgentDefinition getDefinition() {
        return null;
    }

    /**
     * 获取完整的系统提示词
     *
     * <p>返回 AgentDefinition 构造时自动生成的 system prompt。
     * 主 Agent 的 prompt 包含子 Agent 路由表，子 Agent 的 prompt 为其原始 instruction。
     * Agent 实现类在与 ChatClient 通信时应使用此方法获取 system prompt。
     *
     * @return 完整的系统提示词，未设置 definition 时返回 null
     */
    default String getSystemPrompt() {
        AgentDefinition def = getDefinition();
        return def != null ? def.getSystemPrompt() : null;
    }

    // ==================== 生产化扩展：暂停持久化 / 预算熔断 / 取消 / 并行工具 / 风险裁决 / 编排 / 计划确认 / 评测 ====================

    /**
     * 设置暂停状态存储
     *
     * <p>人工确认 / 提问挂起时，把可续跑的暂停状态写入该存储并携带 TTL；
     * {@link #resumeStream(String, List)} 恢复时按 replyId 取回。
     * 未设置时实现类可退化为进程内默认存储或不支持挂起。</p>
     *
     * @param suspendStore 暂停状态存储，null 表示移除
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent suspendStore(AgentSuspendStore suspendStore) {
        return this;
    }

    /**
     * 获取暂停状态存储
     *
     * @return 暂停状态存储，未设置时返回 null
     */
    default AgentSuspendStore suspendStore() {
        return null;
    }

    /**
     * 设置预算限制
     *
     * <p>本次运行的最大 Token / 工具调用次数 / 费用 / 时长预算；超出后运行熔断，
     * 产出带熔断原因的错误或终止事件。null 表示不设限。</p>
     *
     * @param budget 预算限制，null 表示不设限
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent budget(AgentBudget budget) {
        return this;
    }

    /**
     * 获取预算限制
     *
     * @return 预算限制，未设置时返回 null
     */
    default AgentBudget budget() {
        return null;
    }

    /**
     * 设置取消令牌
     *
     * <p>外部可在运行中途取消本次执行；实现类应在推理与工具执行边界检查令牌，
     * 被取消时尽快停止并抛出 {@link AgentCancelledException} 或发出终止事件。</p>
     *
     * @param cancellationToken 取消令牌，null 等价于 {@link AgentCancellationToken#none()}
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent cancellationToken(AgentCancellationToken cancellationToken) {
        return this;
    }

    /**
     * 获取取消令牌
     *
     * @return 取消令牌，未设置时返回永不取消的空实现
     */
    default AgentCancellationToken cancellationToken() {
        return AgentCancellationToken.none();
    }

    /**
     * 设置工具安全策略
     *
     * <p>决定哪些工具可以并行执行、哪些必须串行（有副作用 / 高风险工具串行）。
     * 未设置时按只读安全默认策略处理。</p>
     *
     * @param toolSafetyPolicy 工具安全策略，null 表示移除（退回默认策略）
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent toolSafetyPolicy(AgentToolSafetyPolicy toolSafetyPolicy) {
        return this;
    }

    /**
     * 获取工具安全策略
     *
     * @return 工具安全策略，未设置时返回只读安全默认策略
     */
    default AgentToolSafetyPolicy toolSafetyPolicy() {
        return AgentToolSafetyPolicy.readOnlyDefault();
    }

    /**
     * 设置内容护栏
     *
     * <p>在用户输入 / 工具返回 / 模型输出三个边界检查文本：拦截提示注入、
     * 脱敏隐私与凭据。未设置时不做内容检查。</p>
     *
     * @param contentGuard 内容护栏，null 表示不启用
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent contentGuard(AgentContentGuard contentGuard) {
        return this;
    }

    /**
     * 获取内容护栏
     *
     * @return 内容护栏，未设置时返回 null
     */
    default AgentContentGuard contentGuard() {
        return null;
    }

    /**
     * 设置风险裁决器
     *
     * <p>工具执行前回答「这个调用能不能放行」：低风险自动放行，中高风险可走
     * 决策模型裁决，危险操作恒定转人工确认。未设置时不做风险裁决。</p>
     *
     * @param riskAdjudicator 风险裁决器，null 表示不启用
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent riskAdjudicator(AgentRiskAdjudicator riskAdjudicator) {
        return this;
    }

    /**
     * 获取风险裁决器
     *
     * @return 风险裁决器，未设置时返回 null
     */
    default AgentRiskAdjudicator riskAdjudicator() {
        return null;
    }

    /**
     * 设置计划确认器
     *
     * <p>Agent 产出执行计划后先送审批：放行才执行、修订则重新出计划、拒绝则终止。
     * 未设置时计划直接执行（不送审）。</p>
     *
     * @param planConfirmation 计划确认器，null 表示不启用
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent planConfirmation(AgentPlanConfirmation planConfirmation) {
        return this;
    }

    /**
     * 获取计划确认器
     *
     * @return 计划确认器，未设置时返回 null
     */
    default AgentPlanConfirmation planConfirmation() {
        return null;
    }

    /**
     * 设置评测 / 回放钩子
     *
     * <p>在运行开始 / 结束边界回调，用于评测打分、回归对比与审计。
     * 钩子异常不影响主流程。</p>
     *
     * @param evalHook 评测钩子，null 表示不启用
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent evalHook(AgentEvalHook evalHook) {
        return this;
    }

    /**
     * 获取评测 / 回放钩子
     *
     * @return 评测钩子，未设置时返回 null
     */
    default AgentEvalHook evalHook() {
        return null;
    }

    /**
     * 设置多 Agent 编排器
     *
     * <p>用于 {@link #orchestrate(AgentOrchestrationRequest)} 与
     * {@link #orchestrateStream(AgentOrchestrationRequest)} 的编排实现；
     * 未设置时使用默认的 {@link SimpleAgentOrchestrator}。</p>
     *
     * @param orchestrator 编排器，null 表示移除（退回默认实现）
     * @return 当前 Agent 实例，支持链式调用
     */
    default Agent orchestrator(AgentOrchestrator orchestrator) {
        return this;
    }

    /**
     * 获取多 Agent 编排器
     *
     * @return 编排器，未设置时返回默认的 {@link SimpleAgentOrchestrator}
     */
    default AgentOrchestrator orchestrator() {
        return SimpleAgentOrchestrator.INSTANCE;
    }

    /**
     * 多 Agent 编排（同步）
     *
     * <p>便捷入口：把多个 Agent 按 PIPELINE / FAN_OUT 模式编排执行并聚合结果。</p>
     *
     * @param request 编排请求
     * @return 聚合响应
     */
    default AgentResponse orchestrate(AgentOrchestrationRequest request) {
        return orchestrator().orchestrate(request);
    }

    /**
     * 多 Agent 编排（流式）
     *
     * <p>便捷入口：转发各 Agent 的增量 / 工具事件，最后只发一个聚合 COMPLETE。</p>
     *
     * @param request 编排请求
     * @return 事件流
     */
    default Flux<AgentStreamEvent> orchestrateStream(AgentOrchestrationRequest request) {
        return orchestrator().orchestrateStream(request);
    }

    /**
     * 关闭 Agent，释放资源
     */
    @Override
    default void close() {
    }
}
