package com.chua.deeplearning.support.agent.cli;

import com.chua.common.support.ai.AiUsage;
import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentBudget;
import com.chua.common.support.ai.agent.AgentCancellationToken;
import com.chua.common.support.ai.agent.AgentCompressionConfig;
import com.chua.common.support.ai.agent.AgentContextCompressionService;
import com.chua.common.support.ai.agent.AgentContentGuard;
import com.chua.common.support.ai.agent.AgentDebugHook;
import com.chua.common.support.ai.agent.AgentDecisionConfig;
import com.chua.common.support.ai.agent.AgentDefinition;
import com.chua.common.support.ai.agent.AgentEvalHook;
import com.chua.common.support.ai.agent.AgentLoopGuard;
import com.chua.common.support.ai.agent.AgentMode;
import com.chua.common.support.ai.agent.AgentOrchestrator;
import com.chua.common.support.ai.agent.AgentPlanConfirmation;
import com.chua.common.support.ai.agent.AgentPlanHook;
import com.chua.common.support.ai.agent.AgentResponse;
import com.chua.common.support.ai.agent.AgentRetryConfig;
import com.chua.common.support.ai.agent.AgentRiskAdjudicator;
import com.chua.common.support.ai.agent.AgentRuntimeStateProvider;
import com.chua.common.support.ai.agent.AgentStreamEvent;
import com.chua.common.support.ai.agent.AgentTool;
import com.chua.common.support.ai.agent.AgentToolSafetyPolicy;
import com.chua.common.support.ai.agent.DecisionsAgentRiskAdjudicator;
import com.chua.common.support.ai.agent.DecisionsAgentTool;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import com.chua.common.support.ai.chat.ChatMessage;
import com.chua.common.support.ai.chat.ChatSyncResponse;
import com.chua.common.support.ai.chat.DecisionsClient;
import com.chua.common.support.ai.mcp.AgentToolMcpServer;
import com.chua.common.support.ai.mcp.McpManager;
import com.chua.deeplearning.support.agent.AgentDecisionMcp;
import com.chua.common.support.ai.memory.MemoryConfig;
import com.chua.common.support.ai.skill.SkillHandler;
import com.chua.common.support.ai.skill.SkillResult;
import com.chua.common.support.ai.skill.SkillManager;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonNode;
import com.chua.common.support.utils.DigestUtils;
import com.chua.common.support.utils.PathContainment;
import com.chua.deeplearning.support.engine.CliModelRunner;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Shared contract, session isolation and lifecycle for optional native CLI Agents.
 *
 * <p>These executors are SINGLE leaves. They use the selected channel's model,
 * endpoint and API key without enforcing any model/vendor naming convention.
 * Native read-only permissions do not implement the host tool approval bridge.</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public abstract class AbstractCliAgent implements Agent {

    /** 日志器；本类不依赖 Lombok，显式声明以便编译期可读。 */
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AbstractCliAgent.class);

    /** 宿主记忆检索时最多注入的条目数。 */
    private static final int MEMORY_SEARCH_LIMIT = 5;

    /** 压缩服务输出的早期上下文标记（与 {@code AgentContextCompressionService} 同口径）。 */
    private static final String COMPRESSED_PREFIX = "[COMPRESSED_CONTEXT]";

    /** Default bounded duration even when the caller has no time budget. */
    private static final long DEFAULT_TIMEOUT_MILLIS = 300_000;

    /** Prompt limit prevents allocating unbounded pipe buffers. */
    private static final int MAX_INPUT_CHARS = 4 * 1024 * 1024;

    /** Provider identifier, independent of model provider. */
    private final String provider;

    /** Existing-only native executable locator. */
    private final CliModelRunner.CliDescriptor descriptor;

    /** Active invocation; one instance cannot run two turns concurrently. */
    private final AtomicReference<CliAgentProcess> active = new AtomicReference<>();

    /** Closed agents cannot create additional processes. */
    private final AtomicBoolean closed = new AtomicBoolean();

    /** Cooperative interruption and loop counters. */
    private volatile AgentLoopGuard guard = new AgentLoopGuard();

    /** External cancellation token. */
    private volatile AgentCancellationToken cancellation = AgentCancellationToken.none();

    /** Channel client used only as a configuration source, never closed here. */
    private volatile ChatClient client;

    /** Main Agent metadata. */
    private volatile AgentDefinition definition;

    /** Explicitly authorized workspace; never falls back to process cwd. */
    private volatile Path workspace;

    /** Business session identity, distinct from the native CLI session UUID. */
    private volatile String businessSession;

    /** Default state is private to this Agent and never persists platform mappings. */
    private final EphemeralCliRuntimeStateProvider ownedRuntimeState = new EphemeralCliRuntimeStateProvider();

    /** Host-injected providers are borrowed and retain their own lifecycle. */
    private volatile AgentRuntimeStateProvider runtimeState = ownedRuntimeState;

    /**
     * 跨异步线程传播调用方上下文的构造器。
     *
     * <p>PIPELINE / FAN_OUT 走的是进程内的 {@code AgentTaskOrchestrator}，子 Agent 用
     * {@code ChatClient} 在宿主 JVM 执行——与原生 CLI 子进程无关。因此这里必须支持
     * 上下文传播，否则编排时子任务会丢失调用方用户身份与类加载器。
     * 默认 identity：宿主未注入时只是不传播，不影响编排本身。</p>
     */
    private volatile java.util.function.Supplier<java.util.function.UnaryOperator<Runnable>>
            executionContext = java.util.function.UnaryOperator::identity;

    /** 决策客户端仅作配置来源，生命周期由宿主持有，本类不关闭。 */
    private volatile DecisionsClient decisionsClient;

    /** 决策能力配置；{@code null} 表示尚未接管。 */
    private volatile AgentDecisionConfig decisionSettings;

    /** 宿主显式注入的风险裁决器；为空时按决策配置在进程内构造。 */
    private volatile AgentRiskAdjudicator declaredRiskAdjudicator;

    /** 本轮启动的进程内 MCP 桥：每轮创建、回合结束即关闭。 */
    private volatile AgentToolMcpServer decisionToolServer;

    /**
     * 宿主通过 {@code tool(..)} / {@code skill(..)} 注册的进程内工具。
     *
     * <p>原生 CLI 无法回调本进程对象，因此这些工具与决策工具一起并入同一个
     * {@link AgentToolMcpServer}，子进程按 MCP 协议调用，执行仍在宿主进程内。
     * 未注册时桥的行为与此前完全一致（只暴露决策工具或不启动）。</p>
     */
    private final java.util.Map<String, AgentTool> hostTools = new java.util.LinkedHashMap<>();

    /**
     * 宿主声明的资源预算；{@code null} 或全维度不限时不做任何熔断。
     *
     * <p>预算在适配层兑现：每轮解析原生事件流时累计 usage / 工具调用 / 耗时，
     * 任一维度越界即中断本轮并回一个 ERROR 事件，不依赖子进程配合。</p>
     */
    private volatile AgentBudget hostBudget;

    /** 长期记忆配置；{@code null} 表示不启用宿主侧记忆。 */
    private volatile MemoryConfig hostMemoryConfig;

    /** 由 {@link #hostMemoryConfig} 惰性创建的记忆管理器。 */
    private volatile com.chua.common.support.ai.memory.MemoryManager hostMemory;

    /** 宿主侧上下文压缩配置；启用时由本类重建对话上下文，不续接原生会话。 */
    private volatile AgentCompressionConfig hostCompression;

    /** 压缩模式下的宿主对话记录（仅在 {@link #hostCompression} 启用时使用）。 */
    private final List<ChatMessage> hostTranscript = java.util.Collections.synchronizedList(new ArrayList<>());

    /** 按 {@link #hostCompression} 惰性创建的压缩服务。 */
    private volatile AgentContextCompressionService hostCompressionService;

    /** 是否允许把宿主 MCP/技能/工具经桥交给子进程。 */
    private volatile boolean mcpEnabled = true;

    /** 宿主 MCP 管理器（可选）；其工具并入同一座桥。 */
    private volatile McpManager hostMcpManager;

    /** 宿主技能管理器（可选）；其技能并入同一座桥。 */
    private volatile SkillManager hostSkillManager;

    /** 是否进入规划模式（提示级）。 */
    private volatile boolean planEnabled;

    /** 计划子任务上限（提示级）；≤0 表示不限制。 */
    private volatile int planMaxTask;

    /** 工具轮数上限（提示级）；≤0 表示不限制。 */
    private volatile int maxToolIterations;

    /**
     * 运行模式；SINGLE / PIPELINE / FAN_OUT 复用共享编排器，
     * AUTO / ROUTER / PLAN_AND_EXECUTE 由 CLI 本地编排兑现。
     */
    private volatile AgentMode mode = AgentMode.SINGLE;

    /** 重试次数；-1 无限、0 不重试、N 重试 N 次。 */
    private volatile int maxRetries;

    /** 重试退避策略。 */
    private volatile AgentRetryConfig.BackoffStrategy retryStrategy =
            AgentRetryConfig.BackoffStrategy.EXPONENTIAL;

    /** 重试基础延迟（毫秒）。 */
    private volatile long retryBaseDelay = 1000L;

    /** 重试最大延迟（封顶值，毫秒）。 */
    private volatile long retryMaxDelay = 30000L;

    /** 子 Agent 定义（供 PIPELINE / FAN_OUT 编排）。 */
    private final java.util.List<AgentDefinition> subAgents = new java.util.ArrayList<>();

    /** 子 Agent 绑定的 ChatClient，按定义 id 索引。 */
    private final java.util.Map<String, ChatClient> agentChatClients =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Creates an optional executor without starting or installing anything.
     *
     * @param provider Agent SPI name
     * @param binary native executable name
     */
    protected AbstractCliAgent(String provider, String binary) {
        this.provider = provider;
        descriptor = new CliModelRunner.CliDescriptor(provider, binary, List.of(), null, null);
    }

    /**
     * Declares only capabilities actually implemented by this adapter.
     *
     * <p>{@code tool} / {@code skill} 现在经进程内 MCP 桥真实兑现（宿主执行器在
     * 子进程调用时运行），因此声明 {@code mcp} 与 {@code skills}；子 Agent、
     * 记忆、规划、压缩、预算、HITL 恢复仍未接线，不声明。</p>
     *
     * @return immutable capability names
     */
    @Override
    public Set<String> supportedFeatures() {
        // memory / planning / plan-task-limit / tool-iterations / budget 与
        // mode:PIPELINE / mode:FAN_OUT / mode:AUTO / mode:ROUTER / mode:PLAN_AND_EXECUTE / retry
        // 都在适配层兑现（长期记忆检索注入与轮次回写、提示级规划与工具轮数约束、
        // 事件流用量熔断、AUTO/ROUTER 委派标记代执行与 PLAN 两阶段编排、整轮无进展时
        // 按退避重跑子进程）；compression 仍不声明——原生会话历史由 CLI 自管，
        // 宿主无法介入压缩。
        return Set.of("mode:SINGLE", "mode:PIPELINE", "mode:FAN_OUT", "mode:AUTO",
                "mode:ROUTER", "mode:PLAN_AND_EXECUTE",
                "stream", "native-session", "native-read-only",
                "shell-control", "mcp", "skills", "memory", "planning",
                "plan-task-limit", "tool-iterations", "budget", "retry",
                "compression", "runtime-state");
    }

    /** @return true when an existing native executable can be used directly */
    @Override
    public boolean available() {
        return executable() != null;
    }

    /** @return actionable availability reason without starting a CLI */
    @Override
    public String unavailableReason() {
        return available() ? null : "Install the native CLI and set deeplearning.cli." + provider
                + ".bin to its executable; shell wrappers are not executed";
    }

    /**
     * Resolves an existing executable, including known Windows npm native layouts.
     *
     * @return executable path, or null
     */
    final Path executable() {
        Path located = CliModelRunner.probe(descriptor);
        if (located == null) {
            return null;
        }
        String name = located.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")
                || name.endsWith(".exe")) {
            return located;
        }
        return npmExecutable(located.getParent());
    }

    /**
     * Looks for a known native npm executable without evaluating a shell wrapper.
     *
     * @param npmDirectory directory containing the PATH wrapper
     * @return native executable, or null
     */
    protected abstract Path npmExecutable(Path npmDirectory);

    /**
     * Builds individual argv entries for a native turn.
     *
     * @param executable existing native executable
     * @param channel explicit channel configuration
     * @param nativeSession previous native session, or null
     * @param stateDirectory isolated native state root
     * @return argv without secrets or user prompt
     */
    protected abstract List<String> command(Path executable, Channel channel, String nativeSession, Path stateDirectory);

    /**
     * Creates an isolated child environment.
     *
     * @param channel channel configuration
     * @param stateDirectory isolated native state root
     * @return child-only environment overlay
     */
    protected abstract Map<String, String> environment(Channel channel, Path stateDirectory) throws IOException;

    /**
     * Whether this native CLI needs an explicit channel credential.
     *
     * <p>Most CLIs receive the channel key through argv or environment. Runtimes
     * that authenticate through their own account (for example an OS keyring)
     * return {@code false} so a placeholder credential is not required.</p>
     *
     * @return true when the channel must carry a non-blank key
     */
    protected boolean requiresChannelKey() {
        return true;
    }

    /**
     * Encodes the prompt written to the child's stdin.
     *
     * <p>Prompt-in-stdin keeps the user text out of the process command line.
     * Runtimes whose stdin is a JSON protocol override this to wrap the prompt.</p>
     *
     * @param input   effective prompt, already carrying recalled memory
     * @param channel channel snapshot
     * @return exact stdin payload without a trailing newline
     */
    protected String stdinPayload(String input, Channel channel) {
        return input;
    }

    /**
     * Writes native configuration that must exist before the child starts.
     *
     * <p>Called once per turn, after the MCP bridge is started and before the
     * process is spawned. Implementations must only touch state they can restore
     * in {@link #afterNativeTurn(Path)}.</p>
     *
     * @param workspaceDirectory authorized workspace
     * @param stateDirectory     isolated native state root
     * @param channel            channel snapshot
     * @throws IOException native configuration could not be written
     */
    protected void beforeNativeTurn(Path workspaceDirectory, Path stateDirectory, Channel channel) throws IOException {
    }

    /**
     * Restores native configuration written by {@link #beforeNativeTurn(Path, Path, Channel)}.
     *
     * @param workspaceDirectory authorized workspace
     */
    protected void afterNativeTurn(Path workspaceDirectory) {
    }

    /**
     * Dispatches an event to the corresponding native parser.
     *
     * @param protocol invocation-local parser
     * @param event parsed JSON object
     */
    protected abstract void parse(CliAgentProtocol protocol, JsonNode event);

    /**
     * Runs a turn and aggregates only the common stream's text and usage.
     *
     * @param input user prompt
     * @return completed response
     */    @Override
    public AgentResponse run(String input) {
        if (mode == AgentMode.AUTO || mode == AgentMode.ROUTER || mode == AgentMode.PLAN_AND_EXECUTE) {
            return runLocalOrchestration(input, event -> { });
        }
        if (com.chua.common.support.ai.agent.AgentTaskOrchestrator.supports(mode)) {
            return com.chua.common.support.ai.agent.AgentTaskOrchestrator.run(
                    this, mode, input, getSubAgents(), agentChatClients);
        }
        StringBuilder output = new StringBuilder();
        AtomicReference<com.chua.common.support.ai.AiUsage> usage = new AtomicReference<>();
        executeWithRetry(input, event -> {
            if (event.getType() == AgentStreamEvent.Type.REASONING_DELTA) {
                output.append(event.getDelta());
            } else if (event.getType() == AgentStreamEvent.Type.COMPLETE) {
                usage.set(event.getUsage());
            }
        });
        return AgentResponse.builder().output(output.toString()).mode(AgentMode.SINGLE.name())
                .selectedAgent(agentId()).usage(usage.get())
                .metadata(Map.of("provider", provider, "permissions", "native-read-only")).build();
    }

    /**
     * Executes blocking native I/O on boundedElastic; subscriber cancellation owns
     * only this subscription's process, including cancellation before startup.
     *
     * @param input user prompt
     * @return real native event stream
     */
    @Override
    public Flux<AgentStreamEvent> runStream(String input) {
        if (mode == AgentMode.AUTO || mode == AgentMode.ROUTER || mode == AgentMode.PLAN_AND_EXECUTE) {
            return Flux.<AgentStreamEvent>create(sink -> {
                runLocalOrchestration(input, event -> {
                    if (!sink.isCancelled()) {
                        sink.next(event);
                    }
                });
                if (!sink.isCancelled()) {
                    sink.complete();
                }
            }).subscribeOn(Schedulers.boundedElastic());
        }
        if (com.chua.common.support.ai.agent.AgentTaskOrchestrator.supports(mode)) {
            return com.chua.common.support.ai.agent.AgentTaskOrchestrator.runStream(
                    this, mode, input, getSubAgents(), agentChatClients);
        }
        return Flux.<AgentStreamEvent>create(sink -> {
            CliAgentProcess execution = new CliAgentProcess();
            sink.onCancel(execution::cancel);
            if (!sink.isCancelled()) {
                try {
                    executeWithRetry(input, event -> {
                        if (!sink.isCancelled()) {
                            sink.next(event);
                        }
                    });
                    sink.complete();
                } catch (RuntimeException e) {
                    if (!sink.isCancelled()) {
                        sink.next(AgentStreamEvent.builder().type(AgentStreamEvent.Type.ERROR)
                                .agentId(agentId()).toolOutput(e.getMessage())
                                .timestamp(System.currentTimeMillis()).build());
                        sink.complete();
                    }
                }
            }
        }).subscribeOn(Schedulers.boundedElastic());
    }

    /** 委派标记：主 Agent 回合正文里 {@code [[DELEGATE:<id>]]} 即委派给该子 Agent。 */
    private static final java.util.regex.Pattern DELEGATION_MARKER =
            java.util.regex.Pattern.compile("\\[\\[DELEGATE:([A-Za-z0-9_-]+)\\]\\]");

    /** 计划子任务上限缺省值（与 langchain4j 同口径）。 */
    private static final int DEFAULT_PLAN_TASK = 5;

    /**
     * CLI 本地编排入口：AUTO / ROUTER / PLAN_AND_EXECUTE。
     *
     * <p>这三种模式不走共享 {@link com.chua.common.support.ai.agent.AgentTaskOrchestrator}
     * （{@code supports()} 只认 PIPELINE / FAN_OUT，改它会劫持进程内引擎的原生 AUTO/ROUTER/
     * PLAN 路径），由本类在适配层兑现，语义与进程内引擎一致：</p>
     * <ul>
     *   <li><b>ROUTER / AUTO</b> — 主 Agent 回合先产出路由判定：正文里输出可解析的
     *       {@code [[DELEGATE:<子Agent id>]]} 标记即视为委派，宿主代执行对应子 Agent 的
     *       ChatClient（与 AgentTaskOrchestrator 的委派同口径，委派输入是原始用户输入）；
     *       未输出标记时按主 Agent 自身答复交付（AUTO 即「LLM 自主决定是否委派」）。</li>
     *   <li><b>PLAN_AND_EXECUTE</b> — 两个真实 CLI 回合：先以规划约束提示产出计划，
     *       再把计划注入第二轮提示执行；计划经 REASONING_DELTA 事件透出。</li>
     * </ul>
     *
     * <p>取消与预算口径：每个回合各自过取消令牌与预算熔断（多回合模式按回合计界，
     * 不跨回合累计）；委派子调用的用量并入最终 COMPLETE 的聚合用量。</p>
     *
     * @param input    用户输入
     * @param receiver 事件消费者（阻塞调用传空消费者）
     * @return 编排结果
     */
    private AgentResponse runLocalOrchestration(String input, Consumer<AgentStreamEvent> receiver) {
        if (mode == AgentMode.PLAN_AND_EXECUTE) {
            return runPlanAndExecute(input, receiver);
        }
        return runRouterOrAuto(input, receiver);
    }

    /**
     * AUTO / ROUTER：主回合路由 → 命中委派标记则宿主代执行子 Agent。
     *
     * @param input    用户输入
     * @param receiver 事件消费者
     * @return 编排结果
     */
    private AgentResponse runRouterOrAuto(String input, Consumer<AgentStreamEvent> receiver) {
        requireBoundSubClients();
        StringBuilder mainText = new StringBuilder();
        AtomicReference<AiUsage> mainUsage = new AtomicReference<>();
        executeWithRetry(delegationPrompt(input), event ->
                collectOrchestratedTurn(event, mainText, mainUsage, receiver));
        String answer = mainText.toString();
        java.util.regex.Matcher matcher = DELEGATION_MARKER.matcher(answer);
        if (!matcher.find()) {
            // AUTO：主 Agent 自主决定不委派；ROUTER 未给出标记时同样按主答复交付。
            AiUsage usage = mainUsage.get();
            receiver.accept(completeEvent(usage));
            return AgentResponse.builder().output(answer).mode(mode.name()).selectedAgent(agentId())
                    .usage(usage)
                    .metadata(Map.of("provider", provider, "permissions", "native-read-only")).build();
        }
        String target = matcher.group(1);
        ChatClient child = agentChatClients.get(target);
        if (child == null) {
            throw new IllegalStateException("委派目标子 Agent 未绑定 ChatClient: " + target);
        }
        receiver.accept(AgentStreamEvent.builder().type(AgentStreamEvent.Type.TOOL_START)
                .agentId(agentId()).toolName("delegate_" + target).toolInput(input)
                .timestamp(System.currentTimeMillis()).build());
        ChatSyncResponse sub = child.chatSyncWithResponse(input);
        String subText = sub == null ? "" : sub.getText();
        AiUsage subUsage = sub == null ? null : sub.getUsage();
        receiver.accept(AgentStreamEvent.builder().type(AgentStreamEvent.Type.TOOL_RESULT)
                .agentId(agentId()).toolName("delegate_" + target).toolOutput(subText)
                .usage(subUsage).timestamp(System.currentTimeMillis()).build());
        AiUsage usage = mergeUsage(mainUsage.get(), subUsage);
        receiver.accept(completeEvent(usage));
        return AgentResponse.builder().output(subText).mode(mode.name()).selectedAgent(target)
                .usage(usage)
                .metadata(Map.of("provider", provider, "permissions", "native-read-only",
                        "delegated", target)).build();
    }

    /**
     * PLAN_AND_EXECUTE：规划回合产出计划 → 执行回合按计划跑。
     *
     * @param input    用户输入
     * @param receiver 事件消费者
     * @return 编排结果
     */
    private AgentResponse runPlanAndExecute(String input, Consumer<AgentStreamEvent> receiver) {
        int bound = planMaxTask > 0 ? planMaxTask : DEFAULT_PLAN_TASK;
        StringBuilder planText = new StringBuilder();
        AtomicReference<AiUsage> planUsage = new AtomicReference<>();
        executeWithRetry("【规划阶段】请先为以下任务输出执行计划：最多 " + bound
                + " 个编号子任务，只输出计划清单，不要执行任务。\n任务：" + input,
                event -> collectOrchestratedTurn(event, planText, planUsage, receiver));
        // 计划作为 reasoning 事件透出，消费者可见「先规划」的过程证据。
        receiver.accept(AgentStreamEvent.builder()
                .type(AgentStreamEvent.Type.REASONING_DELTA).agentId("plan")
                .delta(planText.toString()).timestamp(System.currentTimeMillis()).build());
        StringBuilder answer = new StringBuilder();
        AtomicReference<AiUsage> execUsage = new AtomicReference<>();
        executeWithRetry("【执行阶段】请按以下计划执行任务：\n" + planText + "\n\n原始任务：" + input,
                event -> collectOrchestratedTurn(event, answer, execUsage, receiver));
        AiUsage usage = mergeUsage(planUsage.get(), execUsage.get());
        receiver.accept(completeEvent(usage));
        return AgentResponse.builder().output(answer.toString())
                .mode(AgentMode.PLAN_AND_EXECUTE.name()).selectedAgent(agentId())
                .usage(usage)
                .metadata(Map.of("provider", provider, "permissions", "native-read-only",
                        "plan", planText.toString())).build();
    }

    /**
     * 编排回合的事件收集：正文增量累计、副作用用量记录；编排模式下不透出单回合
     * COMPLETE（最终聚合用量由编排器统一发一次）。
     *
     * @param event    回合事件
     * @param text     正文累加器
     * @param usage    回合用量累加器
     * @param receiver 对外事件消费者
     */
    private void collectOrchestratedTurn(AgentStreamEvent event, StringBuilder text,
            AtomicReference<AiUsage> usage, Consumer<AgentStreamEvent> receiver) {
        if (event == null || event.getType() == null) {
            return;
        }
        if (event.getType() == AgentStreamEvent.Type.REASONING_DELTA) {
            String delta = event.getDelta();
            if (delta != null) {
                text.append(delta);
            }
        } else if (event.getType() == AgentStreamEvent.Type.COMPLETE) {
            usage.set(event.getUsage());
            return;
        }
        receiver.accept(event);
    }

    /**
     * 构造编排终态完成事件。
     *
     * @param usage 聚合用量，可为 null
     * @return COMPLETE 事件
     */
    private AgentStreamEvent completeEvent(AiUsage usage) {
        return AgentStreamEvent.builder().type(AgentStreamEvent.Type.COMPLETE)
                .agentId(agentId()).usage(usage).timestamp(System.currentTimeMillis()).build();
    }

    /**
     * 主回合提示：注入委派协议与可用子 Agent 清单，让主 Agent 的路由判定可解析。
     *
     * @param input 用户输入
     * @return 带委派协议的主回合提示
     */
    private String delegationPrompt(String input) {
        String ids = String.join(", ", agentChatClients.keySet());
        return "【委派协议】如需把任务交给子 Agent 处理，请在答复开头输出 [[DELEGATE:<子Agent标识>]]"
                + "（可用子 Agent：" + ids + "）；不需要委派就直接作答。\n" + input;
    }

    /**
     * AUTO / ROUTER 要求至少绑定一个子 Agent 客户端，否则无从委派。
     */
    private void requireBoundSubClients() {
        if (agentChatClients.isEmpty()) {
            throw new IllegalStateException("mode " + mode
                    + " requires at least one bound sub-agent ChatClient");
        }
    }

    /**
     * 合并主回合与委派子调用的用量（缺失维度按 0 计，费用求和）。
     *
     * @param primary 主回合用量，可为 null
     * @param child   子调用用量，可为 null
     * @return 合并用量；两者皆空时 null
     */
    private static AiUsage mergeUsage(AiUsage primary, AiUsage child) {
        if (primary == null && child == null) {
            return null;
        }
        long input = sum(primary == null ? null : primary.getInputTokens(),
                child == null ? null : child.getInputTokens());
        long output = sum(primary == null ? null : primary.getOutputTokens(),
                child == null ? null : child.getOutputTokens());
        long total = sum(primary == null ? null : primary.getTotalTokens(),
                child == null ? null : child.getTotalTokens());
        java.math.BigDecimal cost = sumCost(primary == null ? null : primary.getTotalCost(),
                child == null ? null : child.getTotalCost());
        AiUsage.AiUsageBuilder builder = AiUsage.builder();
        builder.inputTokens(primary == null || primary.getInputTokens() == null
                ? (child == null || child.getInputTokens() == null ? null : child.getInputTokens())
                : primary.getInputTokens() + (child == null ? 0 : child.getInputTokens()));
        builder.outputTokens(primary == null || primary.getOutputTokens() == null
                ? (child == null || child.getOutputTokens() == null ? null : child.getOutputTokens())
                : primary.getOutputTokens() + (child == null ? 0 : child.getOutputTokens()));
        builder.totalTokens(total == 0 ? null : (int) Math.min(total, Integer.MAX_VALUE));
        builder.totalCost(cost);
        return builder.build();
    }

    /** @param left 左值 @param right 右值 @return 求和（任一为 null 按 0） */
    private static long sum(Integer left, Integer right) {
        return (left == null ? 0 : left) + (right == null ? 0 : right);
    }

    /**
     * 费用求和（缺失按 0）。
     *
     * @param left  左值
     * @param right 右值
     * @return 求和；两者皆空时 null
     */
    private static java.math.BigDecimal sumCost(java.math.BigDecimal left, java.math.BigDecimal right) {
        if (left == null && right == null) {
            return null;
        }
        return (left == null ? java.math.BigDecimal.ZERO : left)
                .add(right == null ? java.math.BigDecimal.ZERO : right);
    }

    /**
     * Validates, locks and runs one process. Partial or failed output never emits
     * COMPLETE and never replaces the saved successful native session.
     *
     * @param input user input
     * @param execution process owner
     * @param receiver common event consumer
     */
    private void execute(String input, CliAgentProcess execution, Consumer<AgentStreamEvent> receiver) {
        if (input == null || input.isBlank() || input.length() > MAX_INPUT_CHARS) {
            throw new IllegalArgumentException("A non-blank prompt within the CLI size limit is required");
        }
        if (closed.get()) {
            throw new IllegalStateException("Native CLI Agent is closed");
        }
        if (!active.compareAndSet(null, execution)) {
            throw new IllegalStateException("Native CLI Agent already has an active turn");
        }
        try {
            if (closed.get()) {
                throw new IllegalStateException("Native CLI Agent is closed");
            }
            guard.reset();
            Channel channel = channel();
            String displayId = agentId();
            // 决策工具经进程内 MCP 桥暴露给原生 CLI；本轮开始时启动，回合结束在 finally 关闭。
            openDecisionToolServer(displayId);
            String businessId = businessSession;
            Path root = workspace;
            if (root == null || !Files.isDirectory(root)) {
                throw new IllegalStateException("An existing explicit Agent workspace is required");
            }
            Path binary = executable();
            if (binary == null) {
                throw new IllegalStateException(unavailableReason());
            }
            try (AgentRuntimeStateProvider.State stateLease = runtimeState.open(runtimeNamespace(root, channel, displayId, businessId))) {
                Path state = stateLease.directory().toAbsolutePath().normalize();
                if (!Files.isDirectory(state)) {
                    throw new IllegalStateException("Native runtime state requires an existing private directory");
                }
                Path lockPath = owned(state, "turn.lock");
                try (FileChannel lockChannel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                     FileLock lock = lockChannel.tryLock()) {
                    if (lock == null) {
                        throw new IllegalStateException("This native CLI session already has an active turn");
                    }
                    String previous = businessId == null ? null
                            : AgentRuntimeStateProvider.requireSessionId(stateLease.loadSessionId());
                    CliAgentProtocol protocol = new CliAgentProtocol(displayId, receiver, channel.key());
                    // 宿主侧长期记忆：命中则把相关记忆注入本轮输入（不改原生历史）。
                    String effectiveInput = injectMemory(input);
                    // 压缩模式：宿主用压缩上下文重建本轮输入，并关闭原生会话续接，
                    // 否则原生历史与压缩上下文叠加，压缩等于无效。
                    if (compressionEnabled()) {
                        effectiveInput = compressInput(effectiveInput, root);
                        previous = null;
                    }
                    AgentBudget budget = hostBudget;
                    long startedAt = System.currentTimeMillis();
                    java.util.concurrent.atomic.AtomicLong toolCalls =
                            new java.util.concurrent.atomic.AtomicLong();
                    java.util.concurrent.atomic.AtomicLong totalTokens =
                            new java.util.concurrent.atomic.AtomicLong();
                    StringBuilder answerText = new StringBuilder();
                    beforeNativeTurn(root, state, channel);
                    int exit = execution.execute(command(binary, channel, previous, state), environment(channel, state), root,
                            stdinPayload(effectiveInput, channel), channel.timeoutMillis(), () -> cancellation.isCancelled() || guard.isInterrupted(), line -> {
                                JsonNode event;
                                try {
                                    event = Json.parse(line);
                                } catch (RuntimeException e) {
                                    throw new IllegalStateException("Native CLI produced invalid JSON");
                                }
                                if (!event.isObject()) {
                                    throw new IllegalStateException("Native CLI produced a non-object JSON event");
                                }
                                parse(protocol, event);
                                collectAnswerText(event, answerText);
                                // 预算熔断：任一维度越界即中止本轮，避免无限消耗。
                                if (budget != null) {
                                    accumulateUsage(event, toolCalls, totalTokens);
                                    String exceeded = budgetExceeded(budget, startedAt, toolCalls.get(), totalTokens.get());
                                    if (exceeded != null) {
                                        throw new IllegalStateException(exceeded);
                                    }
                                }
                            });
                    if (budget != null && exit == 0) {
                        String exceeded = budgetExceeded(budget, startedAt, toolCalls.get(), totalTokens.get());
                        if (exceeded != null) {
                            throw new IllegalStateException(exceeded);
                        }
                    }
                    // 轮次完成：把本轮输入与最终答复回写长期记忆。
                    autoSaveMemory(effectiveInput, answerText.toString());
                    if (protocol.failure() != null) {
                        throw new IllegalStateException(protocol.failure());
                    }
                    if (exit != 0 || !protocol.complete()) {
                        String diagnosis = execution.diagnostic();
                        throw new IllegalStateException(diagnosis != null ? diagnosis
                                : "Native CLI ended without a successful terminal event (exit=" + exit + ")");
                    }
                    if (businessId != null && protocol.sessionId() != null) {
                        stateLease.saveSessionId(AgentRuntimeStateProvider.requireSessionId(protocol.sessionId()));
                    }
                    if (compressionEnabled()) {
                        recordCompressedTurn(answerText.toString());
                    }
                    receiver.accept(AgentStreamEvent.builder().type(AgentStreamEvent.Type.COMPLETE)
                            .agentId(displayId).usage(protocol.usage()).timestamp(System.currentTimeMillis()).build());
                } catch (OverlappingFileLockException e) {
                    throw new IllegalStateException("This native CLI session already has an active turn");
                }
            }
        } catch (CancellationException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Native CLI invocation interrupted");
        } catch (IOException e) {
            throw new IllegalStateException("Native CLI could not start or access its isolated session state");
        } catch (java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("Native CLI invocation timed out");
        } finally {
            execution.close();
            closeDecisionToolServer();
            afterNativeTurn(workspace);
            active.compareAndSet(execution, null);
            if (closed.get()) {
                closeOwnedRuntimeState();
            }
        }
    }

    /**
     * Snapshots explicit channel credentials without invoking a model.
     *
     * @return validated channel configuration
     */
    private Channel channel() {
        ChatClient current = client;
        if (current == null) {
            throw new IllegalStateException("An explicit ChatClient channel is required");
        }
        ChatClientSetting setting = current.getSetting();
        String model = current.getModel();
        if ((model == null || model.isBlank()) && setting != null) {
            model = setting.getModel();
        }
        String key = current.getApiKey();
        boolean keyRequired = requiresChannelKey();
        if (model == null || model.isBlank() || (keyRequired && (key == null || key.isBlank()))) {
            throw new IllegalStateException("The native CLI requires an explicit channel model and API key");
        }
        if (key != null && key.chars().anyMatch(value -> value < 32 || value == 127)) {
            // ProcessBuilder's invalid-environment exception includes the value.
            throw new IllegalArgumentException("The native CLI channel API key contains unsupported control characters");
        }
        String endpoint = current.getBaseUrl();
        if (endpoint != null && !endpoint.isBlank()) {
            URI uri;
            try {
                uri = URI.create(endpoint);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("The native CLI channel endpoint is invalid");
            }
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
                throw new IllegalArgumentException("The native CLI requires an HTTP(S) endpoint without embedded credentials");
            }
        }
        if (setting != null && setting.getExtraHeaders() != null && !setting.getExtraHeaders().isEmpty()) {
            // 自定义头不再被拒绝：CLI 子进程需要它们（网关/中转鉴权、组织头等）。
            // 头值只注入子进程环境，不进命令行，也不进 toString。
            for (Map.Entry<String, String> header : setting.getExtraHeaders().entrySet()) {
                if (header.getKey() == null || header.getKey().isBlank()) {
                    throw new IllegalArgumentException("The native CLI channel header name must not be blank");
                }
                if (header.getValue() == null) {
                    // Map.copyOf 在值为 null 时抛 NPE（且信息里没有头名），这里先给出可诊断的错误。
                    throw new IllegalArgumentException("The native CLI channel header value must not be null");
                }
                if (header.getValue().chars()
                        .anyMatch(value -> value < 32 && value != '\t' || value == 127)) {
                    throw new IllegalArgumentException(
                            "The native CLI channel header value contains unsupported control characters");
                }
            }
        }
        long timeout = setting != null && setting.getTimeoutMillis() != null && setting.getTimeoutMillis() > 0
                ? setting.getTimeoutMillis() : DEFAULT_TIMEOUT_MILLIS;
        String system = getSystemPrompt();
        if ((system == null || system.isBlank()) && setting != null) {
            system = setting.getSystem();
        }
        Map<String, String> headers = setting == null || setting.getExtraHeaders() == null
                ? Map.of() : Map.copyOf(setting.getExtraHeaders());
        String authHeader = setting == null ? null : setting.getAuthHeader();
        String proxy = setting == null ? null : setting.getProxy();
        return new Channel(model, key, endpoint, system, timeout, headers, authHeader, proxy);
    }

    /**
     * Projects the channel's static proxy configuration into child-process
     * environment variables.
     *
     * <p>A native CLI receives no parent environment beyond a fixed whitelist, so
     * a configured proxy has to be materialized explicitly. HTTP(S) proxies fill
     * both the protocol-specific and the catch-all variables in upper and lower
     * case, because curl, Node and Python each read a different subset. A SOCKS
     * proxy only fills the catch-all variables: advertising it as
     * {@code HTTP_PROXY} makes HTTP clients treat it as an HTTP proxy and fail.</p>
     *
     * @param channel immutable channel snapshot
     * @return proxy variables, empty when the channel configures no proxy
     */
    protected static Map<String, String> proxyEnvironment(Channel channel) {
        String proxy = channel.proxy();
        if (proxy == null || proxy.isBlank()) {
            return Map.of();
        }
        if (proxy.chars().anyMatch(value -> value < 32 || value == 127)) {
            // ProcessBuilder's invalid-environment exception includes the value.
            throw new IllegalArgumentException("The native CLI channel proxy contains unsupported control characters");
        }
        URI uri;
        try {
            uri = URI.create(proxy);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("The native CLI channel proxy is invalid");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (uri.getHost() == null || uri.getQuery() != null || uri.getFragment() != null
                || !Set.of("http", "https", "socks", "socks5").contains(scheme)) {
            throw new IllegalArgumentException(
                    "The native CLI channel proxy must be an http, https or socks5 URL without query or fragment");
        }
        Map<String, String> environment = new LinkedHashMap<>(6);
        if (scheme.startsWith("socks")) {
            environment.put("ALL_PROXY", proxy);
            environment.put("all_proxy", proxy);
            return Map.copyOf(environment);
        }
        environment.put("HTTP_PROXY", proxy);
        environment.put("HTTPS_PROXY", proxy);
        environment.put("http_proxy", proxy);
        environment.put("https_proxy", proxy);
        return Map.copyOf(environment);
    }

    /**
     * Opens the selected provider's directory without persisting platform data.
     *
     * @param root authorized workspace
     * @param channel immutable channel snapshot
     * @param displayId snapshot of the configured Agent identity
     * @param businessId snapshot of the configured business session identity
     * @return private state directory
     * @throws IOException directory creation failure
     */
    final Path stateDirectory(Path root, Channel channel, String displayId, String businessId) throws IOException {
        try (var state = runtimeState.open(runtimeNamespace(root, channel, displayId, businessId))) {
            return state.directory();
        }
    }

    /**
     * Derives an opaque namespace without selecting a storage or retention policy.
     *
     * @param root authorized workspace
     * @param channel invocation channel
     * @param displayId Agent identity
     * @param businessId business session identity, or null
     * @return non-secret namespace
     * @throws IOException workspace identity could not be resolved
     */
    private String runtimeNamespace(Path root, Channel channel, String displayId, String businessId) throws IOException {
        // 账号登录型 CLI（如 Antigravity）没有渠道密钥：空串参与派生即可，
        // 不能把 null 交给 DigestUtils（否则 NPE）。
        String credentialIdentity = channel.key() == null ? "" : DigestUtils.sha256(channel.key());
        String identity = Json.toJson(List.of(provider, root.toRealPath().toString(), displayId,
                businessId == null ? java.util.UUID.randomUUID().toString() : businessId,
                channel.model(), channel.endpoint() == null ? "" : channel.endpoint(), credentialIdentity));
        return DigestUtils.sha256(identity);
    }

    /**
     * Validates one owned state path against symlink redirection.
     *
     * @param state private namespace
     * @param name fixed file/directory name
     * @return contained path
     */
    protected static Path owned(Path state, String name) {
        return PathContainment.requireUnaliased(state, state.resolve(name));
    }

    /** @return stable display identifier */
    private String agentId() {
        AgentDefinition current = definition;
        return current != null && current.getId() != null ? current.getId() : provider;
    }

    /**
     * Creates a native argv list with an executable first.
     *
     * @param executable native binary
     * @param arguments individual arguments
     * @return mutable argv for subclass additions
     */
    protected static List<String> arguments(Path executable, String... arguments) {
        List<String> result = new ArrayList<>(arguments.length + 16);
        result.add(executable.toString());
        result.addAll(List.of(arguments));
        return result;
    }

    /**
     * Explicit immutable channel snapshot. String rendering excludes credentials.
     *
     * @param model arbitrary model identifier
     * @param key secret API key, passed only via child environment
     * @param endpoint optional compatible protocol endpoint
     * @param system optional instructions
     * @param timeoutMillis finite execution timeout
     * @param headers extra channel headers, passed only via child environment
     * @param authHeader explicit authorization header name, or null for the native default
     * @param proxy optional static proxy URL projected into child environment variables
     */
    protected record Channel(String model, String key, String endpoint, String system, long timeoutMillis,
                             Map<String, String> headers, String authHeader, String proxy) {
        /** @return credential-free channel description */
        @Override
        public String toString() {
            return "Channel[model=" + model + ", timeoutMillis=" + timeoutMillis
                    + ", headers=" + headers.keySet() + "]";
        }
    }

    /**
     * Reports unsupported configuration before a process is started.
     *
     * @param feature configured capability
     * @return explicit configuration failure
     */
    protected UnsupportedOperationException unsupported(String feature) {
        return new UnsupportedOperationException(provider + " does not support " + feature
                + "; use a runtime advertising the corresponding Agent capability");
    }

    /** @param value desired mode @return this Agent */
    @Override
    public Agent mode(AgentMode value) {
        AgentMode next = value == null ? AgentMode.SINGLE : value;
        // PIPELINE / FAN_OUT 由适配层复用 AgentTaskOrchestrator 兑现（子 Agent 用各自的
        // ChatClient，不需要再起 CLI 进程）；AUTO / ROUTER / PLAN_AND_EXECUTE 不走共享
        // supports()（改它会劫持进程内引擎的原生 AUTO/ROUTER/PLAN 路径），由 CLI 本地
        // 编排兑现：主回合产出可解析的委派标记即代执行子 Agent，PLAN 则先规划再执行。
        if (next != AgentMode.SINGLE && next != AgentMode.AUTO
                && next != AgentMode.ROUTER && next != AgentMode.PLAN_AND_EXECUTE
                && !com.chua.common.support.ai.agent.AgentTaskOrchestrator.supports(next)) {
            throw unsupported("mode " + next);
        }
        if (next == AgentMode.PLAN_AND_EXECUTE) {
            // 与 opencode 同口径：进入规划执行模式即打开提示级规划开关。
            planEnabled = true;
        }
        this.mode = next;
        return this;
    }

    /** @param value channel client @return this Agent */
    @Override
    public Agent chatClient(ChatClient value) {
        client = value;
        return this;
    }

    /** @param agentId child identifier @param value child channel @return this Agent */
    @Override
    public Agent chatClient(String agentId, ChatClient value) {
        return bindSubAgentClient(agentId, value);
    }

    /** @param value explicit workspace @return this Agent */
    @Override
    public Agent workspace(String value) {
        workspace = value == null || value.isBlank() ? null : Path.of(value).toAbsolutePath().normalize();
        return this;
    }

    /** @param value business session identity @return this Agent */
    @Override
    public Agent sessionId(String value) {
        businessSession = value == null || value.isBlank() ? null : value;
        return this;
    }

    /** @param provider borrowed host state provider, or null for ephemeral state @return this Agent */
    @Override
    public Agent runtimeStateProvider(AgentRuntimeStateProvider provider) {
        if (active.get() != null) {
            throw new IllegalStateException("Cannot replace native runtime state during an active turn");
        }
        if (closed.get()) {
            throw new IllegalStateException("Native CLI Agent is closed");
        }
        runtimeState = provider == null ? ownedRuntimeState : provider;
        return this;
    }

    /**
     * 注入跨线程的调用方上下文构造器。
     *
     * <p>编排（PIPELINE / FAN_OUT）由进程内的 {@code AgentTaskOrchestrator} 执行，
     * 它通过 {@link #captureExecutionContext()} 取包装器来把子任务包进宿主上下文。
     * 与 agentscope / langchain4j / opencode-server 同口径：只保存构造器，
     * 真正的包装发生在执行侧。</p>
     *
     * @param capture 上下文构造器，不能为 null
     * @return 当前实例
     */
    @Override
    public Agent executionContext(
            java.util.function.Supplier<java.util.function.UnaryOperator<Runnable>> capture) {
        executionContext = java.util.Objects.requireNonNull(capture, "capture");
        return this;
    }

    /**
     * 取当前可用的上下文包装器。
     *
     * <p>宿主未注入时返回 identity：编排照常进行，只是不传播调用方上下文。</p>
     *
     * @return 任务包装器
     */
    @Override
    public java.util.function.UnaryOperator<Runnable> captureExecutionContext() {
        return executionContext.get();
    }

    /** @param value metadata and supported configuration @return this Agent */
    @Override
    public Agent definition(AgentDefinition value) {
        if (value != null) {
            // The boolean mcp flag is a defaulted metadata field; host MCP is only
            // enabled through tool(..)/skill(..), which now bridge through the
            // in-process MCP server. Managed McpManager/SkillManager still reject:
            // they own their own transport and cannot be re-hosted here.
            if (value.isPlanning() || !value.getAgents().isEmpty()
                    || value.getMcpManager() != null || value.getSkillManager() != null
                    || value.getMemoryConfig() != null || value.getPlanHook() != null || value.getDebugHook() != null) {
                throw unsupported("planning, children, managed MCP, skills, managed memory or hooks in AgentDefinition");
            }
            retryConfig(value.getRetryConfig());
            compressionConfig(value.getCompressionConfig());
            maxToolIterations(value.getMaxToolIterations());
            planMaxTask(value.getPlanMaxTask());
        }
        definition = value;
        return this;
    }

    /** @return current metadata */
    @Override
    public AgentDefinition getDefinition() {
        return definition;
    }

    /** @return configured system instructions */
    @Override
    public String getSystemPrompt() {
        String base = definition == null ? null : definition.getSystemPrompt();
        return appendPlanConstraints(base);
    }

    /**
     * 把规划/工具轮数约束追加到系统提示语（提示级，不硬裁剪）。
     *
     * @param base 原系统提示语，可为 {@code null}
     * @return 追加约束后的提示语；无约束时原样返回
     */
    private String appendPlanConstraints(String base) {
        StringBuilder extra = new StringBuilder();
        if (planEnabled && planMaxTask > 0) {
            extra.append("【规划约束】本轮计划最多拆分为 ").append(planMaxTask).append(" 个子任务。\n");
        }
        if (maxToolIterations > 0) {
            extra.append("【工具约束】本轮工具调用最多 ").append(maxToolIterations).append(" 轮。\n");
        }
        if (extra.isEmpty()) {
            return base;
        }
        String head = extra.toString();
        return base == null || base.isBlank() ? head.trim() : head + "\n" + base;
    }

    /** @param enabled requested shell access @return this Agent */
    @Override
    public Agent shellTool(boolean enabled) {
        if (enabled) {
            throw unsupported("shell execution; native tools are restricted to read-only access");
        }
        return this;
    }

    /** @param enabled MCP flag @return this Agent */
    @Override
    public Agent mcp(boolean enabled) {
        // MCP 桥已接通：启用表示允许把宿主 MCP/技能/工具经桥交给子进程，
        // 关闭时停止桥注册（已注册的本地工具仍在表里，下次启用即恢复）。
        this.mcpEnabled = enabled;
        return this;
    }

    /** @param value global MCP manager @return this Agent */
    @Override
    public Agent mcpManager(McpManager value) {
        this.hostMcpManager = value;
        return this;
    }

    /** @param id child ID @param value MCP manager @return this Agent */
    @Override
    public Agent mcpManager(String id, McpManager value) {
        // 桥是实例级端点，opencode/CLI 都无法按子 Agent 隔离；按全局处理并记录来源。
        if (value != null) {
            log.debug("[cli-agent] McpManager 绑定到 agent={}，桥按实例共享", id);
        }
        return mcpManager(value);
    }

    /** @param value global skills @return this Agent */
    @Override
    public Agent skillManager(SkillManager value) {
        this.hostSkillManager = value;
        return this;
    }

    /** @param id child ID @param value skills @return this Agent */
    @Override
    public Agent skillManager(String id, SkillManager value) {
        if (value != null) {
            log.debug("[cli-agent] SkillManager 绑定到 agent={}，桥按实例共享", id);
        }
        return skillManager(value);
    }

    /** @param name skill name @param description description @param handler callback @return this Agent */
    @Override
    public Agent skill(String name, String description, SkillHandler handler) {
        if (com.chua.common.support.utils.StringUtils.isBlank(name)) {
            throw new IllegalArgumentException("技能名称不能为空");
        }
        if (handler == null) {
            throw new IllegalArgumentException("技能 handler 不能为空（skill=" + name + "）");
        }
        // 技能 = 带 Schema 的工具；经同一座进程内 MCP 桥交给子进程，handler 在宿主执行。
        String toolName = name.trim();
        hostTools.put(toolName, AgentTool.builder()
                .name(toolName)
                .description(com.chua.common.support.utils.StringUtils.isBlank(description)
                        ? "技能: " + toolName : description)
                .parameters(java.util.Map.of("type", "object",
                        "properties", java.util.Map.of("args",
                                java.util.Map.of("type", "object", "description", "技能调用参数")),
                        "required", java.util.List.of()))
                .executor(args -> {
                    java.util.Map<String, Object> callArgs = new java.util.LinkedHashMap<>();
                    Object nested = args == null ? null : args.get("args");
                    if (nested instanceof java.util.Map<?, ?> map) {
                        map.forEach((k, v) -> callArgs.put(String.valueOf(k), v));
                    } else if (args != null) {
                        callArgs.putAll(args);
                    }
                    SkillResult result = handler.handle(callArgs);
                    if (result == null) {
                        return "";
                    }
                    return result.isSuccess() ? String.valueOf(result.getContent())
                            : "ERROR: " + result.getErrorMessage();
                })
                .build());
        return this;
    }

    /** @param tool host tool definition @return this Agent */
    @Override
    public Agent tool(AgentTool tool) {
        if (tool == null) {
            return this;
        }
        hostTools.put(tool.getName(), tool);
        return this;
    }

    /** @return host-registered tools, in registration order */
    @Override
    public List<AgentTool> tools() {
        return List.copyOf(hostTools.values());
    }

    /** @param value child definition @return this Agent */
    @Override
    public Agent subAgent(AgentDefinition value) {
        return subAgentRegistration(value);
    }

    /** @param value managed memory configuration @return this Agent */
    @Override
    public Agent memoryConfig(MemoryConfig value) {
        // 原生会话历史由 CLI 自管；宿主侧长期记忆是另一层（检索注入 + 轮次回写），
        // 在适配层兑现，不替换原生历史。
        this.hostMemoryConfig = value;
        return this;
    }

    /** @return 生效的记忆管理器；未启用时为 {@code null} */
    @Override
    public com.chua.common.support.ai.memory.MemoryManager getMemoryManager() {
        MemoryConfig config = hostMemoryConfig;
        if (config == null || !config.isEnabled()) {
            return null;
        }
        com.chua.common.support.ai.memory.MemoryManager current = hostMemory;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            current = hostMemory;
            if (current == null) {
                current = new com.chua.common.support.ai.memory.MemoryManager(config);
                hostMemory = current;
            }
        }
        return current;
    }

    /** @param enabled planning flag @return this Agent */
    @Override
    public Agent plan(boolean enabled) {
        // 提示级规划：planMaxTask 会写进系统提示语，与 agentscope / opencode 同口径。
        this.planEnabled = enabled;
        return this;
    }

    /** @param enabled initial planning mode @return this Agent */
    @Override
    public Agent startInPlanMode(boolean enabled) {
        return plan(enabled);
    }

    /** @param value planning task bound @return this Agent */
    @Override
    public Agent planMaxTask(int value) {
        // 提示级约束：执行时写进系统提示语，不硬裁剪模型自产的计划结构。
        this.planMaxTask = Math.max(value, 0);
        return this;
    }

    /** @param value host tool iteration bound @return this Agent */
    @Override
    public Agent maxToolIterations(int value) {
        // 原生工具循环由 CLI 自己控制；这里作为提示级约束写入系统提示语。
        this.maxToolIterations = Math.max(value, 0);
        return this;
    }

    /** @param value retry specification @return this Agent */
    @Override
    public Agent retryConfig(AgentRetryConfig value) {
        if (value != null) {
            this.maxRetries = value.getMaxRetries();
            if (value.getBackoffStrategy() != null) {
                this.retryStrategy = value.getBackoffStrategy();
            }
            if (value.getBaseDelayMillis() > 0) {
                this.retryBaseDelay = value.getBaseDelayMillis();
            }
            if (value.getMaxDelayMillis() > 0) {
                this.retryMaxDelay = value.getMaxDelayMillis();
            }
        }
        return this;
    }

    /** @param value retry count @return this Agent */
    @Override
    public Agent maxRetries(int value) {
        // -1 无限、0 不重试、N 重试 N 次；与其它实现同口径。
        this.maxRetries = value;
        return this;
    }

    /** @param value retry backoff @return this Agent */
    @Override
    public Agent retryBackoff(AgentRetryConfig.BackoffStrategy value) {
        if (value != null) {
            this.retryStrategy = value;
        }
        return this;
    }

    /** @param value retry delay @return this Agent */
    @Override
    public Agent retryBaseDelay(long value) {
        if (value > 0) {
            this.retryBaseDelay = value;
        }
        return this;
    }

    /** @param value host compression configuration @return this Agent */
    @Override
    public Agent compressionConfig(AgentCompressionConfig value) {
        // CLI 自管原生历史，宿主无法改写；启用压缩时改由本类重建对话上下文
        // （摘要 + 最近消息）并关闭原生会话续接，见 runTurn 的 compression 分支。
        this.hostCompression = value == null || !value.isEnabled() ? null : value;
        this.hostCompressionService = null;
        if (this.hostCompression == null) {
            this.hostTranscript.clear();
        }
        return this;
    }

    /** @return host compression configuration, or null when disabled */
    @Override
    public AgentCompressionConfig compressionConfig() {
        return hostCompression;
    }

    /** @param value host budget @return this Agent */
    @Override
    public Agent budget(AgentBudget value) {
        // 预算在适配层内部兑现（解析事件流时累计用量并熔断），不依赖子进程配合。
        this.hostBudget = value == null || value.isUnlimited() ? null : value;
        return this;
    }

    /** @return 生效的预算；未声明时为不限 */
    @Override
    public AgentBudget budget() {
        AgentBudget value = hostBudget;
        return value == null ? AgentBudget.unlimited() : value;
    }

    /** @param value host risk callback @return this Agent */
    @Override
    public Agent riskAdjudicator(AgentRiskAdjudicator value) {
        if (value != null && !supportedFeatures().contains("decision-risk")) {
            throw unsupported("host risk callbacks; this adapter has no native approval callback");
        }
        declaredRiskAdjudicator = value;
        return this;
    }

    /** @return 生效的风险裁决器：显式注入优先，否则按决策配置在进程内构造 */
    @Override
    public AgentRiskAdjudicator riskAdjudicator() {
        AgentRiskAdjudicator explicit = declaredRiskAdjudicator;
        if (explicit != null) {
            return explicit;
        }
        AgentDecisionConfig config = decisionConfig();
        if (!config.enabled() || !config.riskAssessment()) {
            return null;
        }
        return new DecisionsAgentRiskAdjudicator(decisionsClient, config.autoApproveHighRisk(),
                config.minimumConfidence());
    }

    /** @param value decision client @return this Agent */
    @Override
    public Agent decisionsClient(DecisionsClient value) {
        decisionsClient = value;
        return this;
    }

    /** @param value requested decision configuration @return this Agent */
    @Override
    public Agent decisionConfig(AgentDecisionConfig value) {
        decisionSettings = value;
        return this;
    }

    /** @return 生效的决策配置；未接管时为全部关闭 */
    @Override
    public AgentDecisionConfig decisionConfig() {
        AgentDecisionConfig config = decisionSettings;
        return config != null ? config : AgentDecisionConfig.disabled();
    }

    /**
     * 本轮要通过进程内 MCP 桥暴露给原生运行时的工具。
     *
     * <p>默认只提供通用决策工具；原生审批回调（{@code decision-risk}）由声明该能力位的
     * 子类追加。原生 CLI 无法回调本进程的 Java 对象，因此这些工具必须经
     * {@link AgentToolMcpServer} 暴露，不能像进程内运行时那样直接注册。</p>
     *
     * @param agentId Agent 标识
     * @param client  决策客户端，可为 null
     * @param config  生效的决策配置
     * @return 工具列表；空表示本轮不启动桥
     */
    protected List<AgentTool> decisionTools(String agentId, DecisionsClient client, AgentDecisionConfig config) {
        List<AgentTool> tools = new java.util.ArrayList<>();
        if (config != null && config.enabled() && config.decisionTool() && client != null) {
            tools.add(DecisionsAgentTool.create(client));
        }
        if (mcpEnabled) {
            // 宿主 MCP 管理器的工具并入同一座桥。
            McpManager mcp = hostMcpManager;
            if (mcp != null) {
                var descriptors = mcp.listAllTools();
                if (descriptors != null) {
                    for (var descriptor : descriptors) {
                        if (descriptor == null || descriptor.getName() == null
                                || descriptor.getName().isBlank()) {
                            continue;
                        }
                        String serverName = descriptor.getServerName();
                        String name = descriptor.getName();
                        addUnique(tools, AgentTool.builder()
                                .name(name)
                                .description(descriptor.getDescription())
                                .parameters(descriptor.getInputSchema())
                                .executor(args -> {
                                    var result = mcp.callTool(serverName,
                                            new com.chua.common.support.ai.mcp.McpToolCall(
                                                    name, args == null ? java.util.Map.of() : args));
                                    return result != null && result.isSuccess()
                                            ? String.valueOf(result.getContent())
                                            : "ERROR: " + (result == null ? "MCP 工具调用未返回结果"
                                                    : result.getErrorMessage());
                                })
                                .build());
                    }
                }
            }
            // 宿主技能管理器的技能并入同一座桥。
            SkillManager skills = hostSkillManager;
            if (skills != null) {
                var descriptors = skills.listAllToolDescriptors();
                if (descriptors != null) {
                    for (var descriptor : descriptors) {
                        if (descriptor == null) {
                            continue;
                        }
                        String name = String.valueOf(descriptor.get("name"));
                        if (name.isBlank() || "null".equals(name)) {
                            continue;
                        }
                        @SuppressWarnings("unchecked")
                        java.util.Map<String, Object> schema = descriptor.get("parameters")
                                instanceof java.util.Map<?, ?> raw ? (java.util.Map<String, Object>) raw : null;
                        addUnique(tools, AgentTool.builder()
                                .name(name)
                                .description(descriptor.get("description") == null ? null
                                        : String.valueOf(descriptor.get("description")))
                                .parameters(schema)
                                .executor(args -> {
                                    var result = skills.execute(name,
                                            args == null ? java.util.Map.of() : args);
                                    return result != null && result.isSuccess()
                                            ? String.valueOf(result.getContent())
                                            : "ERROR: " + (result == null ? "技能执行未返回结果"
                                                    : result.getErrorMessage());
                                })
                                .build());
                    }
                }
            }
            // 宿主显式注册的工具/技能一并并入同一座桥，执行仍在宿主进程内。
            for (AgentTool tool : hostTools.values()) {
                addUnique(tools, tool);
            }
        }
        return List.copyOf(tools);
    }

    /**
     * 按名去重后追加一个工具（先注册者优先）。
     *
     * @param tools 目标列表
     * @param tool  待追加工具
     */
    private static void addUnique(List<AgentTool> tools, AgentTool tool) {
        boolean duplicated = tools.stream()
                .anyMatch(existing -> existing.getName().equals(tool.getName()));
        if (!duplicated) {
            tools.add(tool);
        }
    }

    /**
     * 本轮已启动的 MCP 桥，供子类构造 argv / 原生配置。
     *
     * @return 已启动的服务端；本轮未启用决策能力时为 {@code null}
     */
    protected final AgentToolMcpServer decisionToolServer() {
        return decisionToolServer;
    }

    // ==================== 宿主侧长期记忆与预算 ====================

    /**
     * 是否启用宿主侧上下文压缩。
     *
     * @return true 表示由适配器自管压缩上下文
     */
    private boolean compressionEnabled() {
        AgentCompressionConfig config = hostCompression;
        return config != null && config.isEnabled();
    }

    /**
     * 用压缩后的对话上下文重建本轮输入。
     *
     * <p>原生 CLI 自管历史，宿主无法改写；启用压缩后改由适配器维护对话记录，
     * 每轮把「早期摘要 + 最近消息 + 本轮输入」作为完整提示发送，并关闭原生会话续接。</p>
     *
     * @param input     本轮用户输入（含已注入的长期记忆）
     * @param workspace 授权工作目录
     * @return 压缩后的完整提示
     */
    private String compressInput(String input, Path workspace) {
        AgentContextCompressionService service = compressionService(hostCompression, workspace);
        List<ChatMessage> compressed = service.compressContext(new ArrayList<>(hostTranscript));
        StringBuilder prompt = new StringBuilder();
        for (ChatMessage message : compressed) {
            if (message == null) {
                continue;
            }
            String content = message.getContent();
            if (content == null || content.isBlank()) {
                continue;
            }
            if ("system".equalsIgnoreCase(message.getRole())) {
                String text = content.startsWith(COMPRESSED_PREFIX)
                        ? content.substring(COMPRESSED_PREFIX.length()).trim() : content;
                prompt.append("【早期对话摘要】\n").append(text).append("\n\n");
            } else if ("assistant".equalsIgnoreCase(message.getRole())) {
                prompt.append("助手: ").append(content).append('\n');
            } else {
                prompt.append("用户: ").append(content).append('\n');
            }
        }
        prompt.append("\n【本轮】\n").append(input);
        // 以压缩后的列表作为下一轮基底（摘要 + 保留消息），控制上下文长期增长。
        synchronized (hostTranscript) {
            hostTranscript.clear();
            hostTranscript.addAll(compressed);
        }
        return prompt.toString();
    }

    /**
     * 记录本轮答复到压缩模式的对话记录。
     *
     * @param output 本轮答复
     */
    private void recordCompressedTurn(String output) {
        if (output == null || output.isBlank()) {
            return;
        }
        hostTranscript.add(ChatMessage.builder().role("assistant").content(output).build());
    }

    /**
     * 惰性创建压缩服务。
     *
     * @param config    压缩配置
     * @param workspace 授权工作目录
     * @return 压缩服务
     */
    private AgentContextCompressionService compressionService(AgentCompressionConfig config, Path workspace) {
        AgentContextCompressionService current = hostCompressionService;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (hostCompressionService == null) {
                hostCompressionService = new AgentContextCompressionService(config, null,
                        workspace == null ? null : workspace.toAbsolutePath().toString());
            }
            return hostCompressionService;
        }
    }

    /**
     * 把命中的长期记忆注入本轮输入。
     *
     * <p>原生会话历史由 CLI 自管，这里只把「相关长期记忆」作为前缀附加到本次输入上，
     * 不修改也不是替换原生历史；未启用记忆或未命中时原样返回。</p>
     *
     * @param input 原始输入
     * @return 实际发送的输入
     */
    private String injectMemory(String input) {
        com.chua.common.support.ai.memory.MemoryManager manager = getMemoryManager();
        if (manager == null || input == null || input.isBlank()) {
            return input;
        }
        try {
            var entries = manager.search(input, MEMORY_SEARCH_LIMIT);
            if (entries == null || entries.isEmpty()) {
                // 关键词检索只匹配字面重合；「刚才让你记住的暗号是什么」这类追问与
                // 原文没有共同词，按会话（或同一 Agent 的最近 raw 记忆）回退，
                // 保证跨轮回忆可用。
                if (businessSession != null && !businessSession.isBlank()) {
                    entries = manager.listBySession(businessSession);
                } else {
                    var candidates = manager.listByType("raw", MEMORY_SEARCH_LIMIT * 4);
                    if (candidates != null) {
                        entries = new java.util.ArrayList<>();
                        for (var candidate : candidates) {
                            if (candidate == null) {
                                continue;
                            }
                            String owner = candidate.getAgentId();
                            if (owner == null || owner.equals(agentId())) {
                                entries.add(candidate);
                            }
                        }
                    }
                }
                if (entries != null && entries.size() > MEMORY_SEARCH_LIMIT) {
                    entries = entries.subList(entries.size() - MEMORY_SEARCH_LIMIT, entries.size());
                }
            }
            if (entries == null || entries.isEmpty()) {
                return input;
            }
            StringBuilder sb = new StringBuilder("【相关长期记忆】\n");
            for (var entry : entries) {
                if (entry != null && entry.getContent() != null && !entry.getContent().isBlank()) {
                    sb.append("- ").append(entry.getContent()).append('\n');
                }
            }
            return sb.append('\n').append(input).toString();
        } catch (Exception e) {
            return input;
        }
    }

    /**
     * 轮次完成后回写长期记忆。
     *
     * @param input  本轮实际输入
     * @param output 本轮最终答复
     */
    private void autoSaveMemory(String input, String output) {
        com.chua.common.support.ai.memory.MemoryManager manager = getMemoryManager();
        if (manager == null || input == null || output == null || output.isBlank()) {
            return;
        }
        try {
            manager.saveFromConversation("用户: " + input + "\n助手: " + output, businessSession, agentId());
        } catch (Exception e) {
            log.debug("[cli-agent] 记忆回写失败: {}", e.getMessage());
        }
    }

    /**
     * 从原生事件中累积答复正文（用于长期记忆回写）。
     *
     * @param event 原生事件节点
     * @param sink  正文累积器
     */
    protected void collectAnswerText(JsonNode event, StringBuilder sink) {
        // 同 accumulateUsage：嵌套字段一律用 get(..)，path(..) 对普通键名恒为 MISSING。
        JsonNode delta = getNode(event, "delta");
        if (delta != null && delta.isObject()) {
            String value = stringValue(getNode(delta, "text"));
            if (!value.isEmpty()) {
                sink.append(value);
                return;
            }
        }
        JsonNode message = getNode(event, "message");
        JsonNode content = message == null ? null : getNode(message, "content");
        if (content != null && content.isArray()) {
            for (int index = 0; index < content.size(); index++) {
                String value = stringValue(getNode(content.get(index), "text"));
                if (!value.isEmpty()) {
                    sink.append(value);
                }
            }
        }
    }

    /**
     * 从原生事件中累计用量。
     *
     * @param event       原生事件节点
     * @param toolCalls   工具调用计数
     * @param totalTokens Token 总计数
     */
    protected void accumulateUsage(JsonNode event, java.util.concurrent.atomic.AtomicLong toolCalls,
                                   java.util.concurrent.atomic.AtomicLong totalTokens) {
        // 注意：JsonNode.path(..) 走的是 JSONPath 引擎，对普通键名（如 "usage"）会返回
        // MISSING；读取嵌套字段必须用 get(..)。这里统一用 get 并逐层判空。
        JsonNode usage = getNode(event, "usage");
        if (usage != null && usage.isObject()) {
            long in = longValue(getNode(usage, "input_tokens"));
            long out = longValue(getNode(usage, "output_tokens"));
            if (in > 0 || out > 0) {
                totalTokens.addAndGet(in + out);
            }
        }
        String type = stringValue(getNode(event, "type"));
        if (type.endsWith("tool_use") || type.endsWith("tool_call") || "tool_start".equals(type)) {
            toolCalls.incrementAndGet();
        }
        // Claude Code 把工具调用放在 assistant 消息的 content 块里（块类型 tool_use），
        // 事件类型本身是 "assistant"；只按事件类型统计会让 maxToolCalls 恒为 0、预算永不熔断。
        if ("assistant".equals(type)) {
            JsonNode message = getNode(event, "message");
            JsonNode content = message == null ? null : getNode(message, "content");
            if (content != null && content.isArray()) {
                for (int index = 0; index < content.size(); index++) {
                    if ("tool_use".equals(stringValue(getNode(content.get(index), "type")))) {
                        toolCalls.incrementAndGet();
                    }
                }
            }
        }
    }

    /**
     * 取子节点；不存在或为 null 时返回 {@code null}。
     *
     * @param node 父节点，可为 null
     * @param key  键名
     * @return 子节点或 null
     */
    private static JsonNode getNode(JsonNode node, String key) {
        if (node == null) {
            return null;
        }
        JsonNode child = node.get(key);
        return child == null || child.isNull() || child.isMissingValue() ? null : child;
    }

    /**
     * 读长整型值；非数字或缺失时返回 0。
     *
     * @param node 节点，可为 null
     * @return 长整型值
     */
    private static long longValue(JsonNode node) {
        if (node == null) {
            return 0L;
        }
        try {
            return node.toLongValue();
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    /**
     * 读字符串值；缺失时返回空串。
     *
     * @param node 节点，可为 null
     * @return 字符串值
     */
    private static String stringValue(JsonNode node) {
        if (node == null) {
            return "";
        }
        try {
            return node.toStringValue();
        } catch (RuntimeException e) {
            return "";
        }
    }

    /**
     * 判断本轮是否已越过预算；越界时返回原因，否则返回 {@code null}。
     *
     * @param budget      生效预算
     * @param startedAt   本轮开始时刻（毫秒）
     * @param toolCalls   已发生的工具调用数
     * @param totalTokens 已累计 Token
     * @return 越界原因；未越界为 {@code null}
     */
    private static String budgetExceeded(AgentBudget budget, long startedAt, long toolCalls, long totalTokens) {
        if (budget.maxToolCalls() > 0 && toolCalls > budget.maxToolCalls()) {
            return "本轮工具调用已达预算上限（" + budget.maxToolCalls() + "）";
        }
        if (budget.maxTotalTokens() > 0 && totalTokens > budget.maxTotalTokens()) {
            return "本轮 Token 用量已达预算上限（" + budget.maxTotalTokens() + "）";
        }
        if (budget.maxTimeMillis() > 0 && System.currentTimeMillis() - startedAt > budget.maxTimeMillis()) {
            return "本轮耗时已达预算上限（" + budget.maxTimeMillis() + "ms）";
        }
        return null;
    }

    /**
     * 启动本轮进程内 MCP 桥。
     *
     * <p>只有 {@link #execute} 在回合开始时调用；包内可见，便于适配器与探针在不启动
     * 真实进程的前提下验证桥与原生配置的一致性。</p>
     *
     * @param agentId Agent 标识
     */
    void openDecisionToolServer(String agentId) {
        AgentDecisionConfig config = decisionConfig();
        // 只有本地工具、没有决策能力时同样需要启动桥；两处都没有则保持不启动。
        List<AgentTool> tools = decisionTools(agentId, decisionsClient, config);
        if (tools.isEmpty()) {
            return;
        }
        AgentToolMcpServer server = new AgentToolMcpServer(AgentDecisionMcp.SERVER_NAME, tools);
        server.start();
        decisionToolServer = server;
    }

    /** 关闭并清空本轮 MCP 桥。 */
    void closeDecisionToolServer() {
        AgentToolMcpServer server = decisionToolServer;
        decisionToolServer = null;
        if (server != null) {
            server.close();
        }
    }

    /**
     * 按 {@link #maxRetries} / {@link #retryStrategy} / {@link #retryBaseDelay} 重跑整轮。
     *
     * <p>只重试「整轮没有任何进展」的失败：一旦已经向调用方发出过正文增量，说明子进程
     * 可能已经在工作目录里产生了副作用，重放会重复执行，因此那次失败直接抛出。这与
     * opencode 适配层的口径一致。</p>
     *
     * @param input    用户输入
     * @param receiver 事件消费者
     */
    private void executeWithRetry(String input, Consumer<AgentStreamEvent> receiver) {
        int attempts = maxRetries < 0 ? Integer.MAX_VALUE : Math.max(maxRetries, 0);
        java.util.concurrent.atomic.AtomicBoolean progressed =
                new java.util.concurrent.atomic.AtomicBoolean();
        RuntimeException last = null;
        for (int attempt = 0; attempt <= attempts; attempt++) {
            if (attempt > 0) {
                long delay = retryDelayMillis(attempt - 1);
                if (delay > 0) {
                    try {
                        Thread.sleep(delay);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new CancellationException("Native CLI retry interrupted");
                    }
                }
            }
            progressed.set(false);
            try {
                // 每次重试都用全新的进程句柄，避免复用已关闭的会话。
                execute(input, new CliAgentProcess(), event -> {
                    if (event.getType() != null && event.getType() != AgentStreamEvent.Type.ERROR) {
                        progressed.set(true);
                    }
                    receiver.accept(event);
                });
                return;
            } catch (RuntimeException e) {
                last = e;
                if (progressed.get() || maxRetries == 0 || attempt >= attempts) {
                    throw e;
                }
            }
        }
        throw last == null ? new IllegalStateException("Native CLI invocation failed") : last;
    }

    /**
     * 按退避策略计算第 N 次重试前的等待时长，并受上限封顶。
     *
     * @param attempt 已重试次数（从 0 开始）
     * @return 等待毫秒数
     */
    private long retryDelayMillis(int attempt) {
        long delay = switch (retryStrategy) {
            case FIXED -> retryBaseDelay;
            case LINEAR -> retryBaseDelay * (attempt + 1L);
            default -> retryBaseDelay * (1L << Math.min(attempt, 20));
        };
        return Math.max(0L, Math.min(delay, retryMaxDelay));
    }

    /**
     * 登记子 Agent 定义（供 PIPELINE / FAN_OUT 编排）。
     *
     * <p>CLI 只用子定义的 instruction 与已绑定的 ChatClient 做编排，不会为子 Agent
     * 单独起 CLI 进程；与 opencode 的实现口径一致。</p>
     *
     * @param value 子定义
     * @return 当前实例
     */
    private Agent subAgentRegistration(AgentDefinition value) {
        if (value == null) {
            return this;
        }
        subAgents.add(value);
        if (value.getChatClient() != null && value.getId() != null && !value.getId().isBlank()) {
            agentChatClients.put(value.getId(), value.getChatClient());
        }
        return this;
    }

    /** @return 已登记的子 Agent 定义 */
    @Override
    public List<AgentDefinition> getSubAgents() {
        return List.copyOf(subAgents);
    }

    /**
     * 绑定子 Agent 的 ChatClient。
     *
     * @param agentId 子定义 id
     * @param value   对话客户端
     * @return 当前实例
     */
    private Agent bindSubAgentClient(String agentId, ChatClient value) {
        if (agentId != null && !agentId.isBlank() && value != null) {
            agentChatClients.put(agentId, value);
        }
        return this;
    }

    /** @param value host tool policy @return this Agent */
    @Override
    public Agent toolSafetyPolicy(AgentToolSafetyPolicy value) {
        if (value != null) {
            throw unsupported("host tool safety callbacks");
        }
        return this;
    }

    /** @param value host content guard @return this Agent */
    @Override
    public Agent contentGuard(AgentContentGuard value) {
        if (value != null) {
            throw unsupported("host content guard callbacks");
        }
        return this;
    }

    /** @param value plan confirmation hook @return this Agent */
    @Override
    public Agent planConfirmation(AgentPlanConfirmation value) {
        if (value != null) {
            throw unsupported("host plan confirmation");
        }
        return this;
    }

    /** @param value debug hook @return this Agent */
    @Override
    public Agent debugHook(AgentDebugHook value) {
        if (value != null) {
            throw unsupported("host debug hooks");
        }
        return this;
    }

    /** @param value plan hook @return this Agent */
    @Override
    public Agent planHook(AgentPlanHook value) {
        if (value != null) {
            throw unsupported("host plan hooks");
        }
        return this;
    }

    /** @param value evaluation hook @return this Agent */
    @Override
    public Agent evalHook(AgentEvalHook value) {
        if (value != null) {
            throw unsupported("host evaluation hooks");
        }
        return this;
    }

    /** @param value host orchestrator @return this Agent */
    @Override
    public Agent orchestrator(AgentOrchestrator value) {
        if (value != null) {
            throw unsupported("host orchestration");
        }
        return this;
    }

    /** @param value loop guard @return this Agent */
    @Override
    public Agent loopGuard(AgentLoopGuard value) {
        guard = value == null ? new AgentLoopGuard() : value;
        return this;
    }

    /** @return current cooperative loop guard */
    @Override
    public AgentLoopGuard loopGuard() {
        return guard;
    }

    /** @param value external cancellation token @return this Agent */
    @Override
    public Agent cancellationToken(AgentCancellationToken value) {
        cancellation = value == null ? AgentCancellationToken.none() : value;
        return this;
    }

    /** @return external cancellation token */
    @Override
    public AgentCancellationToken cancellationToken() {
        return cancellation;
    }

    /** @return this Agent after requesting interruption */
    @Override
    public Agent interrupt() {
        guard.interrupt();
        CliAgentProcess running = active.get();
        if (running != null) {
            running.cancel();
        }
        return this;
    }

    /** Permanently closes the adapter and releases its current native process. */
    @Override
    public void close() {
        closed.set(true);
        interrupt();
        if (active.get() == null) {
            closeOwnedRuntimeState();
        }
    }

    /** Releases only the provider owned by this Agent, after its native process stops. */
    private void closeOwnedRuntimeState() {
        try {
            ownedRuntimeState.close();
        } catch (IOException failure) {
            throw new IllegalStateException("Native temporary state could not be removed");
        }
    }
}
