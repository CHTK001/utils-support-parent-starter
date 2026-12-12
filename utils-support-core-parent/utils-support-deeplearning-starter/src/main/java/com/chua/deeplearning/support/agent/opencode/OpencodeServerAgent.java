package com.chua.deeplearning.support.agent.opencode;

import com.chua.common.support.ai.AiUsage;
import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentCompressionConfig;
import com.chua.common.support.ai.agent.AgentDebugHook;
import com.chua.common.support.ai.agent.AgentDecisionConfig;
import com.chua.common.support.ai.agent.AgentDefinition;
import com.chua.common.support.ai.agent.AgentLoopGuard;
import com.chua.common.support.ai.agent.AgentMode;
import com.chua.common.support.ai.agent.AgentPlanHook;
import com.chua.common.support.ai.agent.AgentHookEvent;
import com.chua.common.support.ai.agent.AgentQuestion;
import com.chua.common.support.ai.agent.AgentQuestionAnswer;
import com.chua.common.support.ai.agent.AgentResponse;
import com.chua.common.support.ai.agent.AgentRiskAdjudicator;
import com.chua.common.support.ai.agent.AgentRiskDecision;
import com.chua.common.support.ai.agent.AgentRiskRequest;
import com.chua.common.support.ai.agent.DecisionsAgentRiskAdjudicator;
import com.chua.common.support.ai.agent.DecisionsAgentTool;
import com.chua.common.support.ai.agent.AgentRetryConfig;
import com.chua.common.support.ai.agent.AgentRuntimeStateProvider;
import com.chua.common.support.ai.agent.EphemeralAgentRuntimeStateProvider;
import com.chua.common.support.ai.agent.AgentStreamEvent;
import com.chua.common.support.ai.agent.AgentBudget;
import com.chua.common.support.ai.agent.AgentBudgetTracker;
import com.chua.common.support.ai.agent.AgentCancellationToken;
import com.chua.common.support.ai.agent.AgentContentGuard;
import com.chua.common.support.ai.agent.AgentContentKind;
import com.chua.common.support.ai.agent.AgentContentVerdict;
import com.chua.common.support.ai.agent.AgentEvalContext;
import com.chua.common.support.ai.agent.AgentEvalHook;
import com.chua.common.support.ai.agent.AgentEvalRecord;
import com.chua.common.support.ai.agent.AgentOrchestrator;
import com.chua.common.support.ai.agent.AgentTrace;
import com.chua.common.support.ai.agent.AgentTool;
import com.chua.common.support.ai.agent.SimpleAgentBudgetTracker;
import com.chua.common.support.ai.agent.SimpleAgentOrchestrator;
import com.chua.common.support.ai.agent.goal.AgentGoalSupport;
import com.chua.common.support.ai.agent.goal.GoalLoop;
import com.chua.common.support.ai.agent.goal.GoalStatus;
import com.chua.common.support.ai.agent.goal.GoalTracker;
import com.chua.common.support.ai.agent.goal.SessionGoal;
import com.chua.common.support.ai.agent.ConfirmationDecision;
import com.chua.common.support.ai.agent.ConfirmationItem;
import com.chua.common.support.ai.agent.ToolRiskPolicy;
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import com.chua.common.support.ai.chat.DecisionsClient;
import com.chua.common.support.ai.mcp.AgentToolMcpServer;
import com.chua.common.support.ai.mcp.McpManager;
import com.chua.common.support.ai.mcp.McpToolCall;
import com.chua.common.support.ai.mcp.McpToolDescriptor;
import com.chua.common.support.ai.mcp.McpToolResult;
import com.chua.common.support.ai.memory.MemoryConfig;
import com.chua.common.support.ai.memory.MemoryEntry;
import com.chua.common.support.ai.memory.MemoryManager;
import com.chua.common.support.ai.skill.SkillHandler;
import com.chua.common.support.ai.skill.SkillManager;
import com.chua.common.support.ai.skill.SkillResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.chua.deeplearning.support.agent.AgentDecisionMcp;
import com.chua.deeplearning.support.engine.CliModelRunner;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.CollectionUtils;
import com.chua.common.support.utils.DigestUtils;
import com.chua.common.support.utils.PathContainment;

/**
 * 基于单个 {@code opencode serve} + HTTP/SSE 的 Agent 实现。
 *
 * <p>与已移除的旧实现（每次运行拉起一次 {@code opencode run} 子进程）相比，
 * 本实现把 opencode 当作<b>常驻 agent 运行时</b>使用：JVM 内只托管一个 server 进程，
 * 每轮对话对应 server 上的一个会话，正文/思考/工具/权限事件通过 SSE 持久事件流实时取回。
 * 这样做保留了 opencode 的全部 agent 能力（多步工具循环、子 agent、LSP、MCP、技能），
 * 同时做到跨请求续话与人工审批回放。</p>
 *
 * <h3>会话映射</h3>
 * <p>opencode 会话 ID 由业务会话 ID + 工作目录确定性派生（{@code ses_} + SHA-256 前 128 位）：
 * 同一个业务会话在同一目录下始终命中同一个 opencode 会话，多轮上下文自然延续；
 * 目录变化则视为新会话，避免把 A 目录的上下文带到 B 目录。</p>
 *
 * <h3>每轮执行</h3>
 * <ol>
 *   <li>按 server 实际版本选择契约（{@link OpencodeApiProfile}，探测 {@code GET /api/info}，
 *       1.19.x 回退 {@code /global/health}）：1.x 用会话级事件流
 *       {@code GET /api/session/{id}/event?after=<seq>}，并并行订阅全局
 *       {@code GET /api/event} 承接非 durable 事件（1.18.x 的
 *       {@code permission.v2.asked} 只发布在全局流上）；2.x 只用全局
 *       {@code GET /api/event} 并按 {@code data.sessionID} 过滤本会话</li>
 *   <li>建立/复用会话（{@code POST /api/session}，携带 {@code location.directory}）</li>
 *   <li>按用户配置切换模型（{@code POST /api/session/{id}/model}）与 agent
 *       （{@code POST /api/session/{id}/agent}）</li>
 *   <li>订阅事件流后再发消息：1.19.x 的请求体是 {@code {"prompt":{"text":..}}}，
 *       2.x 是 {@code {"text":..}}（发错会被 {@code additionalProperties:false} 直接 400）</li>
 *   <li>把事件翻译为 {@link AgentStreamEvent}：正文/思考增量、工具开始/结果、
 *       审批请求、提问/表单、错误、完成；事件名统一归一化
 *       （{@code session.next.*} → {@code session.*}，{@code permission.v2.asked} →
 *       {@code permission.asked}，{@code question.v2.asked} → {@code question.asked}）</li>
 * </ol>
 *
 * <p>两版的终态判定也不同：1.19.x 没有会话级终态，只能靠 {@code session.step.ended}
 * 的 {@code finish != tool-calls}；2.x 以 {@code session.execution.succeeded/failed/
 * interrupted} 为准，并在断线重连后读一次 {@code GET /api/session/{id}} 按
 * {@code outcome} 与 {@code time.busy/idle} 补判，避免漏掉断线窗口里的终态事件。</p>
 *
 * <h3>人工审批</h3>
 * <p>{@code permission.asked}（1.18.x/1.19.x 线上事件名为 {@code permission.v2.asked}，
 * 经 {@code canonicalType} 归一化；1.18.x 该事件只发布在全局流上）映射为
 * {@code CONFIRMATION_REQUEST}（{@code replyId} 为权限请求 ID），本轮 Flux 正常结束；
 * {@link #resumeStream} 通过 {@code POST /api/session/{id}/permission/{requestID}/reply}
 * 回传决策：1.19.x 用 {@code {"reply":"once|reject"}}，2.x 用
 * {@code {"decision":"once|always|reject"}}，随后从当前游标继续订阅。</p>
 *
 * <h3>结构化提问</h3>
 * <p>2.x 把提问改成表单：{@code form.created} 的每个字段映射为一个
 * {@link com.chua.common.support.ai.agent.AgentQuestion}，答案经
 * {@code POST /api/session/{id}/form/{formID}/reply} 的 {@code {"answer":{key:value}}}
 * 回传，并按字段类型还原成布尔/数字/数组。1.19.x 仍走 {@code question.asked} 与
 * {@code {"answers":[[...]]}}。</p>
 *
 * <h3>安全约束（fail-closed）</h3>
 * <ul>
 *   <li>{@code shellTool(false)}：shell 类权限请求（{@code bash}/{@code shell}）直接回
 *       {@code reject}，不透传给前端，也不允许“用户点批准”把它放行</li>
 *   <li>工作目录一律由服务端设置（{@code workspace(..)}），本实现不接受前端传入路径</li>
 *   <li>中断：{@link #interrupt()} 调用 {@code POST /api/session/{id}/interrupt} 终止当前轮</li>
 * </ul>
 *
 * <h3>能力映射</h3>
 * <p>工具循环、技能与子 agent 由 opencode 自管；宿主的<b>长期记忆与重试</b>则不写进
 * opencode.json，而是由本层在外围兑现（轮前检索注入、轮后回写；仅整轮无进展时重试）。
 * 其余能力在 {@link #ensureSession()} 前把上层配置翻译成 opencode 自己的项目配置：
 * {@code opencode.json}（agent / permission / mcp / compaction / skills）与
 * {@code AGENTS.md}。生成逻辑见 {@link OpencodeProjectConfig}。</p>
 *
 * <p>确实无法跨进程桥接的 Java 回调（{@code McpManager}/{@code SkillManager}/
 * {@code SkillHandler}/{@code MemoryConfig}/{@code AgentPlanHook}/{@code AgentDebugHook}）
 * 一律抛 {@link UnsupportedOperationException} 并给出替代做法，不做静默降级。</p>
 *
 * @author CH
 * @since 4.0.0.50
 */
@Slf4j
public class OpencodeServerAgent implements Agent {

    /**
     * 会话路径前缀
     */
    private static final String SESSION_PATH = "/api/session";

    /**
     * 2.x 全局事件流路径（1.19.x 的会话级流是 {@code /api/session/{id}/event}）
     */
    private static final String GLOBAL_EVENT_PATH = "/api/event";

    /**
     * 1.19.x 事件名前缀：2.x 去掉了这一段，解析前统一归一化
     */
    private static final String LEGACY_EVENT_PREFIX = "session.next.";

    /**
     * 归一化后的事件名前缀
     */
    private static final String EVENT_PREFIX = "session.";

    /**
     * 事件名称：正文增量
     */
    private static final String EVENT_TEXT_DELTA = "session.text.delta";

    /**
     * 事件名称：正文开始
     */
    private static final String EVENT_TEXT_STARTED = "session.text.started";

    /**
     * 事件名称：正文结束（{@code data.text} 携带完整正文）
     */
    private static final String EVENT_TEXT_ENDED = "session.text.ended";

    /**
     * 事件名称：思考增量
     */
    private static final String EVENT_REASONING_DELTA = "session.reasoning.delta";

    /**
     * 事件名称：思考结束（{@code data.text} 携带完整思考）
     */
    private static final String EVENT_REASONING_ENDED = "session.reasoning.ended";

    /**
     * 事件名称：工具入参开始（{@code data.id}/{@code data.name}）
     */
    private static final String EVENT_TOOL_INPUT_STARTED = "session.tool.input.started";

    /**
     * 事件名称：工具入参结束（{@code data.text} 为入参 JSON 原文）
     */
    private static final String EVENT_TOOL_INPUT_ENDED = "session.tool.input.ended";

    /**
     * 事件名称：工具调用开始
     */
    private static final String EVENT_TOOL_CALLED = "session.tool.called";

    /**
     * 事件名称：工具调用成功
     */
    private static final String EVENT_TOOL_SUCCESS = "session.tool.success";

    /**
     * 事件名称：工具调用失败
     */
    private static final String EVENT_TOOL_FAILED = "session.tool.failed";

    /**
     * 事件名称：shell 开始
     */
    private static final String EVENT_SHELL_STARTED = "session.shell.started";

    /**
     * 事件名称：shell 结束
     */
    private static final String EVENT_SHELL_ENDED = "session.shell.ended";

    /**
     * 事件名称：单步开始
     */
    private static final String EVENT_STEP_STARTED = "session.step.started";

    /**
     * 事件名称：单步结束（含 token 与费用）
     */
    private static final String EVENT_STEP_ENDED = "session.step.ended";

    /**
     * 事件名称：单步失败
     */
    private static final String EVENT_STEP_FAILED = "session.step.failed";

    /**
     * 事件名称：一轮执行开始
     */
    private static final String EVENT_EXECUTION_STARTED = "session.execution.started";

    /**
     * 事件名称：一轮执行成功（2.x 的权威终态）
     */
    private static final String EVENT_EXECUTION_SUCCEEDED = "session.execution.succeeded";

    /**
     * 事件名称：一轮执行失败
     */
    private static final String EVENT_EXECUTION_FAILED = "session.execution.failed";

    /**
     * 事件名称：一轮执行被中断
     */
    private static final String EVENT_EXECUTION_INTERRUPTED = "session.execution.interrupted";

    /**
     * 事件名称：会话用量更新（{@code cost}/{@code tokens} 为会话累计值）
     */
    private static final String EVENT_USAGE_UPDATED = "session.usage.updated";

    /**
     * 事件名称：重试已排期
     */
    private static final String EVENT_RETRY_SCHEDULED = "session.retry.scheduled";

    /**
     * 事件名称：会话错误（1.19.x）
     */
    private static final String EVENT_SESSION_ERROR = "session.error";

    /**
     * 事件名称：会话空闲（一轮结束）
     */
    private static final String EVENT_SESSION_IDLE = "session.idle";

    /**
     * 事件名称：权限询问
     */
    private static final String EVENT_PERMISSION_ASKED = "permission.asked";

    /**
     * 1.19.x 权限询问的旧事件名
     */
    private static final String LEGACY_EVENT_PERMISSION_ASKED = "permission.v2.asked";

    /**
     * 事件名称：结构化提问（1.19.x）
     */
    private static final String EVENT_QUESTION_ASKED = "question.asked";

    /**
     * 1.19.x 结构化提问的旧事件名
     */
    private static final String LEGACY_EVENT_QUESTION_ASKED = "question.v2.asked";

    /**
     * 事件名称：表单创建（2.x，替代 question）
     */
    private static final String EVENT_FORM_CREATED = "form.created";

    /**
     * 事件名称：表单已取消
     */
    private static final String EVENT_FORM_CANCELLED = "form.cancelled";

    /**
     * 权限应答：单次允许
     */
    private static final String PERMISSION_ONCE = "once";

    /**
     * 权限应答：永久允许
     */
    private static final String PERMISSION_ALWAYS = "always";

    /**
     * 权限应答：拒绝
     */
    private static final String PERMISSION_REJECT = "reject";

    /**
     * 2.x 权限回传字段名
     */
    private static final String FIELD_DECISION = "decision";

    /**
     * 1.19.x 权限回传字段名
     */
    private static final String FIELD_REPLY = "reply";

    /**
     * 单步结束原因：仍需继续执行工具（本轮未结束）
     */
    private static final String FINISH_TOOL_CALLS = "tool-calls";

    /**
     * 会话终态：成功
     */
    private static final String OUTCOME_SUCCEEDED = "succeeded";

    /**
     * 会话终态：失败
     */
    private static final String OUTCOME_FAILED = "failed";

    /**
     * 会话终态：被中断
     */
    private static final String OUTCOME_INTERRUPTED = "interrupted";

    /**
     * 派生 opencode 会话 ID 前缀（满足 OpenAPI 的 {@code ^ses} 约束）
     */
    private static final String SESSION_ID_PREFIX = "ses_";

    /**
     * Session ID 摘要截取字节数（16 字节 = 32 位十六进制）
     */
    private static final int SESSION_HASH_BYTES = 16;

    /**
     * 默认 agent 标识（用于事件归属）
     */
    private static final String DEFAULT_AGENT_ID = "opencode";

    /**
     * Plan 模式对应的 opencode 内置 agent 名
     */
    private static final String PLAN_AGENT_NAME = "plan";

    /**
     * 本层生成主 agent 时使用的默认名称
     */
    private static final String DEFAULT_MANAGED_AGENT = "chua";

    /**
     * 本地工具桥的 MCP 服务名（与决策桥 {@code chua_decision} 区分）
     */
    private static final String LOCAL_TOOL_SERVER_NAME = "chua_local_tools";

    /**
     * 单轮默认超时秒数
     */
    private static final long DEFAULT_TURN_TIMEOUT_SECONDS = 1800L;

    /**
     * 系统属性：单轮超时秒数
     */
    private static final String PROP_TURN_TIMEOUT = "opencode.agent.timeout-seconds";

    /**
     * 陈旧事件时间戳门禁的宽限毫秒。
     *
     * <p>仅用于拦截「无 {@code durable.seq} 可判」的重放事件；opencode 与本服务同机部署，
     * 时钟偏差可忽略，取小值以免放过上一轮刚结束的尾部事件。</p>
     */
    private static final long STALE_EVENT_SLACK_MILLIS = 5000L;

    /**
     * 拉取历史事件的单次最大翻页数（服务端默认每页 50 条），纯防失控上限
     */
    private static final int MAX_HISTORY_PAGES = 2000;

    /**
     * 临时产物删除的重试次数。
     *
     * <p>Windows 上被强制终止的子进程仍会短暂持有 {@code opencode.db-shm} 句柄，
     * 立即递归删除会得到 {@code AccessDeniedException}；这属于清理竞态，不是业务失败。</p>
     */
    private static final int ARTIFACT_DELETE_ATTEMPTS = 6;

    /**
     * 临时产物删除的重试间隔毫秒
     */
    private static final long ARTIFACT_DELETE_RETRY_MILLIS = 200L;

    /**
     * 跨实例共享的事件游标：opencode 会话 ID -> 已消费的最大 durable.seq
     */
    private static final Map<String, Long> SESSION_CURSORS = new ConcurrentHashMap<>();

    /**
     * server 进程管理器
     */
    private OpencodeServerProcess server;

    /**
     * 宿主进程内注册的工具（与 langchain4j / agentscope 的 {@code localTools} 同义）。
     *
     * <p>opencode 无法直接回调本进程 Java 对象，因此这些工具统一经
     * {@link AgentToolMcpServer} 桥接：首次需要时在宿主 JVM 内起一个仅监听回环的 MCP 服务端，
     * 子进程按 MCP 协议连回来调用，执行仍在宿主进程内完成。</p>
     */
    private final Map<String, AgentTool> localTools = new LinkedHashMap<>();

    /**
     * 已接入的进程内 MCP 管理器（可选）。其工具会与 {@link #localTools} 一起并入桥服务端。
     */
    private volatile McpManager mcpManager;

    /**
     * 已接入的进程内技能管理器（可选）。技能会以工具形式并入桥服务端。
     */
    private volatile SkillManager skillManager;

    /**
     * 绑定本地工具的 MCP 桥；首次需要时创建，Agent 关闭时释放。
     */
    private volatile AgentToolMcpServer localToolServer;

    /**
     * 本地工具集变化标记：工具/MCP/技能增删后需重建桥（MCP 工具表在构造时固定）。
     */
    private volatile boolean localToolBridgeDirty;

    /** Configuration input stays instance-local until a matching native resource is borrowed. */
    private final Map<String, String> providerCredentials = new LinkedHashMap<>();

    /** Default native files are owned temporary artifacts, never a shared cache home. */
    private final EphemeralAgentRuntimeStateProvider ownedRuntimeState = new EphemeralAgentRuntimeStateProvider();

    /** Host providers and retained files are borrowed by this Agent. */
    private volatile AgentRuntimeStateProvider runtimeStateProvider = ownedRuntimeState;

    /** State and exclusive native-resource leases have separate host-owned retention policies. */
    private AgentRuntimeStateProvider.State runtimeStateLease;
    private AgentRuntimeStateProvider.Resource<NativeRuntime> runtimeResource;
    private NativeRuntime nativeRuntime;
    private String runtimeConfigurationKey;

    /** Prevents sessionless calls from selecting another instance's native history. */
    private final String ephemeralSession = java.util.UUID.randomUUID().toString();

    /**
     * 业务会话 ID（由上层会话编排传入，用于派生 opencode 会话）
     */
    private volatile String sessionId;

    /**
     * 工作目录绝对路径（由服务端推导，不接受前端直接传入）
     */
    private volatile String workspace;

    /**
     * opencode agent 名称（如 build / plan）
     */
    private volatile String agentName;

    /**
     * 模型标识，形如 {@code provider/model}
     */
    private volatile String model;

    /**
     * 主 ChatClient（仅用于从上层配置派生 provider/model）
     */
    private volatile ChatClient chatClient;

    /**
     * 是否允许 shell；null 表示上层未声明，沿用 opencode 默认（可能询问）
     */
    private volatile Boolean shellEnabled;

    /**
     * 决策客户端（会话配置的决策模型）；未配置决策模型时为 {@code null}
     */
    private volatile DecisionsClient decisionsClient;

    /** 显式决策配置；null 保留仅设置决策客户端时的兼容行为。 */
    private volatile AgentDecisionConfig decisionConfig;

    /**
     * 进程内决策工具 MCP 桥；opencode 是独立进程，只能经 MCP 调用本进程的决策工具。
     * 首次生成项目配置时启动，Agent 关闭时释放。
     */
    private volatile AgentToolMcpServer decisionToolServer;

    /**
     * 上层审批规则；决策模型只能在这些规则允许后进一步裁决。
     */
    private volatile AgentRiskAdjudicator riskAdjudicator;

    /**
     * 内容护栏；null 时回落默认启发式护栏（{@link #contentGuard(AgentContentGuard)} 传 noop 显式关闭）
     */
    private volatile AgentContentGuard contentGuard;

    /**
     * 是否请求启用 Plan 能力
     */
    private volatile boolean planEnabled;

    /**
     * 是否首轮即进入 Plan 模式
     */
    private volatile boolean planMode;

    /**
     * 工具调用最大轮数；≤0 表示不限制
     */
    private volatile int maxToolIterations;

    /**
     * 会话护栏（死循环判定 + 中断信号）
     */
    private volatile AgentLoopGuard loopGuard = new AgentLoopGuard();

    /**
     * 执行模式（opencode 自管编排，非 SINGLE 仅记录）
     */
    private volatile AgentMode mode = AgentMode.SINGLE;

    /**
     * 主 Agent 定义
     */
    private volatile AgentDefinition definition;

    /**
     * 上下文压缩配置（映射到 opencode compaction.auto）
     */
    private volatile AgentCompressionConfig compressionConfig;

    /** 记忆检索条数上限 */
    private static final int MEMORY_SEARCH_LIMIT = 5;

    /**
     * 宿主侧长期记忆配置；null 或 enabled=false 表示不启用
     */
    private volatile MemoryConfig memoryConfig;

    /**
     * 惰性创建的记忆管理器
     */
    private volatile MemoryManager memoryManager;

    /**
     * 最大重试次数；-1 无限、0 不重试、N 重试 N 次
     */
    private volatile int maxRetries;

    /**
     * 重试退避策略
     */
    private volatile AgentRetryConfig.BackoffStrategy retryStrategy = AgentRetryConfig.BackoffStrategy.EXPONENTIAL;

    /**
     * 重试基础延迟（毫秒）
     */
    private volatile long retryBaseDelay = 1000L;

    /**
     * 重试最大等待（毫秒）
     */
    private volatile long retryMaxDelay = 30000L;

    /**
     * 计划子任务上限；≤0 表示不限制
     */
    private volatile int planMaxTask;

    /**
     * 规划 Hook；在规划请求进入/结束时回调（opencode 不提供结构化计划，只有边界事件）
     */
    private volatile AgentPlanHook planHook;

    /**
     * 是否打印生效配置
     */
    private volatile boolean printConfig;

    /**
     * 是否输出调试日志
     */
    private volatile boolean debug;

    /**
     * 是否启用 MCP（false 时把配置中的 MCP 服务统一置为 disabled）
     */
    private volatile boolean mcpEnabled = true;

    /**
     * 由本层写入 opencode.json 的 MCP 服务（服务名 -> opencode 原生条目）
     */
    private final Map<String, Map<String, Object>> mcpServerSpecs = new LinkedHashMap<>();

    /**
     * 追加的技能发现目录
     */
    private final List<String> skillPaths = new CopyOnWriteArrayList<>();

    /** 当前调用方托管的 MCP 名单；null 表示保持追加语义，空名单表示全部关闭。 */
    private List<String> selectedMcpServers;

    /** 当前调用方托管的技能 ID；null 表示不接管，空名单表示全部关闭。 */
    private List<String> selectedSkills;

    /** 原生委派开关；null 表示不接管。 */
    private Boolean delegationEnabled;

    /**
     * 子 agent 专属模型：agent 标识 -> ChatClient
     */
    private final Map<String, ChatClient> agentChatClients = new ConcurrentHashMap<>();

    /**
     * 子 Agent 定义（写入 opencode.json 的 agent 段）
     */
    private final List<AgentDefinition> subAgents = new CopyOnWriteArrayList<>();

    /**
     * 按名称关闭的工具（写入各 agent 的 tools 段，值为 false）
     */
    private final Map<String, Boolean> disabledTools = new ConcurrentHashMap<>();

    /**
     * 中断标记
     */
    private final AtomicBoolean interrupted = new AtomicBoolean(false);

    /**
     * 当前会话上下文（跨轮复用）
     */
    private volatile SessionContext currentSession;

    /**
     * 当前进行中的一轮（用于 close 时释放事件流）
     */
    private volatile Turn activeTurn;

    /**
     * Agent 是否已关闭
     */
    private volatile boolean closed;

    /**
     * 目标支撑：状态机 + 循环 + 计账（与其它实现共用同一份逻辑）
     */
    private final AgentGoalSupport goalSupport = new AgentGoalSupport();

    /**
     * 待回答的提问：提问请求 ID -> 各问题的 questionId（顺序与提问顺序一致）
     */
    private Map<String, List<String>> pendingQuestionIds = new ConcurrentHashMap<>();

    /**
     * 待回答的 2.x 表单：表单请求 ID -> 字段定义（顺序与字段顺序一致）
     */
    private Map<String, List<FormField>> pendingFormFields = new ConcurrentHashMap<>();

    /**
     * 单条工具结果触发截断的字符数上限
     */
    private volatile int toolResultMaxChars = 8000;

    /**
     * 截断后保留的预览字符数
     */
    private volatile int toolResultHeadChars = 1500;

    /**
     * 是否允许恢复被暂停的权限/提问请求
     */
    private volatile boolean pendingToolRecoveryEnabled = true;

    /**
     * 模型缺少 provider 的告警是否已发出
     */
    private final AtomicBoolean modelProviderWarned = new AtomicBoolean(false);

    /**
     * 多 Agent 编排器；null 表示使用默认的 {@link SimpleAgentOrchestrator}
     */
    private volatile AgentOrchestrator orchestrator;

    /**
     * 跨异步线程传播调用方上下文的构造器。
     *
     * <p>PIPELINE / FAN_OUT 会把子 Agent 派发到别的线程，宿主需要一个入口把当前线程的
     * 用户身份与类加载器带过去（见 {@code AgentExecutionConfigurer}）。默认返回
     * identity，即不传播；由宿主经 {@link #executionContext} 注入。</p>
     */
    private java.util.function.Supplier<java.util.function.UnaryOperator<Runnable>> executionContext =
            java.util.function.UnaryOperator::identity;

    /**
     * 评测 / 回放钩子；null 表示不启用
     */
    private volatile AgentEvalHook evalHook;

    /**
     * 执行预算规格；null 表示不设限
     */
    private volatile AgentBudget budget;

    /**
     * 协作式取消令牌；null 表示使用空令牌
     */
    private volatile AgentCancellationToken cancellationToken;

    /**
     * 无参构造（SPI {@code create("opencode-server")} 入口）。
     */
    public OpencodeServerAgent() {
    }

    @Override
    public Agent orchestrator(AgentOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
        return this;
    }

    @Override
    public AgentOrchestrator orchestrator() {
        AgentOrchestrator current = orchestrator;
        return current == null ? SimpleAgentOrchestrator.INSTANCE : current;
    }

    /**
     * 注入跨线程的调用方上下文构造器。
     *
     * <p>与 agentscope / langchain4j 同口径：只保存构造器，真正的包装发生在执行侧——
     * {@code AgentTaskOrchestrator} 通过 {@link #captureExecutionContext()} 取得
     * {@code UnaryOperator<Runnable>} 并用于包装每个子任务。参数为 null 时不接受，
     * 避免把 null 存下来后在编排时静默变成「不传播」。</p>
     *
     * @param capture 上下文构造器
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
     * <p>宿主未注入时返回 identity，编排照常进行、只是不传播调用方上下文；
     * 这样缺配置不会让 PIPELINE / FAN_OUT 整体失败。</p>
     *
     * @return 任务包装器
     */
    @Override
    public java.util.function.UnaryOperator<Runnable> captureExecutionContext() {
        return executionContext.get();
    }

    @Override
    public Agent evalHook(AgentEvalHook evalHook) {
        this.evalHook = evalHook;
        return this;
    }

    @Override
    public AgentEvalHook evalHook() {
        return evalHook;
    }

    @Override
    public Agent budget(AgentBudget budget) {
        this.budget = budget;
        return this;
    }

    @Override
    public AgentBudget budget() {
        return budget;
    }

    @Override
    public Agent cancellationToken(AgentCancellationToken cancellationToken) {
        this.cancellationToken = cancellationToken;
        return this;
    }

    @Override
    public AgentCancellationToken cancellationToken() {
        AgentCancellationToken current = cancellationToken;
        return current == null ? AgentCancellationToken.none() : current;
    }

    /**
     * 设置内容护栏；null 时回落默认启发式护栏，传 {@link AgentContentGuard#noop()} 显式关闭。
     */
    @Override
    public Agent contentGuard(AgentContentGuard contentGuard) {
        this.contentGuard = contentGuard;
        return this;
    }

    /**
     * 获取内容护栏；未设置时返回 null（运行时经 {@link #effectiveContentGuard()} 回落默认启发式护栏）。
     */
    @Override
    public AgentContentGuard contentGuard() {
        return this.contentGuard;
    }

    /**
     * 生效内容护栏：未显式设置时回落默认启发式护栏（注入检测 + 隐私脱敏 + 凭据拦截）。
     */
    private AgentContentGuard effectiveContentGuard() {
        AgentContentGuard guard = this.contentGuard;
        return guard != null ? guard : AgentContentGuard.heuristic();
    }

    /**
     * 用户输入边界检查：空白输入直接放行，其余按 USER_INPUT 检查。
     */
    private AgentContentVerdict inspectUserInput(String input) {
        if (input == null || input.isBlank()) {
            return AgentContentVerdict.allow();
        }
        return effectiveContentGuard().inspect(AgentContentKind.USER_INPUT, input);
    }

    /**
     * 模型输出边界检查：脱敏命中返回替换文本；被拒返回拦截通知文本。
     *
     * <p>本引擎的模型与工具运行在 opencode server 进程内，SPI 侧只能在事件边界检查：
     * 流式增量按 delta 边界尽力检查（跨片段拼接的敏感内容可能漏检），同步出口对聚合
     * 全文复检兜底；已下发的增量无法召回。</p>
     */
    private String guardModelOutput(String output) {
        if (output == null || output.isBlank()) {
            return output;
        }
        AgentContentVerdict verdict = effectiveContentGuard().inspect(AgentContentKind.MODEL_OUTPUT, output);
        if (verdict == null) {
            return output;
        }
        if (verdict.action() == AgentContentVerdict.Action.BLOCK) {
            log.warn("[opencode-server] 模型输出被内容护栏拦截: agentId={}, findings={}",
                    agentId(), describeFindings(verdict));
            return AgentContentGuard.BLOCKED_NOTICE;
        }
        return verdict.content() != null ? verdict.content() : output;
    }

    /**
     * 工具返回边界检查（SSE 事件构建处）：注入命中摘除为通知文本，
     * 隐私 / 凭据命中替换为脱敏文本，其余原样返回。
     */
    private String guardToolResult(String toolName, String output) {
        if (output == null || output.isBlank()) {
            return output;
        }
        AgentContentVerdict verdict = effectiveContentGuard().inspect(AgentContentKind.TOOL_RESULT, output);
        if (verdict == null) {
            return output;
        }
        switch (verdict.action()) {
            case BLOCK:
                log.warn("[opencode-server] 工具返回被内容护栏摘除: agentId={}, tool={}, findings={}",
                        agentId(), toolName, describeFindings(verdict));
                return AgentContentGuard.BLOCKED_NOTICE;
            case REDACT:
                return verdict.content() != null ? verdict.content() : output;
            case ALLOW:
            default:
                return output;
        }
    }

    /**
     * 汇总命中项为简短描述（类型/规则，去重限 5 条）。
     */
    private static String describeFindings(AgentContentVerdict verdict) {
        if (verdict == null || verdict.findings().isEmpty()) {
            return "unspecified";
        }
        return verdict.findings().stream()
                .map(finding -> finding.type()
                        + (finding.rule() == null || finding.rule().isBlank() ? "" : "/" + finding.rule()))
                .distinct()
                .limit(5)
                .collect(Collectors.joining(", "));
    }

    /**
     * 设置模型。
     *
     * <p>入参形如 {@code provider/model}（如 {@code anthropic/claude-sonnet-4-5}）。
     * 只有模型名而没有 provider 时，会尝试从 {@link ChatClient} 的 provider 补齐。</p>
     *
     * @param model 模型标识
     * @return 当前实例
     */
    public OpencodeServerAgent model(String model) {
        this.model = (StringUtils.isBlank(model)) ? null : model.trim();
        return this;
    }

    /**
     * 设置 opencode agent 名称。
     *
     * @param agentName agent 名称（须在 opencode 配置中存在），null 使用默认
     * @return 当前实例
     */
    public OpencodeServerAgent agentName(String agentName) {
        this.agentName = (StringUtils.isBlank(agentName)) ? null : agentName.trim();
        return this;
    }

    /**
     * 设置业务会话 ID（便捷入口，与 {@link #sessionId(String)} 同一字段）。
     *
     * @param session 业务会话 ID
     * @return 当前实例
     */
    public OpencodeServerAgent session(String session) {
        return sessionId(session);
    }

    @Override
    public OpencodeServerAgent sessionId(String sessionId) {
        this.sessionId = (StringUtils.isBlank(sessionId)) ? null : sessionId.trim();
        this.currentSession = null;
        return this;
    }

    @Override
    public OpencodeServerAgent workspace(String workspace) {
        this.workspace = (StringUtils.isBlank(workspace)) ? null : workspace.trim();
        this.currentSession = null;
        return this;
    }

    /** @param provider host retention policy, or null for temporary state @return this Agent */
    @Override
    public synchronized OpencodeServerAgent runtimeStateProvider(AgentRuntimeStateProvider provider) {
        if (runtimeStateLease != null || activeTurn != null) {
            throw new IllegalStateException("Cannot replace OpenCode state after native initialization");
        }
        if (closed) {
            throw new IllegalStateException("Agent is closed");
        }
        runtimeStateProvider = provider == null ? ownedRuntimeState : provider;
        return this;
    }

    @Override
    public OpencodeServerAgent shellTool(boolean enabled) {
        this.shellEnabled = enabled;
        return this;
    }

    /**
     * 决策客户端（会话配置的决策模型）
     */
    @Override
    public OpencodeServerAgent decisionsClient(DecisionsClient decisionsClient) {
        this.decisionsClient = decisionsClient;
        return this;
    }

    /** {@inheritDoc} */
    @Override
    public OpencodeServerAgent decisionConfig(AgentDecisionConfig config) {
        this.decisionConfig = config != null ? config : AgentDecisionConfig.disabled();
        return this;
    }

    /** {@inheritDoc} */
    @Override
    public AgentDecisionConfig decisionConfig() {
        AgentDecisionConfig config = this.decisionConfig;
        return config != null ? config : decisionsClient != null
                ? AgentDecisionConfig.defaults() : AgentDecisionConfig.disabled();
    }

    /** {@inheritDoc} */
    @Override
    public java.util.Set<String> supportedFeatures() {
        return java.util.Set.of("runtime-state", "mode:SINGLE", "mode:AUTO", "mode:ROUTER", "mode:PLAN_AND_EXECUTE",
                "mode:PIPELINE", "mode:FAN_OUT",
                "mcp", "skills", "memory", "planning", "plan-task-limit", "tool-iterations", "shell-control",
                "decision-risk", "decision-tool", "retry", "compression", "budget", "stream", "resume");
    }

    /**
     * 取决策客户端；未配置决策模型时为 {@code null}
     */
    public DecisionsClient decisionsClient() {
        return decisionsClient;
    }

    /** {@inheritDoc} */
    @Override
    public OpencodeServerAgent riskAdjudicator(AgentRiskAdjudicator adjudicator) {
        this.riskAdjudicator = adjudicator;
        return this;
    }

    /** {@inheritDoc} */
    @Override
    public AgentRiskAdjudicator riskAdjudicator() {
        AgentRiskAdjudicator explicit = this.riskAdjudicator;
        AgentDecisionConfig config = decisionConfig();
        if (!config.enabled() || !config.riskAssessment()) {
            return explicit;
        }
        return new DecisionsAgentRiskAdjudicator(decisionsClient, config.autoApproveHighRisk(),
                config.minimumConfidence()).after(explicit);
    }

    /**
     * 设置运行模式。
     *
     * <p>opencode 原生没有顺序/并行多 agent 编排原语，但平台契约要求这两种模式；
     * 本实现在适配层复用 {@link AgentTaskOrchestrator} 这一与其它引擎完全相同的编排内核：
     * 按已绑定子 Agent 的 ChatClient 串行链接（PIPELINE）或并行聚合（FAN_OUT），
     * 不依赖 opencode 自己的子 agent 机制。</p>
     */
    @Override
    public OpencodeServerAgent mode(AgentMode mode) {
        AgentMode value = mode == null ? AgentMode.SINGLE : mode;
        if (value == AgentMode.PLAN_AND_EXECUTE) {
            this.planEnabled = true;
        }
        this.mode = value;
        return this;
    }

    @Override
    public OpencodeServerAgent chatClient(ChatClient chatClient) {
        if (chatClient == null) {
            return this;
        }
        this.chatClient = chatClient;
        if (StringUtils.isBlank(this.model)) {
            this.model = deriveModel(chatClient);
        }
        return this;
    }

    @Override
    public OpencodeServerAgent chatClient(String agentId, ChatClient chatClient) {
        if (StringUtils.isBlank(agentId)) {
            throw new IllegalArgumentException("agentId 不能为空");
        }
        if (chatClient == null) {
            throw new IllegalArgumentException("chatClient 不能为空（agentId=" + agentId + "）");
        }
        agentChatClients.put(agentId.trim(), chatClient);
        return this;
    }

    @Override
    public OpencodeServerAgent mcp(boolean mcp) {
        this.mcpEnabled = mcp;
        return this;
    }

    /**
     * 登记一个 MCP 服务（直接使用 opencode 原生条目）。
     *
     * <p>opencode 是独立进程，无法回调本进程内的 {@code McpClient}，因此 MCP 只能以
     * 「服务启动命令 / 远端地址」的形式写进 {@code opencode.json}。本方法就是这条通道：
     * 生成配置时把条目原样写入 {@code mcp} 段。</p>
     *
     * <p>条目键：{@code type}（{@code local}/{@code remote}，必填）、
     * {@code command}（local 必填）、{@code url}（remote 必填）、
     * {@code environment}、{@code headers}、{@code cwd}、{@code timeout}。</p>
     *
     * @param name 服务名
     * @param spec opencode 原生 MCP 条目
     * @return 当前实例
     */
    public OpencodeServerAgent mcpServer(String name, Map<String, Object> spec) {
        if (StringUtils.isBlank(name) || CollectionUtils.isEmpty(spec)) {
            throw new IllegalArgumentException("MCP 服务名与配置不能为空");
        }
        Map<String, Object> copy = new LinkedHashMap<>(spec);
        mcpServerSpecs.put(name.trim(), copy);
        return this;
    }

    /**
     * 限定本轮使用的原生 MCP 服务，关闭工作目录中上一轮遗留的未选服务。
     *
     * @param names 服务配置键；空名单表示全部关闭，null 表示不接管
     * @return 当前实例
     */
    public OpencodeServerAgent mcpSelection(List<String> names) {
        selectedMcpServers = names == null ? null : List.copyOf(names);
        return this;
    }

    /**
     * 限定可发现和加载的原生技能，避免自动发现目录绕过上层选择。
     *
     * @param names 技能 ID；空名单表示全部关闭，null 表示不接管
     * @return 当前实例
     */
    public OpencodeServerAgent skillSelection(List<String> names) {
        selectedSkills = names == null ? null : List.copyOf(names);
        return this;
    }

    /**
     * 控制原生委派工具，开启时清除本生成器写入的关闭项。
     *
     * @param enabled 是否允许委派
     * @return 当前实例
     */
    public OpencodeServerAgent delegation(boolean enabled) {
        delegationEnabled = enabled;
        return this;
    }

    @Override
    public OpencodeServerAgent mcpManager(McpManager mcpManager) {
        if (mcpManager == null) {
            return this;
        }
        this.mcpManager = mcpManager;
        return this;
    }

    /**
     * 绑定到指定子 Agent 的 MCP 管理器。
     *
     * <p>桥服务端是 Agent 实例级（一个宿主进程一个端点），注册进去的工具对所有
     * 子 Agent 可见；opencode 原生不支持按子 Agent 隔离 MCP 工具集，因此这里
     * 与无参重载语义相同，并在子 Agent id 非空时记录以便诊断。</p>
     *
     * @param agentId    子 Agent 标识
     * @param mcpManager MCP 管理器
     * @return 当前实例
     */
    @Override
    public OpencodeServerAgent mcpManager(String agentId, McpManager mcpManager) {
        if (mcpManager == null) {
            return this;
        }
        log.debug("[opencode-server] McpManager 绑定到 agent={}，桥服务端按实例共享", agentId);
        return mcpManager(mcpManager);
    }

    @Override
    public OpencodeServerAgent skillManager(SkillManager skillManager) {
        if (skillManager == null) {
            return this;
        }
        this.skillManager = skillManager;
        return this;
    }

    /**
     * 绑定到指定子 Agent 的技能管理器。
     *
     * <p>与 {@link #skillManager(SkillManager)} 同义：桥服务端按实例共享，
     * opencode 无法按子 Agent 隔离进程内技能。</p>
     *
     * @param agentId      子 Agent 标识
     * @param skillManager 技能管理器
     * @return 当前实例
     */
    @Override
    public OpencodeServerAgent skillManager(String agentId, SkillManager skillManager) {
        if (skillManager == null) {
            return this;
        }
        log.debug("[opencode-server] SkillManager 绑定到 agent={}，桥服务端按实例共享", agentId);
        return skillManager(skillManager);
    }

    /**
     * 追加一个 opencode 技能发现目录（含 {@code SKILL.md} 的目录）。
     *
     * @param path 技能目录，相对路径按 workspace 解析
     * @return 当前实例
     */
    public OpencodeServerAgent skillPath(String path) {
        if (StringUtils.isBlank(path)) {
            throw new IllegalArgumentException("技能目录不能为空");
        }
        String value = path.trim();
        if (!skillPaths.contains(value)) {
            skillPaths.add(value);
        }
        return this;
    }

    @Override
    public OpencodeServerAgent skill(String name, String description, SkillHandler handler) {
        if (StringUtils.isBlank(name)) {
            throw new IllegalArgumentException("技能名称不能为空");
        }
        if (handler == null) {
            throw new IllegalArgumentException("技能 handler 不能为空（skill=" + name + "）");
        }
        String toolName = name.trim();
        // 技能就是一个带 Schema 的工具；将其以工具形式并入同一座 MCP 桥，
        // handler 仍在宿主进程内执行。
        Map<String, Object> parameters = Map.of(
                "type", "object",
                "properties", Map.of("args", Map.of("type", "object", "description", "技能调用参数")),
                "required", List.of());
        localTools.put(toolName, AgentTool.builder()
                .name(toolName)
                .description(StringUtils.isBlank(description) ? "技能: " + toolName : description)
                .parameters(parameters)
                .executor(args -> {
                    Map<String, Object> callArgs = new java.util.LinkedHashMap<>();
                    Object nested = args == null ? null : args.get("args");
                    if (nested instanceof Map<?, ?> map) {
                        map.forEach((k, v) -> callArgs.put(String.valueOf(k), v));
                    } else if (args != null) {
                        callArgs.putAll(args);
                    }
                    SkillResult result = handler.handle(callArgs);
                    if (result == null) {
                        return "";
                    }
                    return result.isSuccess() ? String.valueOf(result.getContent()) : "ERROR: " + result.getErrorMessage();
                })
                .build());
        localToolBridgeDirty = true;
        return this;
    }

    @Override
    public OpencodeServerAgent tool(AgentTool tool) {
        if (tool == null) {
            return this;
        }
        localTools.put(tool.getName(), tool);
        localToolBridgeDirty = true;
        return this;
    }

    /**
     * 取回本进程注册的工具（与 {@code tool(..)} 的入参同义）。
     *
     * @return 不可变工具列表
     */
    @Override
    public List<AgentTool> tools() {
        return List.copyOf(localTools.values());
    }

    @Override
    public OpencodeServerAgent disableTool(String toolName) {
        if (StringUtils.isBlank(toolName)) {
            return this;
        }
        disabledTools.put(toolName.trim(), Boolean.FALSE);
        return this;
    }

    @Override
    public OpencodeServerAgent subAgent(AgentDefinition subAgent) {
        if (subAgent == null) {
            return this;
        }
        validateDefinition(subAgent);
        subAgents.add(subAgent);
        if (subAgent.getChatClient() != null && StringUtils.isNotBlank(subAgent.getId())) {
            agentChatClients.put(subAgent.getId(), subAgent.getChatClient());
        }
        return this;
    }

    @Override
    public OpencodeServerAgent maxToolIterations(int maxIterations) {
        this.maxToolIterations = maxIterations;
        return this;
    }

    @Override
    public OpencodeServerAgent loopGuard(AgentLoopGuard guard) {
        this.loopGuard = guard == null ? new AgentLoopGuard() : guard;
        return this;
    }

    @Override
    public AgentLoopGuard loopGuard() {
        return loopGuard;
    }

    /**
     * 宿主侧长期记忆配置。
     *
     * <p>opencode 的会话历史由服务端自管；本配置只承载<b>宿主侧长期记忆</b>：
     * 每轮开始前按输入检索相关条目并注入 prompt，轮次正常完成后把「用户 / 助手」
     * 对话写回存储。存储与检索都在宿主 JVM 内完成，不写进 opencode.json，
     * 也不向子进程传凭据。</p>
     *
     * @param memoryConfig 记忆体配置；null 表示关闭宿主侧记忆
     * @return 当前 agent（链式）
     */
    @Override
    public OpencodeServerAgent memoryConfig(MemoryConfig memoryConfig) {
        this.memoryConfig = memoryConfig;
        return this;
    }

    @Override
    public MemoryManager getMemoryManager() {
        return resolveMemoryManager();
    }

    /**
     * 惰性解析记忆管理器：未配置或显式关闭时返回 null，不创建空存储。
     *
     * @return 记忆管理器或 null
     */
    private MemoryManager resolveMemoryManager() {
        MemoryConfig config = memoryConfig;
        if (config == null || !config.isEnabled()) {
            return null;
        }
        MemoryManager current = memoryManager;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            current = memoryManager;
            if (current == null) {
                current = new MemoryManager(config);
                memoryManager = current;
            }
        }
        return current;
    }

    /**
     * 关闭并清空记忆管理器；注入的存储由宿主持有，不在此释放。
     */
    private void closeMemoryManager() {
        MemoryManager current = memoryManager;
        memoryManager = null;
        if (current != null) {
            try {
                current.close();
            } catch (Exception e) {
                log.debug("[opencode-server] 关闭记忆管理器失败: {}", e.getMessage());
            }
        }
    }

    /**
     * 组装本轮实际发送的文本：相关长期记忆 + 计划子任务上限。
     *
     * @param input 已过内容护栏的输入
     * @return 实际发送文本
     */
    private String preparePrompt(String input) {
        String prepared = input;
        MemoryManager manager = resolveMemoryManager();
        if (manager != null && StringUtils.isNotBlank(prepared)) {
            try {
                List<MemoryEntry> entries = manager.search(prepared, MEMORY_SEARCH_LIMIT);
                if (entries != null && !entries.isEmpty()) {
                    StringBuilder sb = new StringBuilder("【相关长期记忆】\n");
                    for (MemoryEntry entry : entries) {
                        if (entry != null && StringUtils.isNotBlank(entry.getContent())) {
                            sb.append("- ").append(entry.getContent()).append('\n');
                        }
                    }
                    sb.append('\n').append(prepared);
                    prepared = sb.toString();
                }
            } catch (Exception e) {
                log.warn("[opencode-server] 记忆检索失败，跳过注入: {}", e.getMessage());
            }
        }
        if (planMaxTask > 0 && (planEnabled || planMode)) {
            prepared = "【规划约束】本轮计划最多拆分为 " + planMaxTask + " 个子任务。\n\n" + prepared;
        }
        return prepared;
    }

    /**
     * 轮次完成后回写长期记忆。
     *
     * @param input  用户输入
     * @param output 助手输出
     */
    private void autoSaveMemory(String input, String output) {
        MemoryManager manager = resolveMemoryManager();
        if (manager == null || input == null || StringUtils.isBlank(output)) {
            return;
        }
        try {
            manager.saveFromConversation("用户: " + input + "\n助手: " + output, sessionId, agentId());
        } catch (Exception e) {
            log.warn("[opencode-server] 记忆保存失败: {}", e.getMessage());
        }
    }

    /**
     * 最大重试次数。
     *
     * <p>重试在适配层完成，但只覆盖「整轮没有任何进展」的失败（会话建立/传输失败，
     * 通常表现为单个 ERROR 事件后结束）。opencode 会在工作目录真实执行工具，
     * 已产生正文或工具事件后重放会重复副作用，因此那种情况一律不重试。</p>
     *
     * @param maxRetries -1 无限、0 不重试、N 重试 N 次
     * @return 当前 agent（链式）
     */
    @Override
    public OpencodeServerAgent maxRetries(int maxRetries) {
        this.maxRetries = maxRetries;
        return this;
    }

    /**
     * 重试退避策略；{@code null} 保持当前策略。
     *
     * @param strategy 退避策略
     * @return 当前 agent（链式）
     */
    @Override
    public OpencodeServerAgent retryBackoff(AgentRetryConfig.BackoffStrategy strategy) {
        if (strategy != null) {
            this.retryStrategy = strategy;
        }
        return this;
    }

    /**
     * 重试基础延迟；非正数保持当前取值。
     *
     * @param baseDelayMillis 基础延迟（毫秒）
     * @return 当前 agent（链式）
     */
    @Override
    public OpencodeServerAgent retryBaseDelay(long baseDelayMillis) {
        if (baseDelayMillis > 0) {
            this.retryBaseDelay = baseDelayMillis;
        }
        return this;
    }

    /**
     * 完整重试配置；{@code null} 忽略。
     *
     * @param retryConfig 重试配置
     * @return 当前 agent（链式）
     */
    @Override
    public OpencodeServerAgent retryConfig(AgentRetryConfig retryConfig) {
        if (retryConfig != null) {
            this.maxRetries = retryConfig.getMaxRetries();
            if (retryConfig.getBackoffStrategy() != null) {
                this.retryStrategy = retryConfig.getBackoffStrategy();
            }
            if (retryConfig.getBaseDelayMillis() > 0) {
                this.retryBaseDelay = retryConfig.getBaseDelayMillis();
            }
            if (retryConfig.getMaxDelayMillis() > 0) {
                this.retryMaxDelay = retryConfig.getMaxDelayMillis();
            }
        }
        return this;
    }

    @Override
    public OpencodeServerAgent compressionConfig(AgentCompressionConfig compressionConfig) {
        this.compressionConfig = compressionConfig;
        return this;
    }

    @Override
    public AgentCompressionConfig compressionConfig() {
        return compressionConfig;
    }

    @Override
    public OpencodeServerAgent plan(boolean plan) {
        this.planEnabled = plan;
        return this;
    }

    @Override
    public OpencodeServerAgent startInPlanMode(boolean active) {
        this.planMode = active;
        return this;
    }

    /**
     * 计划子任务上限。
     *
     * <p>opencode 的 plan 由原生 agent 产出，本层拿不到结构化计划可裁剪；这里把上限
     * 写进本轮 prompt 的规划约束（与 langchain4j 的 {@code producePlan} 同为提示级约束），
     * 而不是声明一个无法兑现的硬限制。</p>
     *
     * @param planMaxTask 最大子任务数；≤0 表示不限制
     * @return 当前 agent（链式）
     */
    @Override
    public OpencodeServerAgent planMaxTask(int planMaxTask) {
        this.planMaxTask = planMaxTask;
        return this;
    }

    /**
     * 规划 Hook。
     *
     * <p>opencode 的 plan 由原生 agent 产出，宿主拿不到结构化计划，因此这里在
     * 规划请求的进入/退出两个点回调：开始一轮计划请求时发 {@code PLAN_ENTER}，
     * 该轮结束（完成或失败）时发 {@code PLAN_EXIT}。子任务推进等细粒度事件
     * 需要结构化计划，opencode 不提供，不要声称已覆盖。</p>
     *
     * @param planHook 规划回调
     * @return 当前实例
     */
    @Override
    public OpencodeServerAgent planHook(AgentPlanHook planHook) {
        this.planHook = planHook;
        return this;
    }

    /**
     * 本机是否具备执行条件。
     *
     * <p>只探测已安装的可执行文件，不触发下载、不启动子进程；与 CLI 实现
     * {@code available()} 的口径一致。已显式注入 provider 凭据与会话时，
     * 真正的可用性仍由首次执行时的 server 启动结果决定。</p>
     *
     * @return true 表示本机已安装 opencode CLI
     */
    @Override
    public boolean available() {
        try {
            OpencodeServerProcess current = server;
            if (current != null) {
                return current.probeBinary() != null;
            }
            // 会话尚未建立时 server 为空，退回静态定位（同样只探测、不下载、不启动）
            return CliModelRunner.probe(CliModelRunner.opencode()) != null;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * 不可用原因；可用时返回 {@code null}。
     *
     * @return 可操作的原因说明
     */
    @Override
    public String unavailableReason() {
        if (available()) {
            return null;
        }
        return "未安装 opencode CLI；请安装后确认 PATH，或设置 -Ddeeplearning.cli.opencode.bin 指向可执行文件";
    }

    @Override
    public OpencodeServerAgent printConfig(boolean printConfig) {
        this.printConfig = printConfig;
        return this;
    }

    @Override
    public OpencodeServerAgent debug(boolean debug) {
        this.debug = debug;
        return this;
    }

    @Override
    public OpencodeServerAgent debugHook(AgentDebugHook debugHook) {
        if (debugHook == null) {
            return this;
        }
        throw new UnsupportedOperationException(
                "Java 调试 Hook 无法在 opencode 进程内执行；请改用 debug(true) 输出适配层日志");
    }

    /**
     * 绑定一个会话目标（Issue），供 {@link #runGoal()} 反复推进。
     *
     * @param goal 目标快照，不能为 null
     * @return 当前 agent（链式）
     */
    @Override
    public OpencodeServerAgent goal(SessionGoal goal) {
        goalSupport.goal(goal);
        return this;
    }

    /**
     * 挂接一个已存在的目标状态机（会话级目标接力推进）。
     *
     * @param tracker 目标状态机，不能为 null
     * @return 当前 agent（链式）
     */
    @Override
    public OpencodeServerAgent attachGoal(GoalTracker tracker) {
        goalSupport.attach(tracker);
        return this;
    }

    /**
     * 设置目标循环的轮次硬上限（至少 1）。
     *
     * @param maxRounds 轮次上限
     * @return 当前 agent（链式）
     */
    @Override
    public OpencodeServerAgent goalMaxRounds(int maxRounds) {
        goalSupport.maxRounds(maxRounds);
        return this;
    }

    /**
     * 设置单次暂停等待上限。
     *
     * @param pauseTimeoutMillis 毫秒；小于等于 0 表示一直等待
     * @return 当前 agent（链式）
     */
    @Override
    public OpencodeServerAgent goalPauseTimeout(long pauseTimeoutMillis) {
        goalSupport.pauseTimeout(pauseTimeoutMillis);
        return this;
    }

    @Override
    public boolean hasGoal() {
        return goalSupport.hasGoal();
    }

    @Override
    public GoalStatus goalStatus() {
        return goalSupport.status();
    }

    @Override
    public GoalStatus pauseGoal() {
        return goalSupport.pause();
    }

    @Override
    public GoalStatus resumeGoal() {
        return goalSupport.resume();
    }

    @Override
    public GoalStatus cancelGoal(String reason) {
        return goalSupport.cancel(reason);
    }

    /**
     * 围绕已绑定的目标反复推进。
     *
     * <p>每一轮都通过 {@link #run(String)} 真实驱动一次 opencode 会话；轮次之间由
     * {@link AgentGoalSupport} 检查暂停/取消，不会在暂停期间继续发消息。</p>
     *
     * @return 结束时的展示投影
     */
    @Override
    public GoalStatus runGoal() {
        return goalSupport.run(prompt -> {
            AgentResponse response = run(prompt);
            String reply = response != null && response.getOutput() != null ? response.getOutput() : "";
            return new GoalLoop.TurnResult(reply, AgentGoalSupport.tokensOf(response));
        });
    }

    /**
     * 设置单条工具结果的截断阈值。
     *
     * @param maxChars  触发截断的字符数上限
     * @param headChars 截断后保留的预览字符数
     * @return 当前 agent（链式）
     */
    @Override
    public OpencodeServerAgent toolResultEviction(int maxChars, int headChars) {
        if (maxChars <= 0 || headChars < 0 || headChars > maxChars) {
            throw new IllegalArgumentException("截断阈值不合法: maxChars=" + maxChars + ", headChars=" + headChars);
        }
        this.toolResultMaxChars = maxChars;
        this.toolResultHeadChars = headChars;
        return this;
    }

    /**
     * 是否允许恢复被暂停的权限/提问请求。
     *
     * <p>关闭后 {@link #resumeStream} 与 {@link #answerQuestion} 会直接返回错误事件，
     * 调用方必须重新发起 {@link #runStream(String)}。</p>
     *
     * @param enabled 是否启用
     * @return 当前 agent（链式）
     */
    @Override
    public OpencodeServerAgent pendingToolRecovery(boolean enabled) {
        this.pendingToolRecoveryEnabled = enabled;
        return this;
    }

    /**
     * 回传结构化提问的答案并恢复执行。
     *
     * <p>opencode 的答复体是 {@code {"answers": [[...], ...]}}，外层顺序必须与提问顺序一致；
     * 这里按 {@code questionId} 还原顺序，缺失的问题回传空数组。</p>
     *
     * @param replyId 提问请求 ID（QUESTION_REQUEST 原样带回）
     * @param answers 用户答案
     * @return 恢复后的流式事件
     */
    @Override
    public Flux<AgentStreamEvent> answerQuestion(String replyId, List<AgentQuestionAnswer> answers) {
        return Flux.defer(() -> {
            if (closed) {
                return Flux.just(errorEvent("Agent 已关闭"));
            }
            if (!pendingToolRecoveryEnabled) {
                return Flux.just(errorEvent("已禁用待执行工具恢复，请重新发起运行"));
            }
            if (StringUtils.isBlank(replyId)) {
                return Flux.just(errorEvent("提问请求 ID 为空"));
            }
            try {
                SessionContext context = requirePendingSession(replyId, true);
                SessionContext session = context;
                List<List<String>> ordered = orderAnswers(replyId, answers);
                return streamTurn(session, () -> replyQuestion(session, replyId, ordered),
                        newBudgetTracker())
                        .timeout(Duration.ofSeconds(resolveTurnTimeoutSeconds()));
            } catch (Throwable t) {
                return Flux.just(errorEvent(messageOf(t)));
            }
        });
    }

    @Override
    public OpencodeServerAgent definition(AgentDefinition definition) {
        validateDefinition(definition);
        this.definition = definition;
        return this;
    }

    @Override
    public AgentDefinition getDefinition() {
        return definition;
    }

    @Override
    public List<AgentDefinition> getSubAgents() {
        return List.copyOf(subAgents);
    }

    @Override
    public OpencodeServerAgent interrupt() {
        interrupted.set(true);
        AgentLoopGuard guard = loopGuard;
        if (guard != null) {
            guard.interrupt();
        }
        SessionContext context = currentSession;
        if (context != null) {
            requestInterrupt(context);
        }
        return this;
    }

    @Override
    public boolean isInterrupted() {
        AgentLoopGuard guard = loopGuard;
        return interrupted.get() || (guard != null && guard.isInterrupted());
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        Turn turn = activeTurn;
        if (turn != null) {
            turn.closeQuietly();
            if (!turn.isFinished()) {
                clearPendingRequests();
                requestInterrupt(turn.context);
            }
        }
        currentSession = null;
        closeRuntimeState();
        closeDecisionToolServer();
        closeLocalToolServer();
        closeMemoryManager();
    }

    /**
     * 释放进程内决策工具 MCP 桥；未启动时为空操作。
     */
    private void closeDecisionToolServer() {
        AgentToolMcpServer server = decisionToolServer;
        decisionToolServer = null;
        if (server != null) {
            server.close();
        }
    }

    @Override
    public AgentResponse run(String input) {
        if (com.chua.common.support.ai.agent.AgentTaskOrchestrator.supports(mode)) {
            return com.chua.common.support.ai.agent.AgentTaskOrchestrator.run(
                    this, mode, input, getSubAgents(), agentChatClients);
        }
        StringBuilder output = new StringBuilder();
        AtomicReference<AiUsage> usage = new AtomicReference<>();
        AtomicReference<String> error = new AtomicReference<>();
        try {
            runStream(input, "sync").doOnNext(event -> {
                if (event == null || event.getType() == null) {
                    return;
                }
                switch (event.getType()) {
                    case REASONING_DELTA -> {
                        if (event.getDelta() != null) {
                            output.append(event.getDelta());
                        }
                    }
                    case COMPLETE -> usage.set(event.getUsage());
                    case ERROR -> error.set(event.getToolOutput());
                    default -> {
                        // 其余事件仅用于流式展示，同步执行时无需聚合
                    }
                }
            }).blockLast();
        } catch (RuntimeException e) {
            error.set(messageOf(e));
        }
        if (error.get() != null) {
            log.warn("[opencode-server] 同步执行失败: {}", error.get());
        }
        // 内容护栏：模型输出边界（隐私 / 凭据脱敏；命中拦截替换为通知文本）
        return AgentResponse.builder()
                .output(guardModelOutput(output.toString()))
                .mode(mode.name())
                .selectedAgent(agentId())
                .usage(usage.get())
                .metadata(error.get() == null ? Map.of() : Map.of("error", error.get()))
                .build();
    }

    @Override
    public Flux<AgentStreamEvent> runStream(String input) {
        if (com.chua.common.support.ai.agent.AgentTaskOrchestrator.supports(mode)) {
            return com.chua.common.support.ai.agent.AgentTaskOrchestrator.runStream(
                    this, mode, input, getSubAgents(), agentChatClients);
        }
        return runStream(input, "stream");
    }

    /**
     * 带重试的流式入口。
     *
     * <p>只重试「整轮没有任何进展」的失败：会话建立/传输失败通常会以一个 ERROR 事件
     * 结束，此时把 ERROR 暂存，若本轮没有发出任何正文/工具事件且仍有重试额度，就
     * 按退避等待后重新发起；一旦有进展，暂存的 ERROR 原样下发，不重放已执行的工具。</p>
     *
     * @param input    输入文本
     * @param evalMode 评测记录中的模式标签（sync / stream）
     * @return 事件流
     */
    private Flux<AgentStreamEvent> runStream(String input, String evalMode) {
        if (maxRetries == 0) {
            return runStreamOnce(input, evalMode);
        }
        return runStreamAttempt(input, evalMode, 0);
    }

    /**
     * 单个重试轮次。
     *
     * @param input    输入文本
     * @param evalMode 评测模式标签
     * @param attempt  当前已重试次数
     * @return 事件流
     */
    private Flux<AgentStreamEvent> runStreamAttempt(String input, String evalMode, int attempt) {
        return Flux.defer(() -> {
            List<AgentStreamEvent> heldErrors = new ArrayList<>();
            AtomicBoolean progressed = new AtomicBoolean(false);
            return runStreamOnce(input, evalMode)
                    .concatMap(event -> {
                        if (event == null) {
                            return Flux.empty();
                        }
                        if (event.getType() == AgentStreamEvent.Type.ERROR && !progressed.get()) {
                            heldErrors.add(event);
                            return Flux.empty();
                        }
                        if (event.getType() != null && event.getType() != AgentStreamEvent.Type.ERROR) {
                            progressed.set(true);
                        }
                        return Flux.just(event);
                    })
                    .concatWith(Flux.defer(() -> {
                        if (progressed.get() || !retryable(attempt)) {
                            return Flux.fromIterable(heldErrors);
                        }
                        return Mono.delay(Duration.ofMillis(retryDelayMillis(attempt)))
                                .thenMany(runStreamAttempt(input, evalMode, attempt + 1));
                    }))
                    .onErrorResume(error -> {
                        if (progressed.get() || !retryable(attempt)) {
                            return Flux.error(error);
                        }
                        return Mono.delay(Duration.ofMillis(retryDelayMillis(attempt)))
                                .thenMany(runStreamAttempt(input, evalMode, attempt + 1));
                    });
        });
    }

    /**
     * 是否还能重试：-1 无限，其余按次数；已请求中断则不再重试。
     *
     * @param attempt 已重试次数
     * @return true 表示可重试
     */
    private boolean retryable(int attempt) {
        return (maxRetries < 0 || attempt < maxRetries) && !isInterrupted();
    }

    /**
     * 按退避策略计算等待时长，并受最大等待封顶。
     *
     * @param attempt 已重试次数（从 0 开始）
     * @return 等待毫秒数
     */
    private long retryDelayMillis(int attempt) {
        long delay;
        switch (retryStrategy) {
            case FIXED -> delay = retryBaseDelay;
            case LINEAR -> delay = retryBaseDelay * (attempt + 1L);
            default -> delay = retryBaseDelay * (1L << Math.min(attempt, 20));
        }
        return Math.max(0L, Math.min(delay, retryMaxDelay));
    }

    /**
     * 流式运行的真实实现，附带评测模式标签。
     *
     * <p>评测钩子只在 {@code run} / {@code runStream} 入口埋点：开始时回调
     * {@code onRunStart}，事件流终态（完成 / 出错 / 取消）回调 {@code onRunEnd}；
     * 钩子异常只记日志，绝不影响主流程。预算记账器也在此创建，随事件流传递给本轮
     * {@link Turn}，在 SSE 事件边界做熔断与协作式取消检查。</p>
     *
     * @param input    输入文本
     * @param evalMode 评测记录中的模式标签（sync / stream）
     * @return 事件流
     */
    private Flux<AgentStreamEvent> runStreamOnce(String input, String evalMode) {
        // 内容护栏：用户输入边界（注入默认阻断；脱敏命中替换后放行）
        AgentContentVerdict inputVerdict = inspectUserInput(input);
        if (inputVerdict.action() == AgentContentVerdict.Action.BLOCK) {
            log.warn("[opencode-server] 用户输入被内容护栏拦截: agentId={}, findings={}",
                    agentId(), describeFindings(inputVerdict));
            return Flux.just(errorEvent("用户输入被内容护栏拦截: " + describeFindings(inputVerdict)));
        }
        final String guardedInput = inputVerdict.content() != null ? inputVerdict.content() : input;
        AgentEvalHook hook = evalHook;
        AgentEvalContext evalContext = hook == null ? null
                : AgentEvalContext.of(agentId(), guardedInput).withMode(evalMode, sessionId);
        if (hook != null && evalContext != null) {
            try {
                hook.onRunStart(evalContext);
            } catch (Exception e) {
                log.warn("[opencode-server] 评测钩子 onRunStart 回调失败: {}", e.getMessage());
            }
        }
        AgentBudgetTracker tracker = newBudgetTracker();
        StringBuilder evalOutput = new StringBuilder();
        AtomicReference<AiUsage> evalUsage = new AtomicReference<>();
        AtomicReference<String> evalError = new AtomicReference<>();
        AtomicBoolean evalComplete = new AtomicBoolean(false);
        return Flux.<AgentStreamEvent>defer(() -> {
            if (closed) {
                return Flux.just(errorEvent("Agent 已关闭"));
            }
            if (StringUtils.isBlank(guardedInput)) {
                return Flux.just(errorEvent("输入为空"));
            }
            AgentLoopGuard guard = loopGuard;
            if (guard != null) {
                guard.reset();
            }
            interrupted.set(false);
            firePlanHook("PLAN_ENTER", "开始一轮规划请求");
            try {
                if (printConfig) {
                    log.info("[opencode-server] 生效配置: workspace={}, session={}, agent={}, model={}, shell={}, mode={}",
                            resolveWorkspace(resolveWorkspacePath()), sessionId, effectiveAgentName(),
                            resolveModelRef(), shellEnabled, mode);
                }
                SessionContext context = ensureSession();
                return streamTurn(context, () -> sendPrompt(context, preparePrompt(guardedInput)), tracker)
                        .timeout(Duration.ofSeconds(resolveTurnTimeoutSeconds()));
            } catch (Throwable t) {
                return Flux.just(errorEvent(messageOf(t)));
            }
        }).doFinally(signal -> firePlanHook("PLAN_EXIT", "规划请求结束: " + signal)).doOnNext(event -> {
            if (event == null || event.getType() == null) {
                return;
            }
            switch (event.getType()) {
                case REASONING_DELTA -> {
                    if (event.getDelta() != null) {
                        evalOutput.append(event.getDelta());
                    }
                }
                case COMPLETE -> {
                    if (evalComplete.compareAndSet(false, true)) {
                        evalUsage.set(event.getUsage());
                        autoSaveMemory(guardedInput, evalOutput.toString());
                    }
                }
                case ERROR -> evalError.set(event.getToolOutput());
                default -> {
                    // 其余事件不参与评测聚合
                }
            }
        }).doOnComplete(() -> {
            String error = evalError.get();
            boolean success = evalComplete.get() && error == null;
            fireEvalEnd(hook, evalContext, evalOutput.toString(), success,
                    success ? null : (error != null ? error : "本轮未正常完成"), evalUsage.get());
        }).doOnError(t -> fireEvalEnd(hook, evalContext, evalOutput.toString(), false,
                messageOf(t), evalUsage.get()))
                .doOnCancel(() -> fireEvalEnd(hook, evalContext, evalOutput.toString(), false,
                        "运行被取消", evalUsage.get()));
    }

    /**
     * 按当前预算规格创建记账器。
     *
     * @return 记账器（未配置预算时为不限额实现，仍照常累计便于观测）
     */
    private AgentBudgetTracker newBudgetTracker() {
        return new SimpleAgentBudgetTracker(budget());
    }

    /**
     * 回调规划 Hook；未配置或回调异常时静默跳过，不影响主流程。
     *
     * @param type    事件类型（PLAN_ENTER / PLAN_EXIT）
     * @param message 说明
     */
    private void firePlanHook(String type, String message) {
        AgentPlanHook hook = this.planHook;
        if (hook == null) {
            return;
        }
        try {
            hook.onPlan(AgentHookEvent.builder()
                    .type(type)
                    .agentId(agentId())
                    .message(message)
                    .timestamp(System.currentTimeMillis())
                    .attributes(Map.of("planMaxTask", planMaxTask, "planEnabled", planRequested()))
                    .build());
        } catch (Exception e) {
            log.warn("[opencode-server] 规划 Hook 回调失败: {}", e.getMessage());
        }
    }

    /**
     * 回调评测钩子的运行结束事件。
     *
     * <p>钩子异常只记日志；成功与失败分别构造对应的评测记录，失败时如实带上原因，
     * 不虚构用量与输出。</p>
     *
     * @param hook    评测钩子，可为 null
     * @param context 评测上下文，可为 null
     * @param output  已聚合的输出文本
     * @param success 是否成功完成
     * @param error   失败原因（成功时为 null）
     * @param usage   用量（可得时携带，否则为 null）
     */
    private void fireEvalEnd(AgentEvalHook hook, AgentEvalContext context, String output,
                             boolean success, String error, AiUsage usage) {
        if (hook == null || context == null) {
            return;
        }
        try {
            long duration = System.currentTimeMillis() - context.startMillis();
            AgentEvalRecord record = success
                    ? AgentEvalRecord.success(context, output, duration, usage)
                    : AgentEvalRecord.failure(context, error, duration);
            hook.onRunEnd(record);
        } catch (Exception e) {
            log.warn("[opencode-server] 评测钩子 onRunEnd 回调失败: {}", e.getMessage());
        }
    }

    @Override
    public Flux<AgentStreamEvent> resumeStream(String replyId, List<ConfirmationDecision> decisions,
                                               String feedback) {
        return Flux.defer(() -> {
            if (closed) {
                return Flux.just(errorEvent("Agent 已关闭"));
            }
            if (!pendingToolRecoveryEnabled) {
                return Flux.just(errorEvent("已禁用待执行工具恢复，请重新发起运行"));
            }
            // 内容护栏：恢复轮用户反馈视作用户输入边界检查（注入默认阻断）
            AgentContentVerdict feedbackVerdict = inspectUserInput(feedback);
            if (feedbackVerdict.action() == AgentContentVerdict.Action.BLOCK) {
                log.warn("[opencode-server] 用户反馈被内容护栏拦截: agentId={}, findings={}",
                        agentId(), describeFindings(feedbackVerdict));
                return Flux.just(errorEvent("用户反馈被内容护栏拦截: " + describeFindings(feedbackVerdict)));
            }
            final String guardedFeedback = feedbackVerdict.content() != null ? feedbackVerdict.content() : feedback;
            try {
                SessionContext context = requirePendingSession(replyId, false);
                SessionContext session = context;
                return streamTurn(session, () -> replyPermissions(session, replyId, decisions, guardedFeedback),
                        newBudgetTracker())
                        .timeout(Duration.ofSeconds(resolveTurnTimeoutSeconds()));
            } catch (Throwable t) {
                return Flux.just(errorEvent(messageOf(t)));
            }
        });
    }

    /**
     * 建立或复用一个 opencode 会话，并应用模型 / agent 设置。
     *
     * @return 会话上下文
     */
    private SessionContext ensureSession() {
        Path workspacePath = resolveWorkspacePath();
        String configuration = projectConfig(workspacePath);
        attachRuntimeState(workspacePath, configuration);
        if (nativeRuntime.hasPendingRequests() && !server.isRunning()) {
            clearPendingRequests();
            throw new IllegalStateException("待处理请求已失效，请重新发起运行");
        }
        OpencodeServerProcess.ServerInfo serverInfo = server.ensureStarted();
        String directory = resolveWorkspace(workspacePath);
        String opencodeSessionId = deriveSessionId(directory);
        OpencodeHttpClient client = serverInfo.newClient(directory);
        if (!nativeRuntime.permissionsPrepared) {
            serverInfo = prepareNativePermissions(workspacePath, client);
            client = serverInfo.newClient(directory);
            nativeRuntime.permissionsPrepared = true;
        }
        OpencodeApiProfile profile = OpencodeApiProfile.detect(client);
        verifyNativePermissions(client);
        String sessionPath = SESSION_PATH + "/" + opencodeSessionId;
        if (!exists(client, sessionPath)) {
            createSession(client, opencodeSessionId, directory);
        }
        applyModel(client, sessionPath);
        applyAgent(client, sessionPath);
        SessionContext context = new SessionContext(client, opencodeSessionId, directory, profile);
        currentSession = context;
        return context;
    }

    /** A vanished or expired native wait must fail before creating a replacement process or session. */
    private SessionContext requirePendingSession(String replyId, boolean question) {
        Path workspacePath = resolveWorkspacePath();
        attachRuntimeState(workspacePath, projectConfig(workspacePath));
        boolean pending = StringUtils.isNotBlank(replyId) && (question
                ? nativeRuntime.pendingQuestionIds.containsKey(replyId)
                : nativeRuntime.pendingPermissions.contains(replyId));
        if (!pending || !server.isRunning()) {
            clearPendingRequests();
            throw new IllegalStateException("待处理请求已失效，请重新发起运行");
        }
        return ensureSession();
    }

    /** Includes discovered parent and project Agents before any prompt can reach their native tools. */
    private OpencodeServerProcess.ServerInfo prepareNativePermissions(Path workspacePath, OpencodeHttpClient client) {
        JsonNode discovered = nativeAgents(client);
        if (!discovered.isArray() || discovered.isEmpty()) {
            throw new IllegalStateException("运行环境未提供可验证的工具权限，请检查 Agent 配置");
        }
        List<String> names = new ArrayList<>();
        discovered.forEach(agent -> names.add(agent.path("id").asText()));
        String configured = projectConfig(workspacePath, names);
        server.configure(nativeRuntime.directory, workspacePath, configured);
        return server.ensureStarted();
    }

    /** Checks the rules actually loaded by the native runtime before tools or pending replies can execute. */
    private void verifyNativePermissions(OpencodeHttpClient client) {
        JsonNode agents = nativeAgents(client);
        if (!agents.isArray() || agents.isEmpty()) {
            throw new IllegalStateException("运行环境未提供可验证的工具权限，请检查 Agent 配置");
        }
        String expected = Boolean.FALSE.equals(shellEnabled)
                ? OpencodeProjectConfig.PERMISSION_DENY : OpencodeProjectConfig.PERMISSION_ASK;
        boolean selectedExists = false;
        String selected = effectiveAgentName();
        for (JsonNode agent : agents) {
            if (selected == null || selected.equals(agent.path("id").asText())) {
                selectedExists = true;
            }
            JsonNode permissions = agent.path("permissions");
            int guard = -1;
            for (int index = 0; index < permissions.size(); index++) {
                JsonNode rule = permissions.get(index);
                if ("bash".equals(rule.path("action").asText())
                        && "*".equals(rule.path("resource").asText())
                        && expected.equals(rule.path("effect").asText())) guard = index;
            }
            if (guard < 0) {
                throw new IllegalStateException("项目工具权限与托管配置冲突，请检查 Agent 配置");
            }
            for (int index = guard + 1; index < permissions.size(); index++) {
                JsonNode rule = permissions.get(index);
                String action = rule.path("action").asText();
                boolean matchesShell = "bash".matches(action.chars().mapToObj(c -> c == '*' ? ".*"
                        : c == '?' ? "." : java.util.regex.Pattern.quote(Character.toString((char) c)))
                        .collect(Collectors.joining()));
                if (matchesShell && !expected.equals(rule.path("effect").asText())) {
                    throw new IllegalStateException("项目工具权限与托管配置冲突，请检查 Agent 配置");
                }
            }
        }
        if (!selectedExists) {
            throw new IllegalStateException("运行环境未加载所选 Agent，请检查 Agent 配置");
        }
    }

    /** Native plugin discovery can complete after health becomes ready; wait without sending a prompt. */
    private static JsonNode nativeAgents(OpencodeHttpClient client) {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        JsonNode agents;
        do {
            JsonNode response = client.getJson("/api/agent");
            agents = response.isArray() ? response : response.path("data");
            if (agents.isArray() && !agents.isEmpty()) {
                return agents;
            }
            try {
                Thread.sleep(100L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("运行准备已被中断", interrupted);
            }
        } while (System.nanoTime() < deadline);
        return agents;
    }

    /**
     * 发送一条用户消息。
     *
     * <p>两个版本的请求体不同：2.x 直接是 {@code {"text":..}}，1.19.x 包一层
     * {@code {"prompt":{"text":..}}}。发错会被服务端按 {@code additionalProperties:false}
     * 直接 400，因此必须按 {@link OpencodeApiProfile} 构造。</p>
     *
     * @param context 会话上下文
     * @param input   用户输入
     */
    private void sendPrompt(SessionContext context, String input) {
        Map<String, Object> prompt = new LinkedHashMap<>();
        prompt.put("text", input);
        Object body = prompt;
        if (!context.profile().isV2()) {
            Map<String, Object> legacy = new LinkedHashMap<>();
            legacy.put("prompt", prompt);
            body = legacy;
        }
        context.client().postJson(SESSION_PATH + "/" + context.sessionId() + "/prompt", body);
    }

    /**
     * 回传人工审批决策。
     *
     * @param context   会话上下文
     * @param replyId   待审批请求 ID
     * @param decisions 决策列表；为空时视为一次性批准
     * @param feedback  用户修改意见
     */
    private void replyPermissions(SessionContext context, String replyId,
                                  List<ConfirmationDecision> decisions, String feedback) {
        List<ConfirmationDecision> effective;
        if (CollectionUtils.isEmpty(decisions)) {
            effective = List.of(ConfirmationDecision.builder()
                    .toolCallId(replyId)
                    .confirmed(true)
                    .build());
        } else {
            effective = decisions;
        }
        for (ConfirmationDecision decision : effective) {
            String requestId = decision.getToolCallId();
            if (StringUtils.isBlank(requestId)) {
                requestId = replyId;
            }
            String reply = permissionReplyOf(decision);
            if (nativeRuntime == null || !nativeRuntime.pendingPermissions.contains(requestId)) {
                throw new IllegalStateException("待审批请求已失效，请重新发起运行");
            }
            Map<String, Object> body = permissionReplyBody(context.profile(), reply, feedback);
            context.client().postNoContent(SESSION_PATH + "/" + context.sessionId()
                    + "/permission/" + requestId + "/reply", body);
            nativeRuntime.pendingPermissions.remove(requestId);
        }
    }

    /**
     * 构造权限回传请求体。
     *
     * @param profile 契约版本
     * @param reply   {@code once}/{@code always}/{@code reject}
     * @param message 附加说明，可为空
     * @return 请求体
     */
    private static Map<String, Object> permissionReplyBody(OpencodeApiProfile profile, String reply,
                                                           String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put(profile.isV2() ? FIELD_DECISION : FIELD_REPLY, reply);
        if (StringUtils.isNotBlank(message)) {
            body.put("message", message);
        }
        return body;
    }

    /**
     * 决策 → opencode 权限应答值。
     *
     * <p>拒绝 → {@code reject}；批准按决策 {@code mode} 映射：{@code always}
     * 表示记住该工具（后续同类不再询问），其余（含缺省）按单次放行 {@code once}。</p>
     *
     * @param decision 用户决策
     * @return {@code once}/{@code always}/{@code reject}
     */
    private static String permissionReplyOf(ConfirmationDecision decision) {
        if (!decision.isConfirmed()) {
            return PERMISSION_REJECT;
        }
        String mode = decision.getMode();
        if (PERMISSION_ALWAYS.equalsIgnoreCase(mode)) {
            return PERMISSION_ALWAYS;
        }
        return PERMISSION_ONCE;
    }

    /**
     * 回传结构化提问/表单的答案。
     *
     * @param context 会话上下文
     * @param replyId 提问请求 ID
     * @param answers 已按提问顺序排好的答案
     */
    private void replyQuestion(SessionContext context, String replyId, List<List<String>> answers) {
        List<FormField> fields = pendingFormFields.remove(replyId);
        if (fields != null) {
            Map<String, Object> answer = new LinkedHashMap<>();
            for (int i = 0; i < fields.size(); i++) {
                FormField field = fields.get(i);
                List<String> values = i < answers.size() ? answers.get(i) : List.of();
                Object value = field.toValue(values);
                if (value != null) {
                    answer.put(field.key(), value);
                }
            }
            pendingQuestionIds.remove(replyId);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("answer", answer);
            context.client().postNoContent(SESSION_PATH + "/" + context.sessionId()
                    + "/form/" + replyId + "/reply", body);
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("answers", answers);
        context.client().postNoContent(SESSION_PATH + "/" + context.sessionId()
                + "/question/" + replyId + "/reply", body);
        pendingQuestionIds.remove(replyId);
    }

    /**
     * 按 {@code questionId} 还原答案顺序；未提供的问题回传空数组。
     *
     * @param replyId 提问请求 ID
     * @param answers 用户答案
     * @return 与提问顺序一致的答案
     */
    private List<List<String>> orderAnswers(String replyId, List<AgentQuestionAnswer> answers) {
        List<String> questionIds = pendingQuestionIds.get(replyId);
        var byId = new LinkedHashMap<String, List<String>>();
        if (answers != null) {
            for (AgentQuestionAnswer answer : answers) {
                if (answer == null) {
                    continue;
                }
                byId.put(answer.getQuestionId(),
                        answer.getAnswers() == null ? List.of() : answer.getAnswers());
            }
        }
        if (CollectionUtils.isEmpty(questionIds)) {
            return answers == null ? List.of()
                    : answers.stream()
                    .map(item -> item == null || item.getAnswers() == null ? List.<String>of() : item.getAnswers())
                    .toList();
        }
        return questionIds.stream()
                .map(id -> byId.getOrDefault(id, List.of()))
                .toList();
    }

    /**
     * 判断会话是否存在。
     *
     * @param client      客户端
     * @param sessionPath 会话路径
     * @return 是否存在
     */
    private boolean exists(OpencodeHttpClient client, String sessionPath) {
        try {
            client.getJson(sessionPath);
            return true;
        } catch (OpencodeApiException e) {
            if (e.getStatusCode() == 404) {
                return false;
            }
            throw e;
        }
    }

    /**
     * 创建 opencode 会话。
     *
     * @param client      客户端
     * @param sessionKey  会话 ID
     * @param directory   工作目录
     */
    private void createSession(OpencodeHttpClient client, String sessionKey, String directory) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", sessionKey);
        String agent = effectiveAgentName();
        if (agent != null) {
            body.put("agent", agent);
        }
        ModelRef ref = resolveModelRef();
        if (ref != null) {
            body.put("model", modelBody(ref));
        }
        body.put("location", Map.of("directory", directory));
        try {
            client.postJson(SESSION_PATH, body);
            log.info("[opencode-server] 创建会话 {}（directory={}, agent={}, model={}）",
                    sessionKey, directory, agent, ref == null ? null : ref.providerID() + "/" + ref.id());
        } catch (OpencodeApiException e) {
            if (exists(client, SESSION_PATH + "/" + sessionKey)) {
                return;
            }
            if (e.getStatusCode() == 404) {
                throw new IllegalStateException(
                        "当前 opencode 版本不支持 v2 agent API（缺少 " + SESSION_PATH
                                + "），请升级 opencode 或改用 opencode 子命令模式", e);
            }
            if (agent != null && e.getStatusCode() == 400) {
                body.remove("agent");
                client.postJson(SESSION_PATH, body);
                log.warn("[opencode-server] agent {} 不可用，已回退到 opencode 默认 agent", agent);
                return;
            }
            throw e;
        }
    }

    /**
     * 切换会话模型。
     *
     * @param client      客户端
     * @param sessionPath 会话路径
     */
    private void applyModel(OpencodeHttpClient client, String sessionPath) {
        ModelRef ref = resolveModelRef();
        if (ref == null) {
            return;
        }
        try {
            client.postNoContent(sessionPath + "/model", Map.of("model", modelBody(ref)));
        } catch (OpencodeApiException e) {
            log.warn("[opencode-server] 切换模型 {}/{} 失败，将沿用会话既有模型: {}",
                    ref.providerID(), ref.id(), e.getMessage());
        }
    }

    /**
     * 切换会话 agent。
     *
     * @param client      客户端
     * @param sessionPath 会话路径
     */
    private void applyAgent(OpencodeHttpClient client, String sessionPath) {
        String agent = effectiveAgentName();
        if (agent == null) {
            return;
        }
        try {
            client.postNoContent(sessionPath + "/agent", Map.of("agent", agent));
        } catch (OpencodeApiException e) {
            log.warn("[opencode-server] 切换 agent {} 失败，将沿用默认 agent: {}", agent, e.getMessage());
        }
    }

    /**
     * 构造一轮流式执行：先订阅事件，再执行启动动作（发消息 / 回传审批）。
     *
     * @param context 会话上下文
     * @param starter 启动动作
     * @param tracker 预算记账器（本入口新建，随 Turn 在事件边界做熔断检查）
     * @return 事件流
     */
    private Flux<AgentStreamEvent> streamTurn(SessionContext context, Runnable starter,
                                              AgentBudgetTracker tracker) {
        return Flux.<AgentStreamEvent>create(sink -> {
            Turn turn = new Turn(context, sink, tracker);
            activeTurn = turn;
            sink.onDispose(() -> {
                if (activeTurn == turn) {
                    activeTurn = null;
                }
                boolean finished = turn.isFinished();
                turn.closeQuietly();
                if (!finished) {
                    clearPendingRequests();
                    requestInterrupt(context);
                }
            });
            turn.subscribe();
            try {
                starter.run();
            } catch (Throwable t) {
                turn.fail(t);
            }
        }, FluxSink.OverflowStrategy.BUFFER);
    }

    /**
     * 请求中断当前轮。
     *
     * @param context 会话上下文
     */
    private void requestInterrupt(SessionContext context) {
        interrupted.set(true);
        AgentLoopGuard guard = loopGuard;
        if (guard != null) {
            guard.interrupt();
        }
        Thread.ofVirtual().name("opencode-interrupt").start(() -> {
            try {
                context.client().postNoContent(SESSION_PATH + "/" + context.sessionId() + "/interrupt", null);
            } catch (Exception e) {
                log.debug("[opencode-server] 中断会话 {} 失败: {}", context.sessionId(), e.getMessage());
            }
        });
    }

    /**
     * 解析工作目录（缺省为进程工作目录，并确保存在）。
     *
     * @return 工作目录
     */
    private Path resolveWorkspacePath() {
        String value = workspace;
        if (StringUtils.isBlank(value)) {
            throw new IllegalStateException("OpenCode requires an existing explicit Agent workspace");
        }
        Path path = Paths.get(value).toAbsolutePath().normalize();
        if (!Files.isDirectory(path)) {
            throw new IllegalStateException("OpenCode workspace does not exist");
        }
        return path;
    }

    /** Selects only a namespace; the host decides where native files are retained. */
    private synchronized void attachRuntimeState(Path workspacePath, String configuration) {
        if (closed) {
            throw new IllegalStateException("Agent is closed");
        }
        String configurationKey = DigestUtils.sha256(com.chua.common.support.lang.json.Json.toJson(
                List.of(configuration, new java.util.TreeMap<>(providerCredentials))));
        if (runtimeResource != null && !configurationKey.equals(runtimeConfigurationKey)) {
            throw new IllegalStateException("运行配置已更改，请重新创建 Agent");
        }
        if (runtimeStateLease == null) {
            try {
                String identity = com.chua.common.support.lang.json.Json.toJson(List.of("opencode-server",
                        workspacePath.toRealPath().toString(), agentId(),
                        StringUtils.isBlank(sessionId) ? ephemeralSession : sessionId));
                runtimeStateLease = runtimeStateProvider.open(DigestUtils.sha256(identity));
                Path directory = runtimeStateLease.directory().toAbsolutePath().normalize();
                if (!Files.isDirectory(directory)) {
                    throw new IllegalStateException("OpenCode state directory must exist");
                }
                Path resourceDirectory = PathContainment.requireUnaliased(directory, directory.resolve(configurationKey));
                runtimeResource = runtimeStateLease.acquireResource(configurationKey, NativeRuntime.class,
                        () -> new NativeRuntime(resourceDirectory, workspacePath, configuration, providerCredentials));
                nativeRuntime = runtimeResource.value();
                runtimeConfigurationKey = configurationKey;
                server = nativeRuntime.server;
                pendingQuestionIds = nativeRuntime.pendingQuestionIds;
                pendingFormFields = nativeRuntime.pendingFormFields;
            } catch (IOException | OverlappingFileLockException failure) {
                closeRuntimeState();
                throw new IllegalStateException("OpenCode runtime state could not be acquired", failure);
            } catch (RuntimeException failure) {
                closeRuntimeState();
                throw failure;
            }
        }
    }

    /** Returns a pending native resource to host retention; default providers close it immediately. */
    private synchronized void closeRuntimeState() {
        try {
            if (runtimeResource != null && nativeRuntime != null && nativeRuntime.hasPendingRequests()) {
                runtimeResource.retain();
            }
        } catch (RuntimeException failure) {
            log.debug("[opencode] native resource retention unavailable during shutdown", failure);
        } finally {
            try {
                if (runtimeResource != null) {
                    runtimeResource.close();
                }
            } catch (IOException | RuntimeException failure) {
                log.debug("[opencode] native resource release failed", failure);
            }
        }
        runtimeResource = null;
        nativeRuntime = null;
        runtimeConfigurationKey = null;
        server = null;
        pendingQuestionIds = new ConcurrentHashMap<>();
        pendingFormFields = new ConcurrentHashMap<>();
        try {
            if (runtimeStateLease != null) {
                runtimeStateLease.close();
            }
        } catch (IOException | RuntimeException failure) { log.debug("[opencode] state lease close failed", failure); }
        runtimeStateLease = null;
        try { ownedRuntimeState.close(); }
        catch (IOException failure) {
            // 回合已经成功时不应因为临时目录清理竞态抛异常；只有重试后仍失败才告警。
            for (int attempt = 1; attempt < ARTIFACT_DELETE_ATTEMPTS; attempt++) {
                try {
                    Thread.sleep(ARTIFACT_DELETE_RETRY_MILLIS);
                    ownedRuntimeState.close();
                    return;
                } catch (IOException retryFailure) {
                    failure = retryFailure;
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            log.warn("[opencode] 临时产物清理失败（已重试 {} 次）: {}",
                    ARTIFACT_DELETE_ATTEMPTS, failure.getMessage());
        }
    }

    /** Forgets native waits after a terminal result or cancellation, never after a pause. */
    private void clearPendingRequests() {
        NativeRuntime runtime = nativeRuntime;
        if (runtime != null) {
            runtime.clearPendingRequests();
        }
    }

    /** Host-retainable native process and opaque waiting metadata, never a platform session store. */
    private static final class NativeRuntime implements AutoCloseable {
        private final Path directory;
        private final OpencodeServerProcess server = OpencodeServerProcess.create();
        private final Map<String, List<String>> pendingQuestionIds = new ConcurrentHashMap<>();
        private final Map<String, List<FormField>> pendingFormFields = new ConcurrentHashMap<>();
        private final java.util.Set<String> pendingPermissions = ConcurrentHashMap.newKeySet();
        private FileChannel lockChannel;
        private FileLock lock;
        private boolean permissionsPrepared;

        /** Acquires a checked native directory lock before any child process can be started. */
        private NativeRuntime(Path directory, Path workspace, String configuration,
                              Map<String, String> credentials) throws IOException {
            this.directory = directory;
            Files.createDirectories(directory);
            Path lockPath = PathContainment.requireUnaliased(directory, directory.resolve("runtime.lock"));
            try {
                lockChannel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                lock = lockChannel.tryLock();
                if (lock == null) {
                    throw new IOException("This OpenCode session already has an active runtime");
                }
                server.configure(directory, workspace, configuration);
                credentials.forEach(server::providerCredential);
            } catch (IOException | RuntimeException failure) {
                try { close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        }

        /** @return whether host retention is required to keep a native request answerable */
        private boolean hasPendingRequests() {
            return !pendingPermissions.isEmpty() || !pendingQuestionIds.isEmpty();
        }

        /** Clears runtime-only metadata once the corresponding native turn has ended. */
        private void clearPendingRequests() {
            pendingPermissions.clear();
            pendingQuestionIds.clear();
            pendingFormFields.clear();
        }

        /** Stops only this resource's child and releases its lock; host artifact retention is untouched. */
        @Override
        public void close() throws IOException {
            server.shutdown();
            clearPendingRequests();
            try {
                if (lock != null) {
                    lock.release();
                }
            } finally {
                lock = null;
                if (lockChannel != null) {
                    lockChannel.close();
                }
                lockChannel = null;
            }
        }
    }

    /**
     * 解析工作目录字符串。
     *
     * @param path 目录
     * @return 绝对路径字符串
     */
    private static String resolveWorkspace(Path path) {
        return path.toString();
    }

    /**
     * 派生 opencode 会话 ID。
     *
     * @param directory 工作目录
     * @return 会话 ID
     */
    private String deriveSessionId(String directory) {
        String businessId = (StringUtils.isBlank(sessionId)) ? "default" : sessionId;
        String seed = businessId + '|' + directory;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(seed.getBytes(StandardCharsets.UTF_8));
            return SESSION_ID_PREFIX + HexFormat.of().formatHex(hash, 0, SESSION_HASH_BYTES);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /**
     * 解析生效的 opencode agent 名称。
     *
     * @return agent 名称；null 表示使用服务端默认
     */
    private String effectiveAgentName() {
        if (StringUtils.isNotBlank(agentName)) {
            return agentName;
        }
        if (planMode) {
            return PLAN_AGENT_NAME;
        }
        return managedPrimaryAgentName();
    }

    /**
     * 解析模型引用。
     *
     * @return 模型引用；无法解析时返回 null
     */
    private ModelRef resolveModelRef() {
        String value = model;
        if (StringUtils.isBlank(value)) {
            return null;
        }
        value = value.trim();
        int slash = value.indexOf('/');
        if (slash > 0 && slash < value.length() - 1) {
            return new ModelRef(value.substring(0, slash), value.substring(slash + 1));
        }
        String provider = resolveProvider();
        if (StringUtils.isBlank(provider)) {
            if (modelProviderWarned.compareAndSet(false, true)) {
                log.warn("[opencode-server] 模型 {} 缺少 provider 前缀且无 ChatClient provider 可补齐，"
                        + "会话将沿用 opencode 默认模型；请使用 provider/model 或先设置 chatClient(..)", value);
            }
            return null;
        }
        return new ModelRef(provider.trim(), value);
    }

    /**
     * 从 ChatClient 设置中取 provider。
     *
     * @return provider；未知返回 null
     */
    private String resolveProvider() {
        ChatClient client = this.chatClient;
        if (client == null) {
            return null;
        }
        ChatClientSetting setting = client.getSetting();
        return setting != null ? setting.getProvider() : null;
    }

    /**
     * 由 ChatClient 派生 {@code provider/model}。
     *
     * @param client ChatClient
     * @return 模型标识；无法派生返回 null
     */
    private static String deriveModel(ChatClient client) {
        ChatClientSetting setting = client.getSetting();
        String modelValue = client.getModel();
        if (StringUtils.isBlank(modelValue)) {
            modelValue = setting != null ? setting.getModel() : null;
        }
        if (StringUtils.isBlank(modelValue)) {
            return null;
        }
        modelValue = modelValue.trim();
        if (modelValue.contains("/")) {
            return modelValue;
        }
        String provider = setting != null ? setting.getProvider() : null;
        return (StringUtils.isNotBlank(provider)) ? provider.trim() + "/" + modelValue : modelValue;
    }

    /**
     * 构造模型请求体。
     *
     * @param ref 模型引用
     * @return 请求体 Map
     */
    private static Map<String, Object> modelBody(ModelRef ref) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("providerID", ref.providerID());
        body.put("id", ref.id());
        return body;
    }

    /**
     * 读取事件流起始游标。
     *
     * <p>每轮都向服务端取新鲜的最大 {@code durable.seq}，不直接信任跨轮缓存：进程重启后
     * 缓存会丢失，多实例部署时缓存也可能落后。只有取失败才回退缓存游标（仍无则 0），
     * 此时由 {@code Turn} 的陈旧事件门禁兜底拦截重放。</p>
     *
     * @param context 会话上下文
     * @return 起始游标
     */
    private long resolveCursor(SessionContext context) {
        if (context.v2()) {
            // 2.x 没有 /history 接口，全局事件流也不接受 after 游标
            return 0L;
        }
        try {
            long latest = fetchLatestSeq(context);
            SESSION_CURSORS.put(context.sessionId(), latest);
            return latest;
        } catch (Exception e) {
            Long cached = SESSION_CURSORS.get(context.sessionId());
            log.warn("[opencode-server] 读取会话 {} 最新事件游标失败，回退缓存游标 {}: {}",
                    context.sessionId(), cached, e.getMessage());
            return cached != null ? cached : 0L;
        }
    }

    /**
     * 从历史事件中取最大 {@code durable.seq}。
     *
     * <p>history 按 {@code durable.seq} 升序分页返回（默认每页 50 条，顶层 {@code hasMore}
     * 表示还有下一页，实测仅 {@code after} 参数生效）。只取首页会把长会话的真实最大序号
     * 截在页尾，导致下一轮从中间重放旧事件，因此必须用 {@code after} 翻到最后一页。</p>
     *
     * @param context 会话上下文
     * @return 最大序号；空历史或会话不存在返回 0
     */
    private long fetchLatestSeq(SessionContext context) {
        try {
            long after = SESSION_CURSORS.getOrDefault(context.sessionId(), 0L);
            long max = after;
            for (int page = 0; page < MAX_HISTORY_PAGES; page++) {
                JsonNode history = context.client().getJson(SESSION_PATH + "/"
                        + context.sessionId() + "/history?after=" + after);
                JsonNode data = history.path("data");
                if (!data.isArray() || data.size() == 0) {
                    break;
                }
                long pageMax = maxSeqOf(data);
                if (pageMax <= after) {
                    // 服务端未按 after 过滤（参数不被识别），原地翻页会死循环，到此为止
                    break;
                }
                max = Math.max(max, pageMax);
                after = pageMax;
                if (!history.path("hasMore").asBoolean(false)) {
                    break;
                }
            }
            return max;
        } catch (OpencodeApiException e) {
            if (e.getStatusCode() == 404) {
                return 0L;
            }
            throw e;
        }
    }

    /**
     * 取一批历史事件中的最大 {@code durable.seq}。
     *
     * @param events 历史事件数组
     * @return 最大序号；均无序号时为 0
     */
    private static long maxSeqOf(JsonNode events) {
        long max = 0L;
        for (JsonNode item : events) {
            max = Math.max(max, item.path("durable").path("seq").asLong(-1L));
        }
        return max;
    }

    /**
     * 解析单轮超时秒数。
     *
     * @return 秒数
     */
    private static long resolveTurnTimeoutSeconds() {
        String prop = System.getProperty(PROP_TURN_TIMEOUT);
        if (StringUtils.isBlank(prop)) {
            return DEFAULT_TURN_TIMEOUT_SECONDS;
        }
        try {
            long value = Long.parseLong(prop.trim());
            return value > 0 ? value : DEFAULT_TURN_TIMEOUT_SECONDS;
        } catch (NumberFormatException e) {
            return DEFAULT_TURN_TIMEOUT_SECONDS;
        }
    }

    /**
     * 决策工具桥的 opencode MCP 条目；未启用决策工具时返回 {@code null}。
     *
     * <p>opencode 是独立进程，无法回调本进程对象，因此决策工具只能经 MCP 暴露。
     * 桥按 Agent 实例复用（同一端口与令牌），避免每轮重建配置让原生侧反复重新加载。</p>
     *
     * @return opencode remote MCP 条目，未启用时为 null
     */
    Map<String, Object> decisionToolSpec() {
        AgentDecisionConfig settings = decisionConfig();
        DecisionsClient client = decisionsClient();
        if (!settings.enabled() || !settings.decisionTool() || client == null) {
            return null;
        }
        AgentToolMcpServer server = decisionToolServer;
        if (server == null) {
            synchronized (this) {
                server = decisionToolServer;
                if (server == null) {
                    server = new AgentToolMcpServer(AgentDecisionMcp.SERVER_NAME,
                            List.of(DecisionsAgentTool.create(client)));
                    server.start();
                    decisionToolServer = server;
                }
            }
        }
        return AgentDecisionMcp.opencodeServer(server.endpoint(), server.token());
    }

    /**
     * 本地工具桥的 opencode MCP 条目；没有可桥接的工具时返回 {@code null}。
     *
     * <p>把 {@link AgentTool}（含 {@code skill(..)} 注册的技能）、{@link McpManager}
     * 与 {@link SkillManager} 的工具统一收进一个宿主进程内的 MCP 服务端，再由 opencode
     * 子进程按 MCP 协议回调。工具表在构造时固定，集合变化后需重建桥。</p>
     *
     * @return opencode remote MCP 条目，无可桥接工具时为 null
     */
    Map<String, Object> localToolSpec() {
        Map<String, AgentTool> merged = collectBridgeTools();
        if (merged.isEmpty()) {
            closeLocalToolServer();
            return null;
        }
        AgentToolMcpServer server = localToolServer;
        if (server == null || localToolBridgeDirty) {
            synchronized (this) {
                if (localToolServer == null || localToolBridgeDirty) {
                    closeLocalToolServer();
                    AgentToolMcpServer created = new AgentToolMcpServer(LOCAL_TOOL_SERVER_NAME,
                            List.copyOf(merged.values()));
                    created.start();
                    localToolServer = created;
                    localToolBridgeDirty = false;
                    server = created;
                } else {
                    server = localToolServer;
                }
            }
        }
        return AgentDecisionMcp.opencodeServer(server.endpoint(), server.token());
    }

    /**
     * 汇总需要桥接出去的工具：本地注册的、MCP 管理器的、技能管理器的。
     *
     * @return 工具表（按注册顺序）
     */
    private Map<String, AgentTool> collectBridgeTools() {
        Map<String, AgentTool> merged = new LinkedHashMap<>();
        McpManager mcp = this.mcpManager;
        if (mcp != null) {
            List<McpToolDescriptor> descriptors = mcp.listAllTools();
            if (descriptors != null) {
                for (McpToolDescriptor descriptor : descriptors) {
                    if (descriptor == null || StringUtils.isBlank(descriptor.getName())) {
                        continue;
                    }
                    String serverName = descriptor.getServerName();
                    merged.putIfAbsent(descriptor.getName(), AgentTool.builder()
                            .name(descriptor.getName())
                            .description(descriptor.getDescription())
                            .parameters(descriptor.getInputSchema())
                            .executor(args -> {
                                McpToolResult result = mcp.callTool(serverName,
                                        new McpToolCall(descriptor.getName(),
                                                args == null ? Map.of() : args));
                                return result != null && result.isSuccess()
                                        ? String.valueOf(result.getContent())
                                        : "ERROR: " + (result == null ? "MCP 工具调用未返回结果" : result.getErrorMessage());
                            })
                            .build());
                }
            }
        }
        SkillManager skills = this.skillManager;
        if (skills != null) {
            List<Map<String, Object>> descriptors = skills.listAllToolDescriptors();
            if (descriptors != null) {
                for (Map<String, Object> descriptor : descriptors) {
                    String name = descriptor == null ? null : String.valueOf(descriptor.get("name"));
                    if (StringUtils.isBlank(name) || "null".equals(name)) {
                        continue;
                    }
                    Map<String, Object> schema = descriptor.get("parameters") instanceof Map<?, ?> map
                            ? castSchema(map) : null;
                    merged.putIfAbsent(name, AgentTool.builder()
                            .name(name)
                            .description(descriptor.get("description") == null ? null
                                    : String.valueOf(descriptor.get("description")))
                            .parameters(schema)
                            .executor(args -> {
                                SkillResult result = skills.execute(name, args == null ? Map.of() : args);
                                return result != null && result.isSuccess()
                                        ? String.valueOf(result.getContent())
                                        : "ERROR: " + (result == null ? "技能执行未返回结果" : result.getErrorMessage());
                            })
                            .build());
                }
            }
        }
        merged.putAll(localTools);
        return merged;
    }

    /**
     * 把 {@code Map<?,?>} 形态的 Schema 还原成 {@code Map<String,Object>}。
     *
     * @param source 原始映射
     * @return 强类型映射
     */
    private static Map<String, Object> castSchema(Map<?, ?> source) {
        Map<String, Object> result = new LinkedHashMap<>();
        source.forEach((k, v) -> result.put(String.valueOf(k), v));
        return result;
    }

    /**
     * 释放本地工具桥；未启动时为空操作。
     */
    private void closeLocalToolServer() {
        AgentToolMcpServer server = localToolServer;
        localToolServer = null;
        localToolBridgeDirty = true;
        if (server != null) {
            server.close();
        }
    }

    /**
     * 在用户选择名单上追加决策服务与本地工具服务，避免「只启用所选」把它们关掉。
     *
     * @param names      用户选择
     * @param addDecision 是否需要追加决策服务
     * @param addLocal    是否需要追加本地工具服务
     * @return 追加后的名单
     */
    private static List<String> withDecisionServer(List<String> names, boolean addDecision, boolean addLocal) {
        List<String> result = names == null ? new java.util.ArrayList<>() : new java.util.ArrayList<>(names);
        if (addDecision && !result.contains(AgentDecisionMcp.SERVER_NAME)) {
            result.add(AgentDecisionMcp.SERVER_NAME);
        }
        if (addLocal && !result.contains(LOCAL_TOOL_SERVER_NAME)) {
            result.add(LOCAL_TOOL_SERVER_NAME);
        }
        return result;
    }

    /**
     * 把上层配置翻译成 opencode 项目配置并落盘。
     *
     * <p>opencode 自管工具循环、子 agent、MCP、技能与压缩，进程外无法注入 Java 回调，
     * 因此这里生成它自己会读取的 {@code opencode.json} 与 {@code AGENTS.md}。
     * 没有任何可写内容时不触碰用户文件。</p>
     *
     * @param workspacePath 工作目录
     */
    private String projectConfig(Path workspacePath) {
        return projectConfig(workspacePath, List.of());
    }

    /** Renders configured and native-discovered Agents with the same final platform guard. */
    private String projectConfig(Path workspacePath, List<String> discoveredAgents) {
        Map<String, OpencodeProjectConfig.AgentSpec> specs = collectAgentSpecs();
        Map<String, OpencodeProjectConfig.ProviderSpec> providers = collectProviderSpecs();
        String globalModel = specs.isEmpty() ? resolvedModelId(null) : null;
        String instructions = definition == null ? null : definition.getInstruction();
        AgentCompressionConfig compression = compressionConfig != null
                ? compressionConfig
                : (definition == null ? null : definition.getCompressionConfig());
        boolean disableMcp = !mcpEnabled || (definition != null && !definition.isMcp());
        Map<String, Object> decisionMcp = disableMcp ? null : decisionToolSpec();
        Map<String, Object> localToolMcp = disableMcp ? null : localToolSpec();
        boolean manageMcp = disableMcp || !mcpServerSpecs.isEmpty() || selectedMcpServers != null
                || decisionMcp != null || localToolMcp != null;
        boolean managePlan = planRequested();
        boolean hasManaged = !specs.isEmpty() || globalModel != null || hasText(instructions)
                || manageMcp || managePlan || shellEnabled != null
                || compression != null || !skillPaths.isEmpty() || selectedSkills != null
                || delegationEnabled != null || !disabledTools.isEmpty()
                || !providers.isEmpty();
        if (!hasManaged) {
            return "{}";
        }
        OpencodeProjectConfig config = OpencodeProjectConfig.in(workspacePath);
        specs.values().forEach(config::agent);
        providers.values().forEach(config::provider);
        // Native references select child-only credentials; rendered files never contain their values.
        providerCredentials.forEach(config::providerApiKey);
        if (globalModel != null) {
            config.model(globalModel);
        }
        // shell 属高风险操作（ToolRiskPolicy 对 shell 恒判 high）：opencode 侧必须 ask，
        // permission.asked 事件回流后经确认卡走人工审批；写 allow 会绕过审批闭环。
        // 未显式配置时同样按 ask 处理（宁问勿放）；显式关闭（非管理员）才落 deny。
        config.permission("bash", shellEnabled == null || shellEnabled
                ? OpencodeProjectConfig.PERMISSION_ASK
                : OpencodeProjectConfig.PERMISSION_DENY);
        // Built-ins also participate in delegation and must receive the same final guard.
        for (String builtIn : List.of("build", "plan", "general", "explore", "compaction", "title", "summary")) {
            if (!specs.containsKey(builtIn)) {
                config.agent(OpencodeProjectConfig.AgentSpec.modelOnly(builtIn, null));
            }
        }
        for (String discovered : discoveredAgents) {
            if (!discovered.isBlank() && !specs.containsKey(discovered)) {
                config.agent(OpencodeProjectConfig.AgentSpec.modelOnly(discovered, null));
            }
        }
        if (managePlan) {
            planPermissions().forEach(config::permission);
        }
        if (manageMcp) {
            config.mcpEnabled(!disableMcp);
            mcpServerSpecs.forEach(config::mcpServer);
            if (decisionMcp != null) {
                config.mcpServer(AgentDecisionMcp.SERVER_NAME, decisionMcp);
            }
            if (localToolMcp != null) {
                config.mcpServer(LOCAL_TOOL_SERVER_NAME, localToolMcp);
            }
            config.mcpSelection(selectedMcpServers == null ? null
                    : withDecisionServer(selectedMcpServers, decisionMcp != null, localToolMcp != null));
        }
        if (compression != null) {
            config.compaction(compression.isEnabled());
        }
        skillPaths.forEach(path -> {
            Path selected = Path.of(path);
            config.skillPath((selected.isAbsolute() ? selected : workspacePath.resolve(selected))
                    .toAbsolutePath().normalize().toString());
        });
        config.skillSelection(selectedSkills);
        config.delegation(delegationEnabled);
        if (hasText(instructions)) {
            config.instructions(instructions);
        }
        return config.render();
    }

    /**
     * 汇总需要写入 opencode 的 provider 定义。
     *
     * <p>opencode 只认识内置目录里的官方供应商；站点自建的 OpenAI 兼容端点
     * （如 {@code moss}）必须显式声明端点与 {@code models}，否则
     * {@code provider/model} 解析不到，报 {@code UnknownError: Unexpected server error}。
     * 密钥交给 {@link OpencodeServerProcess#providerCredential(String, String)}：
     * 2.x 注入 {@code providers.<id>.env} 声明的环境变量；1.x 的 serve 模式不消费
     * auth.json，密钥随 {@code opencode.json} 的 1.x 段 {@code options.apiKey} 下发
     * （CLI run 模式两种来源都兼容）。</p>
     *
     * @return provider 标识 -> 定义
     */
    private Map<String, OpencodeProjectConfig.ProviderSpec> collectProviderSpecs() {
        Map<String, OpencodeProjectConfig.ProviderSpec> specs = new LinkedHashMap<>();
        registerProvider(chatClient, specs);
        agentChatClients.values().forEach(client -> registerProvider(client, specs));
        return specs;
    }

    /**
     * 登记单个 ChatClient 对应的 provider（含凭据）。
     *
     * @param client ChatClient；null 忽略
     * @param specs  已登记的 provider
     */
    private void registerProvider(ChatClient client,
                                  Map<String, OpencodeProjectConfig.ProviderSpec> specs) {
        if (client == null) {
            return;
        }
        ChatClientSetting setting = client.getSetting();
        String baseUrl = setting != null ? setting.getBaseUrl() : null;
        // resolvedModelId 保证返回 provider/model（解析不出时抛异常），
        // 因此直接按斜杠切分；provider 以模型串前缀为准，才能与随后写入的
        // model 字段（agent.model / 顶层 model）保持一致，否则模型会挂到
        // 不存在的 provider 下静默不可用。
        String providerModel = resolvedModelId(client);
        int split = providerModel.indexOf('/');
        String providerId = providerModel.substring(0, split).trim();
        String modelName = providerModel.substring(split + 1).trim();
        if (providerId.isEmpty()) {
            return;
        }
        String apiKey = setting != null ? setting.getAppKey() : null;
        if (StringUtils.isNotBlank(apiKey)) {
            providerCredentials.put(providerId, apiKey.trim());
        }
        if (StringUtils.isBlank(baseUrl)) {
            return;
        }
        OpencodeProjectConfig.ProviderSpec existing = specs.get(providerId);
        List<String> models = new ArrayList<>();
        if (existing != null && existing.models() != null) {
            models.addAll(existing.models());
        }
        if (!modelName.isEmpty() && !models.contains(modelName)) {
            models.add(modelName);
        }
        specs.put(providerId, OpencodeProjectConfig.ProviderSpec.openAiCompatible(
                providerId, baseUrl.trim(), models));
    }

    /**
     * 汇总需要写入 opencode 的 agent 定义。
     *
     * @return agent 名称 -> 定义
     */
    private Map<String, OpencodeProjectConfig.AgentSpec> collectAgentSpecs() {
        Map<String, OpencodeProjectConfig.AgentSpec> specs = new LinkedHashMap<>();
        String primaryName = managedPrimaryAgentName();
        if (primaryName != null) {
            specs.put(primaryName, primarySpec(primaryName));
        }
        int index = 0;
        for (AgentDefinition subAgent : subAgents) {
            index = addSubAgentSpecs(specs, subAgent, index);
        }
        if (definition != null) {
            for (AgentDefinition child : definition.getAgents()) {
                index = addSubAgentSpecs(specs, child, index);
            }
        }
        for (Map.Entry<String, ChatClient> entry : agentChatClients.entrySet()) {
            String name = sanitizeAgentName(entry.getKey());
            if (name.isEmpty() || specs.containsKey(name)) {
                continue;
            }
            specs.put(name, OpencodeProjectConfig.AgentSpec.modelOnly(name,
                    resolvedModelId(entry.getValue()), toolsOverride()));
        }
        return specs;
    }

    /**
     * 构造主 agent 定义。
     *
     * @param name agent 名称
     * @return 定义
     */
    private OpencodeProjectConfig.AgentSpec primarySpec(String name) {
        AgentDefinition def = definition;
        String prompt = def == null ? null : def.getSystemPrompt();
        String description = def == null ? null : def.getDescription();
        int steps = maxToolIterations > 0 ? maxToolIterations
                : (def == null ? 0 : def.getMaxToolIterations());
        ChatClient client = findAgentChatClient(name);
        if (client == null && def != null) {
            client = findAgentChatClient(def.getId());
        }
        Map<String, String> permissions = new LinkedHashMap<>();
        permissions.put("*", OpencodeProjectConfig.PERMISSION_ALLOW);
        if (def != null && def.isPlanning()) {
            permissions.putAll(planPermissions());
        }
        return new OpencodeProjectConfig.AgentSpec(name, OpencodeProjectConfig.MODE_PRIMARY,
                description, prompt, steps > 0 ? steps : null, resolvedModelId(client), permissions,
                toolsOverride());
    }

    /**
     * 展开一个子 agent 定义（含其嵌套子 agent）。
     *
     * @param specs    已登记的 agent
     * @param subAgent 子 agent 定义
     * @param index    已处理数量
     * @return 新的已处理数量
     */
    private int addSubAgentSpecs(Map<String, OpencodeProjectConfig.AgentSpec> specs,
                                 AgentDefinition subAgent, int index) {
        if (subAgent == null) {
            return index;
        }
        int next = index + 1;
        String name = sanitizeAgentName(subAgent.getId());
        if (name.isEmpty()) {
            name = sanitizeAgentName(subAgent.getName());
        }
        if (name.isEmpty()) {
            name = "subagent-" + next;
        }
        if (specs.containsKey(name)) {
            throw new IllegalStateException("子 agent 名称重复: " + name);
        }
        String prompt = hasText(subAgent.getSystemPrompt())
                ? subAgent.getSystemPrompt() : subAgent.getInstruction();
        int steps = subAgent.getMaxToolIterations();
        ChatClient client = findAgentChatClient(subAgent.getId());
        if (client == null) {
            client = findAgentChatClient(subAgent.getName());
        }
        Map<String, String> permissions = subAgent.isPlanning() ? planPermissions() : null;
        specs.put(name, new OpencodeProjectConfig.AgentSpec(name, OpencodeProjectConfig.MODE_SUBAGENT,
                subAgent.getDescription(), prompt, steps > 0 ? steps : null,
                resolvedModelId(client), permissions, toolsOverride()));
        for (AgentDefinition child : subAgent.getAgents()) {
            next = addSubAgentSpecs(specs, child, next);
        }
        return next;
    }

    /**
     * 解析生效的主 agent 名称。
     *
     * @return 名称；null 表示使用 opencode 默认 agent
     */
    private String managedPrimaryAgentName() {
        if (agentName != null) {
            return agentName;
        }
        if (definition != null && hasText(definition.getId())) {
            String name = sanitizeAgentName(definition.getId());
            if (!name.isEmpty()) {
                return name;
            }
        }
        return DEFAULT_MANAGED_AGENT;
    }

    /**
     * 写入 agent 的工具开关覆盖（只写关闭项）。
     *
     * <p>opencode 1.18.x 在配置解码期会把 {@code agent.tools} 里每个 {@code true} 项
     * 派生成 agent 级 {@code permission.&lt;tool&gt;=allow}（write/edit/patch 折叠为 edit），
     * 且 agent 级 permission 在合并时最后生效——若这里写全量 {@code true}，顶层
     * {@code permission.bash=ask} 等审批规则会被 agent 级 {@code bash=allow} 压过，
     * 审批闸门失效。工具可用性由 opencode 工具注册表与 permission 规则（deny 过滤）
     * 共同决定，无需全量枚举；因此这里只落 {@code disabledTools} 的关闭项
     * （false → agent 级 deny），不产生任何 allow。1.18.31 实测：自定义 agent 不写
     * tools 块时内置工具照常可用。若日后升级 1.19.x，需重新评估工具启用方式
     * （改为 agent 级 permission，而非 tools 枚举）。</p>
     *
     * @return 工具名 -> 是否启用（仅含关闭项）；空表示无覆盖
     */
    private Map<String, Boolean> toolsOverride() {
        return new LinkedHashMap<>(disabledTools);
    }

    /**
     * 是否需要生成自定义主 agent。
     *
     * @return true 表示需要
     */
    private boolean shouldManagePrimary() {
        if (maxToolIterations > 0) {
            return true;
        }
        if (definition == null) {
            return false;
        }
        return hasText(definition.getSystemPrompt()) || hasText(definition.getDescription())
                || definition.isPlanning() || definition.getMaxToolIterations() > 0;
    }

    /**
     * 是否请求了规划能力。
     *
     * @return true 表示请求
     */
    private boolean planRequested() {
        return planEnabled || planMode || (definition != null && definition.isPlanning());
    }

    /**
     * 规划相关权限（允许进入/退出 plan 模式）。
     *
     * @return 权限表
     */
    private static Map<String, String> planPermissions() {
        Map<String, String> permissions = new LinkedHashMap<>();
        permissions.put("plan_enter", OpencodeProjectConfig.PERMISSION_ALLOW);
        permissions.put("plan_exit", OpencodeProjectConfig.PERMISSION_ALLOW);
        return permissions;
    }

    /**
     * 在已登记的 agent 模型中查找 ChatClient。
     *
     * @param agentId agent 标识
     * @return ChatClient；未登记返回 null
     */
    private ChatClient findAgentChatClient(String agentId) {
        if (!hasText(agentId)) {
            return null;
        }
        ChatClient client = agentChatClients.get(agentId);
        if (client == null) {
            client = agentChatClients.get(sanitizeAgentName(agentId));
        }
        return client;
    }

    /**
     * 解析模型标识（provider/model）。
     *
     * @param preferred 优先使用的 ChatClient；null 表示使用本实例的 model
     * @return 模型标识；无法解析返回 null
     * @throws IllegalStateException 显式指定了 ChatClient 却无法解析出 provider/model
     */
    private String resolvedModelId(ChatClient preferred) {
        if (preferred != null) {
            String derived = deriveModel(preferred);
            if (derived != null && derived.indexOf('/') > 0) {
                return derived;
            }
            throw new IllegalStateException("ChatClient 无法解析出 provider/model，"
                    + "请在 ChatClientSetting 中设置 provider 与 model");
        }
        ModelRef ref = resolveModelRef();
        return ref == null ? null : ref.providerID() + "/" + ref.id();
    }

    /**
     * 校验无法跨进程桥接的 AgentDefinition 配置，避免静默降级。
     *
     * @param def 定义
     */
    private static void validateDefinition(AgentDefinition def) {
        if (def == null) {
            return;
        }
        if (def.getMcpManager() != null) {
            throw new UnsupportedOperationException(
                    "AgentDefinition 携带进程内 McpManager，opencode 无法使用；请用 mcpServer(name, spec) 声明 MCP");
        }
        if (def.getSkillManager() != null) {
            throw new UnsupportedOperationException(
                    "AgentDefinition 携带进程内 SkillManager，opencode 无法使用；请把 SKILL.md 放进 .opencode/skill/");
        }
        if (def.getMemoryConfig() != null) {
            throw new UnsupportedOperationException(
                    "opencode 自管会话记忆，不接受 AgentDefinition 中的 MemoryConfig");
        }
        if (def.getPlanHook() != null) {
            throw new UnsupportedOperationException(
                    "Java 规划 Hook 无法在 opencode 进程内执行；请改用 plan(true)");
        }
        if (def.getDebugHook() != null) {
            throw new UnsupportedOperationException(
                    "Java 调试 Hook 无法在 opencode 进程内执行；请改用 debug(true)");
        }
        if (def.getPlanMaxTask() > 0) {
            throw new UnsupportedOperationException(
                    "opencode 没有计划子任务上限配置: planMaxTask=" + def.getPlanMaxTask());
        }
        if (def.getRetryConfig() != null && def.getRetryConfig().getMaxRetries() != 0) {
            throw new UnsupportedOperationException(
                    "opencode 自管重试策略，不接受 AgentDefinition 中的 retryConfig");
        }
        if (def.isLeader()) {
            throw new UnsupportedOperationException(
                    "opencode 子 agent 不能作为 leader 编排其他 agent；请改用 mode(ROUTER/AUTO) 委派");
        }
        AgentCompressionConfig compression = def.getCompressionConfig();
        if (compression != null && compression.getCompressionChatClient() != null) {
            throw new UnsupportedOperationException(
                    "压缩用的 ChatClient 无法跨进程传入 opencode；请只设置 compressionConfig.enabled");
        }
        for (AgentDefinition child : def.getAgents()) {
            validateDefinition(child);
        }
    }

    /**
     * 把名称归一化为 opencode agent 标识（ASCII 字母/数字/-/_/.）。
     *
     * @param value 原始名称
     * @return 归一化名称；全部非法时返回空串
     */
    private static String sanitizeAgentName(String value) {
        if (StringUtils.isBlank(value)) {
            return "";
        }
        StringBuilder builder = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean valid = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.';
            builder.append(valid ? c : '-');
        }
        String name = builder.toString();
        while (name.startsWith("-") || name.startsWith(".")) {
            name = name.substring(1);
        }
        while (name.endsWith("-") || name.endsWith(".")) {
            name = name.substring(0, name.length() - 1);
        }
        return name;
    }

    /**
     * 判断文本非空白。
     *
     * @param value 文本
     * @return true 表示有内容
     */
    private static boolean hasText(String value) {
        return StringUtils.isNotBlank(value);
    }

    /**
     * Agent 标识（事件归属）。
     *
     * @return 标识
     */
    private String agentId() {
        if (definition != null && definition.getId() != null && !definition.getId().isBlank()) {
            return definition.getId();
        }
        return DEFAULT_AGENT_ID;
    }

    /**
     * 构造错误事件。
     *
     * @param message 错误信息
     * @return 事件
     */
    private AgentStreamEvent errorEvent(String message) {
        return AgentStreamEvent.builder()
                .type(AgentStreamEvent.Type.ERROR)
                .agentId(agentId())
                .toolOutput(message)
                .timestamp(System.currentTimeMillis())
                .build();
    }

    /**
     * 提取异常信息。
     *
     * @param throwable 异常
     * @return 可读信息
     */
    private static String messageOf(Throwable throwable) {
        if (throwable == null) {
            return "未知错误";
        }
        String message = throwable.getMessage();
        return (StringUtils.isBlank(message)) ? throwable.getClass().getSimpleName() : message;
    }

    /**
     * 按配置阈值截断文本。
     *
     * @param value 文本
     * @return 截断结果
     */
    private String truncate(String value) {
        if (value == null) {
            return "";
        }
        int max = toolResultMaxChars;
        if (value.length() <= max) {
            return value;
        }
        int head = Math.min(toolResultHeadChars, value.length());
        return value.substring(0, head) + "...[truncated " + (value.length() - head) + " chars]";
    }

    /**
     * 会话上下文。
     *
     * @param client    HTTP 客户端（已绑定工作目录）
     * @param sessionId opencode 会话 ID
     * @param directory 工作目录
     */
    private record SessionContext(OpencodeHttpClient client, String sessionId, String directory,
                                  OpencodeApiProfile profile) {

        /**
         * 是否为 2.x 契约。
         *
         * @return true 表示 2.x
         */
        private boolean v2() {
            return profile != null && profile.isV2();
        }
    }

    /**
     * 2.x 表单字段（对应 OpenAPI {@code Form.Field}）。
     *
     * <p>{@code AgentQuestion} 只有「文本 + 选项」的表达力，因此非字符串字段在这里
     * 负责把前端回传的字符串还原成表单要求的 JSON 类型：多选为字符串数组、布尔为
     * {@code true}/{@code false}、数字为 number。</p>
     *
     * @param key   字段键（回传 {@code answer} 的对象键）
     * @param type  字段类型：{@code string}/{@code number}/{@code integer}/{@code boolean}/{@code multiselect}
     * @param title 字段标题
     */
    private record FormField(String key, String type, String title) {

        /**
         * 类型：多选
         */
        private static final String TYPE_MULTISELECT = "multiselect";

        /**
         * 类型：布尔
         */
        private static final String TYPE_BOOLEAN = "boolean";

        /**
         * 类型：整数
         */
        private static final String TYPE_INTEGER = "integer";

        /**
         * 类型：数字
         */
        private static final String TYPE_NUMBER = "number";

        /**
         * 类型：外部字段（由外部页面处理，无法在本轮回答）
         */
        private static final String TYPE_EXTERNAL = "external";

        /**
         * 布尔字段的选项值
         */
        private static final String VALUE_TRUE = "true";

        /**
         * 布尔字段的选项值
         */
        private static final String VALUE_FALSE = "false";

        /**
         * 把用户答案转成表单要求的 JSON 值。
         *
         * @param values 用户答案（按该字段）
         * @return 表单值；无有效答案返回 null（该字段不出现在请求体里）
         */
        private Object toValue(List<String> values) {
            List<String> items = values == null ? List.of() : values;
            switch (type == null ? "" : type) {
                case TYPE_MULTISELECT -> {
                    return items.isEmpty() ? null : items;
                }
                case TYPE_BOOLEAN -> {
                    if (items.isEmpty()) {
                        return null;
                    }
                    return Boolean.parseBoolean(items.get(0));
                }
                case TYPE_INTEGER -> {
                    if (items.isEmpty() || StringUtils.isBlank(items.get(0))) {
                        return null;
                    }
                    try {
                        return Long.parseLong(items.get(0).trim());
                    } catch (NumberFormatException e) {
                        return items.get(0);
                    }
                }
                case TYPE_NUMBER -> {
                    if (items.isEmpty() || StringUtils.isBlank(items.get(0))) {
                        return null;
                    }
                    try {
                        return Double.parseDouble(items.get(0).trim());
                    } catch (NumberFormatException e) {
                        return items.get(0);
                    }
                }
                default -> {
                    return items.isEmpty() ? null : items.get(0);
                }
            }
        }
    }

    /**
     * 会话累计用量的快照（2.x 的 {@code usage.updated} 为会话累计值）。
     *
     * @param inputTokens     累计输入 token
     * @param outputTokens    累计输出 token
     * @param reasoningTokens 累计推理 token
     * @param cacheTokens     累计缓存读 token
     * @param cost            累计费用
     */
    private record SessionUsage(long inputTokens, long outputTokens, long reasoningTokens,
                                long cacheTokens, BigDecimal cost) {
    }

    /**
     * 模型引用（对应 OpenAPI {@code ModelRef}）。
     *
     * @param providerID provider 标识
     * @param id         模型标识
     */
    private record ModelRef(String providerID, String id) {
    }

    /**
     * 单轮流式执行上下文：负责事件翻译、用量聚合与结束判定。
     */
    private final class Turn {

        /**
         * 会话上下文
         */
        private final SessionContext context;

        /**
         * 事件接收端
         */
        private final FluxSink<AgentStreamEvent> sink;

        /**
         * 本轮是否已结束（完成 / 失败 / 暂停审批）
         */
        private final AtomicBoolean finished = new AtomicBoolean(false);

        /**
         * 轮次开始时间
         */
        private final long startTime = System.currentTimeMillis();

        /**
         * 本次允许的最大步数；≤0 不限制
         */
        private final int maxSteps = maxToolIterations;

        /**
         * 是否允许 shell（仅有显式 {@code shellTool(false)} 时拒绝）
         */
        private final boolean shellAllowed = shellEnabled == null || shellEnabled;

        /**
         * 已开始的步数
         */
        private final AtomicInteger steps = new AtomicInteger(0);

        /**
         * 事件流
         */
        private volatile OpencodeEventStream stream;

        /**
         * 1.x 的全局事件流（{@code GET /api/event}）。
         *
         * <p>1.18.x 的会话级流只承载 {@code session.next.*} 等 durable 事件，
         * {@code permission.v2.asked}/{@code question.v2.asked} 这类非 durable 事件
         * 只发布在全局流上——审批闸门依赖它，必须与会话流并行订阅。</p>
         */
        private volatile OpencodeEventStream nonDurableStream;

        /**
         * 各正文片段的投递状态。
         *
         * <p>durable 的 {@code text.ended} 可能先于非 durable 的 {@code text.delta} 送达
         * （事件流先回放 durable 批次、再推送实时增量），只按「已下发长度」补齐会把同一段
         * 正文投递两遍（实测输出 {@code AGAGNES}）。这里以结束事件给出的完整文本为权威：
         * 该文本覆盖到的增量属于重放，直接丢弃。</p>
         */
        private final Map<String, TextSegment> textSegments = new ConcurrentHashMap<>();

        /** 正文分段的顺序闸门：同一轮内多个 textID 的到达顺序不稳定。 */
        private final Object textOrderLock = new Object();

        /** 当前正在下发的正文分段 key；null 表示尚未开始。 */
        private String activeTextKey;

        /** 后续分段的待发增量（到达早于前一段结束时缓冲）。 */
        private final Map<String, List<String>> deferredTextDeltas = new LinkedHashMap<>();

        /** 后续分段的权威完整文本（text.ended 已到，等轮到时一次补发）。 */
        private final Map<String, String> deferredTextFull = new LinkedHashMap<>();

        /**
         * 各思考片段的投递状态（口径同 {@link #textSegments}）
         */
        private final Map<String, TextSegment> reasoningSegments = new ConcurrentHashMap<>();

        /**
         * 已开始但未结束的工具调用：调用键 -> 开始时刻与区间标识。
         *
         * <p>1.19.x 的 {@code tool.called} 与 {@code tool.success/failed} 之间只靠
         * {@code callID} 关联，不记下开始时刻就算不出耗时；而 {@code AgentTrace.end}
         * 自带的 timestamp 与 endTimestamp 同为「此刻」，相减恒为 0，
         * 工具行因此一直显示不出秒数。</p>
         */
        private final Map<String, ToolSpan> toolSpans = new ConcurrentHashMap<>();

        /**
         * 工具区间序号：同一轮里多次同名调用也能得到不重复的 spanId
         */
        private final AtomicInteger toolSeq = new AtomicInteger(0);

        /**
         * 工具调用 ID -> 工具名（2.x 的 {@code tool.input.started} 才带名字）
         */
        private final Map<String, String> toolNames = new ConcurrentHashMap<>();

        /**
         * 本轮是否已经收到 {@code session.execution.started}（断线补判的前提）
         */
        private volatile boolean executionStarted;

        /**
         * 本轮是否已收到 {@code session.usage.updated}
         */
        private volatile boolean usageSeen;

        /**
         * 是否已从 {@code session.step.ended} 拿到按步 token（优先于会话累计值）
         */
        private volatile boolean stepTokensSeen;

        /**
         * 本轮开始前的会话累计用量（2.x 的 {@code usage.updated} 是会话累计值，需减基线）
         */
        private SessionUsage usageAtStart;

        /**
         * 本轮起始游标：订阅时会话已持久化的最大 {@code durable.seq}。
         *
         * <p>会话级流按该游标续播，早于它的都是上一轮（或更早）的重放事件；{@link #onEvent}
         * 入口据此丢弃陈旧事件，避免旧轮的 {@code text.ended}/{@code execution.succeeded}
         * 把本轮提前收尾。</p>
         */
        private volatile long turnStartCursor;

        /**
         * 本轮订阅时刻（毫秒）：对没有 {@code durable.seq} 可判的重放事件，
         * 用 {@code data.timestamp} 早于该时刻（减宽限）兜底拦截
         */
        private volatile long turnStartMillis;

        /**
         * 工具调用区间：开始毫秒 + 区间标识（开始/结束两条 trace 共享 spanId）。
         *
         * @param startAt 开始毫秒
         * @param spanId  区间标识
         */
        private record ToolSpan(long startAt, String spanId) {
        }

        /**
         * 累计输入 token
         */
        private long inputTokens;

        /**
         * 累计输出 token
         */
        private long outputTokens;

        /**
         * 累计推理 token
         */
        private long reasoningTokens;

        /**
         * 累计缓存读 token
         */
        private long cacheTokens;

        /**
         * 累计费用
         */
        private BigDecimal cost = BigDecimal.ZERO;

        /**
         * 最后一次 finish 原因
         */
        private String finishReason;

        /**
         * 预算记账器（随轮创建；熔断检查与 token/费用/工具记账都走它）
         */
        private final AgentBudgetTracker tracker;

        /**
         * 构造一轮。
         *
         * @param context 会话上下文
         * @param sink    事件接收端
         * @param tracker 预算记账器
         */
        private Turn(SessionContext context, FluxSink<AgentStreamEvent> sink, AgentBudgetTracker tracker) {
            this.context = context;
            this.sink = sink;
            this.tracker = tracker;
        }

        /**
         * 建立事件订阅（不阻塞等待握手）。
         *
         * <p>opencode 的 SSE 在首条事件产生前不会下发响应头，若在此阻塞等待“已连接”会白白
         * 拖慢每一轮；而 1.19.x 的事件带 {@code durable.seq} 游标、2.x 的全局流则靠
         * {@code onReconnect} 补做终态判断，因此这里发起订阅后立即返回，由调用方紧接着
         * 发送 prompt。</p>
         *
         * <p>订阅前先记录本轮起始游标与起始时刻：游标偏小（进程重启后缓存丢失、历史分页
         * 截断、取失败回退 0 等）会让会话流从旧事件开始重放，{@link #onEvent} 据此把
         * 本轮边界之前的事件一律丢弃。</p>
         */
        private void subscribe() {
            turnStartMillis = System.currentTimeMillis();
            if (context.v2()) {
                // 2.x 只有全局流：按 data.sessionID 过滤本会话，避免别的会话把本轮带跑
                turnStartCursor = 0L;
                captureUsageBaseline();
                stream = new OpencodeEventStream(context.client(), context.sessionId(), 0L,
                        GLOBAL_EVENT_PATH, false, this::belongsToSession,
                        this::onEvent, this::onStreamError, this::onReconnect);
            } else {
                long after = resolveCursor(context);
                turnStartCursor = after;
                stream = new OpencodeEventStream(context.client(), context.sessionId(), after,
                        this::onEvent, this::onStreamError);
                // 1.18.x：permission/question 等非 durable 事件只在全局流上发布，
                // 会话级流只有 session.next.*；不开第二条流审批闸门收不到询问。
                nonDurableStream = new OpencodeEventStream(context.client(), context.sessionId(), 0L,
                        GLOBAL_EVENT_PATH, false, this::isSessionNonDurableEvent,
                        this::onEvent, this::onStreamError, null);
            }
            stream.start();
            if (nonDurableStream != null) {
                nonDurableStream.start();
            }
        }

        /**
         * 记录本轮开始前的会话累计用量。
         *
         * <p>2.x 的 {@code session.usage.updated} 给的是<b>会话累计</b>值，只有减去本轮
         * 基线才是本轮用量。基线在发 prompt 之前读取，取不到时保持 null，
         * {@link #onUsageUpdated} 就不会拿累计值冒充本轮值。</p>
         */
        private void captureUsageBaseline() {
            try {
                JsonNode data = context.client()
                        .getJson(SESSION_PATH + "/" + context.sessionId()).path("data");
                JsonNode tokens = data.path("tokens");
                usageAtStart = new SessionUsage(
                        tokens.path("input").asLong(0L),
                        tokens.path("output").asLong(0L),
                        tokens.path("reasoning").asLong(0L),
                        tokens.path("cache").path("read").asLong(0L),
                        BigDecimal.valueOf(data.path("cost").asDouble(0D)));
            } catch (Exception e) {
                log.debug("[opencode-server] 读取会话 {} 的用量基线失败: {}",
                        context.sessionId(), e.getMessage());
            }
        }

        /**
         * 2.x 全局事件是否属于本会话。
         *
         * <p>会话类事件的 {@code data.sessionID} 一定存在；{@code server.connected} 等
         * 全局事件没有该字段，对本轮没有意义，一并丢弃。</p>
         *
         * @param node 事件 JSON
         * @return 是否属于本会话
         */
        private boolean belongsToSession(JsonNode node) {
            JsonNode data = node.path("data");
            String sessionID = data.path("sessionID").asText("");
            if (sessionID.isBlank()) {
                // form.created 把会话 ID 放在 form 里，表单事件没有顶层 sessionID
                sessionID = data.path("form").path("sessionID").asText("");
            }
            if (sessionID.isBlank()) {
                sessionID = node.path("durable").path("aggregateID").asText("");
            }
            return context.sessionId().equals(sessionID);
        }

        /**
         * 1.x 全局流过滤：只放行本会话的非 durable 事件。
         *
         * <p>durable 事件（带 {@code durable.seq}）由会话级流按游标续播负责，全局流
         * 若再放行会造成同一事件被消费两次；非 durable 事件（如
         * {@code permission.v2.asked}）没有该字段，是全局流独有的增量。</p>
         *
         * @param node 事件 JSON
         * @return 是否放行
         */
        private boolean isSessionNonDurableEvent(JsonNode node) {
            if (node.path("durable").path("seq").asLong(-1L) >= 0L) {
                return false;
            }
            return belongsToSession(node);
        }

        /**
         * 断线重连后补判终态。
         *
         * <p>2.x 的全局事件流不保证补发断线期间的事件，若 {@code execution.succeeded}
         * 恰好落在断线窗口里，本轮会一直挂到超时。这里在重连后读一次会话状态：
         * 只有本轮确实已开始（收到过 {@code execution.started}）且会话已从忙碌转为空闲
         * （{@code time.idle >= time.busy}）时，才按 {@code outcome} 补做结束判断。</p>
         */
        private void onReconnect() {
            if (!context.v2() || !executionStarted || isFinished()) {
                return;
            }
            try {
                JsonNode data = context.client()
                        .getJson(SESSION_PATH + "/" + context.sessionId()).path("data");
                long busy = data.path("time").path("busy").asLong(0L);
                long idle = data.path("time").path("idle").asLong(0L);
                if (busy <= 0L || idle < busy) {
                    // 仍在执行（或从未执行过），继续等事件
                    return;
                }
                String outcome = data.path("outcome").asText("");
                if (OUTCOME_FAILED.equals(outcome)) {
                    fail(new IllegalStateException(
                            "opencode 会话执行失败（断线重连后按会话状态补判）"));
                } else if (OUTCOME_INTERRUPTED.equals(outcome)) {
                    finishReason = OUTCOME_INTERRUPTED;
                    complete();
                } else {
                    // succeeded 或暂无 outcome：会话已空闲，按成功收流
                    complete();
                }
            } catch (Exception e) {
                log.warn("[opencode-server] 断线重连后补判会话 {} 状态失败: {}",
                        context.sessionId(), e.getMessage());
            }
        }

        /**
         * 本轮是否已结束。
         *
         * @return 是否结束
         */
        private boolean isFinished() {
            return finished.get();
        }

        /**
         * 关闭事件流。
         */
        private void closeQuietly() {
            OpencodeEventStream current = stream;
            if (current != null) {
                current.close();
            }
            OpencodeEventStream extra = nonDurableStream;
            if (extra != null) {
                extra.close();
            }
        }

        /**
         * 正常完成本轮。
         */
        private void complete() {
            if (!finished.compareAndSet(false, true)) {
                return;
            }
            flushDeferredText();
            closeQuietly();
            clearPendingRequests();
            sink.next(AgentStreamEvent.builder()
                    .type(AgentStreamEvent.Type.COMPLETE)
                    .agentId(agentId())
                    .usage(buildUsage())
                    .timestamp(System.currentTimeMillis())
                    .build());
            sink.complete();
        }

        /**
         * 暂停本轮（等待人工审批）。
         */
        private void pause() {
            if (!finished.compareAndSet(false, true)) {
                return;
            }
            closeQuietly();
            sink.complete();
        }

        /**
         * 失败结束本轮。
         *
         * @param throwable 异常
         */
        private void fail(Throwable throwable) {
            if (!finished.compareAndSet(false, true)) {
                return;
            }
            closeQuietly();
            clearPendingRequests();
            sink.next(errorEvent(messageOf(throwable)));
            sink.complete();
        }

        /**
         * 流读取连续失败。
         *
         * @param throwable 异常
         */
        private void onStreamError(Throwable throwable) {
            fail(throwable);
        }

        /**
         * 事件边界检查：协作式取消与预算熔断。
         *
         * <p>本实现由客户端驱动 SSE 事件消费，每个事件到达时检查一次；命中后向远端
         * 会话发送中断请求并立即收尾，不再消费后续事件。</p>
         *
         * @return true 表示已取消/熔断并收尾，调用方应立即返回
         */
        private boolean checkRunLimits() {
            if (isFinished()) {
                return true;
            }
            AgentCancellationToken token = cancellationToken();
            if (token != null && token.isCancelled()) {
                String reason = token.reason();
                log.info("[opencode-server] 运行被取消: {}",
                        StringUtils.isBlank(reason) ? "未说明" : reason);
                requestInterrupt(context);
                abort("运行已被取消" + (StringUtils.isBlank(reason) ? "" : ": " + reason));
                return true;
            }
            if (tracker.isExceeded()) {
                String reason = tracker.violationReason();
                log.warn("[opencode-server] 预算熔断: {}", reason);
                requestInterrupt(context);
                abort("预算已超限，运行熔断" + (reason == null ? "" : ": " + reason));
                return true;
            }
            return false;
        }

        /**
         * 以错误事件终止本轮（预算熔断 / 协作式取消）。
         *
         * @param message 终止原因
         */
        private void abort(String message) {
            if (!finished.compareAndSet(false, true)) {
                return;
            }
            closeQuietly();
            clearPendingRequests();
            sink.next(errorEvent(message));
            sink.complete();
        }

        /**
         * 翻译一条 durable 事件。
         *
         * @param node 事件 JSON
         */
        private void onEvent(JsonNode node) {
            if (isStaleEvent(node)) {
                log.debug("[opencode-server] 丢弃会话 {} 的陈旧重放事件: seq={}, type={}",
                        context.sessionId(), node.path("durable").path("seq").asLong(-1L),
                        node.path("type").asText(""));
                return;
            }
            if (checkRunLimits()) {
                return;
            }
            String type = canonicalType(node.path("type").asText(""));
            JsonNode data = node.path("data");
            long seq = node.path("durable").path("seq").asLong(-1L);
            if (seq > 0) {
                SESSION_CURSORS.merge(context.sessionId(), seq, Math::max);
            }
            switch (type) {
                case EVENT_TEXT_STARTED -> onTextStarted(data, textSegments);
                case EVENT_TEXT_DELTA -> onTextDelta(data, AgentStreamEvent.Type.REASONING_DELTA, textSegments);
                case EVENT_TEXT_ENDED -> onTextEnded(data, AgentStreamEvent.Type.REASONING_DELTA, textSegments);
                case EVENT_REASONING_DELTA -> onTextDelta(data, AgentStreamEvent.Type.THINKING_DELTA, reasoningSegments);
                case EVENT_REASONING_ENDED -> onTextEnded(data, AgentStreamEvent.Type.THINKING_DELTA, reasoningSegments);
                case EVENT_TOOL_INPUT_STARTED -> onToolInputStarted(data);
                case EVENT_TOOL_CALLED -> onToolCalled(data);
                case EVENT_TOOL_SUCCESS -> onToolResult(data, null);
                case EVENT_TOOL_FAILED -> onToolResult(data, errorText(data.path("error")));
                case EVENT_SHELL_STARTED -> onShellStarted(data);
                case EVENT_SHELL_ENDED -> onShellEnded(data);
                case EVENT_STEP_STARTED -> onStepStarted();
                case EVENT_STEP_ENDED -> onStepEnded(data);
                case EVENT_STEP_FAILED -> onStepFailed(data);
                case EVENT_EXECUTION_STARTED -> executionStarted = true;
                case EVENT_EXECUTION_SUCCEEDED -> complete();
                case EVENT_EXECUTION_FAILED -> fail(new IllegalStateException(errorText(data.path("error"))));
                case EVENT_EXECUTION_INTERRUPTED -> {
                    finishReason = data.path("reason").asText("interrupted");
                    complete();
                }
                case EVENT_USAGE_UPDATED -> onUsageUpdated(data);
                case EVENT_RETRY_SCHEDULED -> log.warn("[opencode-server] 会话 {} 第 {} 次重试（{}ms 后）: {}",
                        context.sessionId(), data.path("attempt").asInt(0), data.path("at").asLong(0L),
                        errorText(data.path("error")));
                case EVENT_SESSION_ERROR -> fail(new IllegalStateException(errorText(data.path("error"))));
                case EVENT_SESSION_IDLE -> complete();
                case EVENT_PERMISSION_ASKED -> onPermissionAsked(data);
                case EVENT_QUESTION_ASKED -> onQuestionAsked(data);
                case EVENT_FORM_CREATED -> onFormCreated(data.path("form"));
                case EVENT_FORM_CANCELLED -> {
                    String formId = data.path("id").asText("");
                    log.info("[opencode-server] 表单 {} 已被取消", formId);
                    pendingFormFields.remove(formId);
                    pendingQuestionIds.remove(formId);
                }
                default -> log.trace("[opencode-server] 未处理事件: {}", type);
            }
        }

        /**
         * 是否为本轮开始之前的陈旧重放事件。
         *
         * <p>会话级流以 {@code after=游标} 续播，若游标因故偏小（进程重启后缓存丢失、历史
         * 分页截断、取失败回退 0 等），上一轮的持久事件会被整体重放；其中
         * {@code text.ended}/{@code execution.succeeded} 一旦被当作本轮事件消费，本轮会在
         * 真实执行结束前被提前收尾。这里在事件入口统一设卡：带 {@code durable.seq} 的事件
         * 凡不晚于本轮起始游标即丢弃；无序号的事件用 {@code data.timestamp} 兜底（早于本轮
         * 订阅时刻减宽限即丢弃）；两者都没有的视为活体事件放行。</p>
         *
         * @param node 事件 JSON
         * @return 是否应丢弃
         */
        private boolean isStaleEvent(JsonNode node) {
            long seq = node.path("durable").path("seq").asLong(-1L);
            if (seq >= 0L) {
                return seq <= turnStartCursor;
            }
            long timestamp = node.path("data").path("timestamp").asLong(-1L);
            if (timestamp > 0L && timestamp < 1_000_000_000_000L) {
                // 秒级时间戳兜底归一为毫秒，避免单位误判把本轮事件全部误杀
                timestamp *= 1000L;
            }
            return timestamp > 0L && turnStartMillis > 0L
                    && timestamp < turnStartMillis - STALE_EVENT_SLACK_MILLIS;
        }

        /**
         * 把 1.19.x / 2.x 的事件名归一化成同一套常量。
         *
         * @param type 原始事件名
         * @return 归一化事件名
         */
        private String canonicalType(String type) {
            if (StringUtils.isEmpty(type)) {
                return "";
            }
            if (type.startsWith(LEGACY_EVENT_PREFIX)) {
                return EVENT_PREFIX + type.substring(LEGACY_EVENT_PREFIX.length());
            }
            if (LEGACY_EVENT_PERMISSION_ASKED.equals(type)) {
                return EVENT_PERMISSION_ASKED;
            }
            if (LEGACY_EVENT_QUESTION_ASKED.equals(type)) {
                return EVENT_QUESTION_ASKED;
            }
            return type;
        }

        /**
         * 发送文本增量。
         *
         * @param type  事件类型
         * @param delta 片段
         */
        private void emitDelta(AgentStreamEvent.Type type, String delta) {
            if (StringUtils.isEmpty(delta)) {
                return;
            }
            // 内容护栏：流式输出边界尽力检查（跨片段拼接可能漏检，同步聚合出口会兜底复检）
            String guarded = guardModelOutput(delta);
            if (StringUtils.isEmpty(guarded)) {
                return;
            }
            sink.next(AgentStreamEvent.builder()
                    .type(type)
                    .agentId(agentId())
                    .delta(guarded)
                    .timestamp(System.currentTimeMillis())
                    .build());
        }

        /**
         * 处理正文/思考增量事件。
         *
         * @param data     事件数据
         * @param type     下发的事件类型
         * @param segments 片段投递状态
         */
        private void onTextDelta(JsonNode data, AgentStreamEvent.Type type, Map<String, TextSegment> segments) {
            String delta = data.path("delta").asText("");
            if (StringUtils.isEmpty(delta)) {
                return;
            }
            TextSegment segment = segments.computeIfAbsent(segmentKey(data), key -> new TextSegment());
            if (type != AgentStreamEvent.Type.REASONING_DELTA) {
                // 思考片段保持原有语义（不参与正文排序闸门）。
                if (segment.acceptDelta(delta)) {
                    emitDelta(type, delta);
                }
                return;
            }
            String key = segmentKey(data);
            synchronized (textOrderLock) {
                if (activeTextKey == null) {
                    activeTextKey = key;
                }
                if (key.equals(activeTextKey)) {
                    if (segment.acceptDelta(delta)) {
                        emitDelta(type, delta);
                    }
                } else if (segmentOrder(key) > segmentOrder(activeTextKey)) {
                    // 后序分段先到：缓冲，等当前分段结束后再按序号补发。
                    deferredTextDeltas.computeIfAbsent(key, ignored -> new ArrayList<>()).add(delta);
                } else if (segment.acceptDelta(delta)) {
                    // 更早的分段迟到：已下发内容无法回退，直接补发保证不丢字。
                    emitDelta(type, delta);
                }
            }
        }

        /**
         * 正文/思考分段键。
         *
         * <p>1.19.x 用 {@code textID}；2.x 改用 {@code assistantMessageID + ordinal}。
         * 两者都取不到时退回空键（整轮一段），保证补齐逻辑不会把不同段落串在一起。</p>
         *
         * @param data 事件数据
         * @return 分段键
         */
        private String segmentKey(JsonNode data) {
            String textId = data.path("textID").asText("");
            if (!textId.isBlank()) {
                return textId;
            }
            String messageId = data.path("assistantMessageID").asText("");
            if (messageId.isBlank()) {
                return "";
            }
            return messageId + "#" + data.path("ordinal").asInt(0);
        }

        /**
         * 处理正文/思考结束事件：以完整文本补齐尚未下发的余量，已下发部分不重复。
         *
         * <p>opencode 的 {@code text.delta} 为非持久事件，重连或非流式上游只会下发
         * {@code text.ended}，仅靠增量会整轮无正文；反过来 {@code text.ended} 也可能
         * 先于增量到达，此时后续增量是重放，必须丢弃而不是再拼一遍。</p>
         *
         * @param data     事件数据
         * @param type     下发的事件类型
         * @param segments 片段投递状态
         */
        private void onTextEnded(JsonNode data, AgentStreamEvent.Type type, Map<String, TextSegment> segments) {
            String key = segmentKey(data);
            TextSegment segment = segments.computeIfAbsent(key, ignored -> new TextSegment());
            String full = data.path("text").asText("");
            if (type != AgentStreamEvent.Type.REASONING_DELTA) {
                String remainder = segment.acceptFull(full);
                if (!remainder.isEmpty()) {
                    emitDelta(type, remainder);
                }
                return;
            }
            synchronized (textOrderLock) {
                if (key.equals(activeTextKey)) {
                    String remainder = segment.acceptFull(full);
                    if (!remainder.isEmpty()) {
                        emitDelta(type, remainder);
                    }
                    advanceTextSegment(type);
                } else {
                    // 结束文本是权威：以完整文本为准，等轮到时一次补发。
                    segment.acceptFull(full);
                    deferredTextDeltas.remove(key);
                    deferredTextFull.put(key, full);
                }
            }
        }

        /**
         * 轮末兜底：把仍缓冲的后续分段按序号补发（防止只到 text-1、text-0 缺失而卡字）。
         */
        private void flushDeferredText() {
            synchronized (textOrderLock) {
                while (!deferredTextFull.isEmpty() || !deferredTextDeltas.isEmpty()) {
                    String next = null;
                    int best = Integer.MAX_VALUE;
                    for (String key : deferredTextFull.keySet()) {
                        int order = segmentOrder(key);
                        if (order < best) {
                            best = order;
                            next = key;
                        }
                    }
                    for (String key : deferredTextDeltas.keySet()) {
                        int order = segmentOrder(key);
                        if (order < best) {
                            best = order;
                            next = key;
                        }
                    }
                    if (next == null) {
                        return;
                    }
                    String full = deferredTextFull.remove(next);
                    if (full != null) {
                        deferredTextDeltas.remove(next);
                        if (!full.isEmpty()) {
                            emitDelta(AgentStreamEvent.Type.REASONING_DELTA, full);
                        }
                    } else {
                        List<String> buffered = deferredTextDeltas.remove(next);
                        if (buffered != null) {
                            for (String delta : buffered) {
                                emitDelta(AgentStreamEvent.Type.REASONING_DELTA, delta);
                            }
                        }
                    }
                }
            }
        }

        /**
         * 正文分段序号：{@code text-3} / {@code msg#3} 取尾部数字，取不到按 0。
         *
         * @param key 分段键
         * @return 序号
         */
        private static int segmentOrder(String key) {
            if (StringUtils.isEmpty(key)) {
                return 0;
            }
            int end = key.length();
            int start = end;
            while (start > 0 && Character.isDigit(key.charAt(start - 1))) {
                start--;
            }
            if (start == end || end - start > 6) {
                return 0;
            }
            try {
                return Integer.parseInt(key.substring(start, end));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }

        /**
         * 当前正文分段结束后，按序号补发下一个分段（轮末也由它兜底刷新）。
         *
         * @param type 下发事件类型
         */
        private void advanceTextSegment(AgentStreamEvent.Type type) {
            activeTextKey = null;
            String next = null;
            int best = Integer.MAX_VALUE;
            for (String key : deferredTextFull.keySet()) {
                int order = segmentOrder(key);
                if (order < best) {
                    best = order;
                    next = key;
                }
            }
            for (String key : deferredTextDeltas.keySet()) {
                int order = segmentOrder(key);
                if (order < best) {
                    best = order;
                    next = key;
                }
            }
            if (next == null) {
                return;
            }
            activeTextKey = next;
            String full = deferredTextFull.remove(next);
            if (full != null) {
                deferredTextDeltas.remove(next);
                if (!full.isEmpty()) {
                    emitDelta(type, full);
                }
                return;
            }
            List<String> buffered = deferredTextDeltas.remove(next);
            if (buffered == null) {
                return;
            }
            TextSegment segment = textSegments.computeIfAbsent(next, ignored -> new TextSegment());
            for (String delta : buffered) {
                if (segment.acceptDelta(delta)) {
                    emitDelta(type, delta);
                }
            }
        }

        /**
         * 同一 {@code textID} 会在下一条消息里复用：新片段开始时重置投递状态。
         *
         * @param data     事件数据
         * @param segments 片段投递状态
         */
        private void onTextStarted(JsonNode data, Map<String, TextSegment> segments) {
            TextSegment segment = segments.get(segmentKey(data));
            if (segment != null) {
                segment.restart();
            }
        }

        /**
         * 单个正文/思考片段的投递状态。
         *
         * <p>结束文本一旦到达即成为权威：与已下发内容重叠的增量属于重放。判定用
         * 「内容是否已被下发」，而不是事件先后顺序——实测两者顺序并不稳定
         * （durable 批次先回放、实时增量后到）。</p>
         */
        private static final class TextSegment {

            /** 已下发到下游的文本。 */
            private final StringBuilder pushed = new StringBuilder();

            /** 结束事件给出的完整文本；未结束时为 null。 */
            private String complete;

            /**
             * 记录一个增量是否应当下发。
             *
             * @param delta 增量
             * @return true 表示需要下发
             */
            private synchronized boolean acceptDelta(String delta) {
                if (complete != null) {
                    int at = complete.indexOf(delta);
                    if (at >= 0 && at + delta.length() <= pushed.length()) {
                        return false;
                    }
                }
                pushed.append(delta);
                return true;
            }

            /**
             * 接收完整文本并返回尚未下发的余量。
             *
             * @param full 完整文本
             * @return 需要补发的余量，可能为空
             */
            private synchronized String acceptFull(String full) {
                int from = Math.min(pushed.length(), full.length());
                String remainder = full.length() > from ? full.substring(from) : "";
                pushed.setLength(0);
                pushed.append(full);
                complete = full;
                return remainder;
            }

            /** 下一条消息复用同一片段标识时重置状态。 */
            private synchronized void restart() {
                pushed.setLength(0);
                complete = null;
            }
        }

        /**
         * 工具入参开始：2.x 只在此时携带工具名，先记下来供后续事件配对。
         *
         * @param data 事件数据
         */
        private void onToolInputStarted(JsonNode data) {
            String callId = callIdOf(data);
            String name = data.path("name").asText("");
            if (!callId.isBlank() && !name.isBlank()) {
                toolNames.put(callId, name);
            }
        }

        /**
         * 工具调用开始。
         *
         * @param data 事件数据
         */
        private void onToolCalled(JsonNode data) {
            tracker.recordToolCall();
            String tool = toolNameOf(data);
            String input = truncate(text(data.path("input")));
            AgentLoopGuard guard = loopGuard;
            if (guard != null && guard.recordToolCall(tool, input)) {
                log.warn("[opencode-server] {}，已请求中断", guard.describe());
                requestInterrupt(context);
            }
            String spanId = AgentTrace.newSpanId(agentId(), "tool", toolSeq.incrementAndGet());
            long startAt = System.currentTimeMillis();
            toolSpans.put(toolKey(data, tool), new ToolSpan(startAt, spanId));
            sink.next(AgentStreamEvent.builder()
                    .type(AgentStreamEvent.Type.TOOL_START)
                    .agentId(agentId())
                    .toolName(tool)
                    .toolInput(input)
                    .timestamp(startAt)
                    .build());
            sink.next(AgentStreamEvent.trace(AgentTrace.builder()
                    .kind(AgentTrace.KIND_TOOL_CALL)
                    .agentId(agentId())
                    .spanId(spanId)
                    .toolName(tool)
                    .text("调用工具: " + tool)
                    .timestamp(startAt)
                    .build()));
        }

        /**
         * 工具调用结果。
         *
         * @param data  事件数据
         * @param error 错误信息；非空表示失败
         */
        private void onToolResult(JsonNode data, String error) {
            String toolName = toolNameOf(data);
            String output = error != null ? truncate(error) : truncate(toolContent(data));
            // 内容护栏：工具返回边界（注入摘除 / 隐私与凭据脱敏）
            output = guardToolResult(toolName, output);
            ToolSpan span = toolSpans.remove(toolKey(data, toolName));
            toolNames.remove(callIdOf(data));
            sink.next(AgentStreamEvent.builder()
                    .type(AgentStreamEvent.Type.TOOL_RESULT)
                    .agentId(agentId())
                    .toolName(toolName)
                    .toolOutput(output)
                    .timestamp(System.currentTimeMillis())
                    .build());
            // 结束行同时带上开始时刻：同一行即可算出耗时，落库与刷新回放都不必跨行配对。
            sink.next(AgentStreamEvent.trace(AgentTrace.spanEnd(
                    AgentTrace.KIND_TOOL_RESULT, agentId(),
                    span == null ? null : span.spanId(), toolName, output,
                    span == null ? 0L : span.startAt())));
        }

        /**
         * 解析工具调用 ID。
         *
         * <p>1.19.x 用 {@code callID}/{@code callId}，2.x 用 {@code id}。</p>
         *
         * @param data 事件数据
         * @return 调用 ID；缺失返回空串
         */
        private String callIdOf(JsonNode data) {
            String callId = data.path("callID").asText("");
            if (callId.isBlank()) {
                callId = data.path("callId").asText("");
            }
            if (callId.isBlank()) {
                callId = data.path("id").asText("");
            }
            return callId;
        }

        /**
         * 工具调用键：优先调用 ID，否则退回工具名。
         *
         * @param data     事件数据
         * @param toolName 工具名
         * @return 配对键
         */
        private String toolKey(JsonNode data, String toolName) {
            String callId = callIdOf(data);
            return callId.isBlank() ? toolName : callId;
        }

        /**
         * 解析工具名。
         *
         * <p>1.19.x 的结果事件只带 {@code callID}；2.x 的 {@code tool.called/success}
         * 连名字都没有，只有 {@code tool.input.started} 带 {@code name}，因此先查登记表，
         * 再退回事件自带的 {@code tool}/{@code name}。</p>
         *
         * @param data 事件数据
         * @return 工具名
         */
        private String toolNameOf(JsonNode data) {
            String callId = callIdOf(data);
            if (!callId.isBlank()) {
                String known = toolNames.get(callId);
                if (StringUtils.isNotBlank(known)) {
                    return known;
                }
            }
            String tool = data.path("tool").asText("");
            if (!tool.isBlank()) {
                return tool;
            }
            String name = data.path("name").asText("");
            return name.isBlank() ? "tool" : name;
        }

        /**
         * shell 命令开始（映射为工具开始）。
         *
         * @param data 事件数据
         */
        private void onShellStarted(JsonNode data) {
            tracker.recordToolCall();
            JsonNode shell = data.path("shell");
            String command = truncate(shell.path("command").asText(data.path("command").asText("")));
            String spanId = AgentTrace.newSpanId(agentId(), "shell", toolSeq.incrementAndGet());
            long startAt = System.currentTimeMillis();
            toolSpans.put(shellKey(data), new ToolSpan(startAt, spanId));
            sink.next(AgentStreamEvent.builder()
                    .type(AgentStreamEvent.Type.TOOL_START)
                    .agentId(agentId())
                    .toolName("bash")
                    .toolInput(command)
                    .timestamp(startAt)
                    .build());
            sink.next(AgentStreamEvent.trace(AgentTrace.builder()
                    .kind(AgentTrace.KIND_TOOL_CALL)
                    .agentId(agentId())
                    .spanId(spanId)
                    .toolName("bash")
                    .text("调用工具: bash")
                    .timestamp(startAt)
                    .build()));
        }

        /**
         * shell 命令结束（映射为工具结果）。
         *
         * @param data 事件数据
         */
        private void onShellEnded(JsonNode data) {
            JsonNode outputNode = data.path("output");
            String output = truncate(outputNode.isObject()
                    ? outputNode.path("output").asText(outputNode.toString())
                    : outputNode.asText(""));
            ToolSpan span = toolSpans.remove(shellKey(data));
            sink.next(AgentStreamEvent.builder()
                    .type(AgentStreamEvent.Type.TOOL_RESULT)
                    .agentId(agentId())
                    .toolName("bash")
                    .toolOutput(output)
                    .timestamp(System.currentTimeMillis())
                    .build());
            sink.next(AgentStreamEvent.trace(AgentTrace.spanEnd(
                    AgentTrace.KIND_TOOL_RESULT, agentId(),
                    span == null ? null : span.spanId(), "bash", output,
                    span == null ? 0L : span.startAt())));
        }

        /**
         * shell 事件配对键：2.x 的终态事件只带 {@code shell.id}。
         *
         * @param data 事件数据
         * @return 配对键
         */
        private String shellKey(JsonNode data) {
            String shellId = data.path("shell").path("id").asText("");
            if (!shellId.isBlank()) {
                return shellId;
            }
            return toolKey(data, "bash");
        }

        /**
         * 单步开始：按 {@code maxToolIterations} 做看门狗。
         */
        private void onStepStarted() {
            int count = steps.incrementAndGet();
            if (maxSteps > 0 && count > maxSteps) {
                log.info("[opencode-server] 达到 maxToolIterations={}，请求中断会话 {}", maxSteps,
                        context.sessionId());
                requestInterrupt(context);
            }
        }

        /**
         * 单步结束：聚合 token 与费用。
         *
         * <p>1.19.x 没有会话级终态，只能靠「finish 不是 tool-calls」判定本轮结束；
         * 2.x 有 {@code session.execution.succeeded/failed/interrupted}，终态以它为准，
         * 这里只做聚合，避免早于 usage 事件收流。</p>
         *
         * @param data 事件数据
         */
        private void onStepEnded(JsonNode data) {
            JsonNode tokens = data.path("tokens");
            long stepInput = tokens.path("input").asLong(0L);
            long stepOutput = tokens.path("output").asLong(0L);
            if (stepInput > 0L || stepOutput > 0L) {
                stepTokensSeen = true;
            }
            inputTokens += stepInput;
            outputTokens += stepOutput;
            reasoningTokens += tokens.path("reasoning").asLong(0L);
            cacheTokens += tokens.path("cache").path("read").asLong(0L);
            BigDecimal stepCost = BigDecimal.valueOf(data.path("cost").asDouble(0D));
            cost = cost.add(stepCost);
            // 预算记账：token 按步累计；费用按 opencode 的美元成本换算成微单位（1e-6 美元）
            tracker.recordTokens(stepInput, stepOutput);
            tracker.recordCost(stepCost.movePointRight(6).longValue());
            finishReason = data.path("finish").asText(finishReason);
            if (context.v2()) {
                return;
            }
            if (!FINISH_TOOL_CALLS.equals(data.path("finish").asText(""))) {
                complete();
            }
        }

        /**
         * 会话用量更新（2.x 的会话累计值）。
         *
         * <p>{@code session.step.ended} 已经给出按步 token 时以它为准；只有在完全没有
         * 步级 token（个别上游不回报）时才退回会话累计值，并减掉本轮开始前的基线。</p>
         *
         * @param data 事件数据
         */
        private void onUsageUpdated(JsonNode data) {
            usageSeen = true;
            if (stepTokensSeen) {
                return;
            }
            SessionUsage base = usageAtStart;
            if (base == null) {
                // 没有基线就分不清本轮与会话历史，宁可只记 finish 原因，也不虚报用量
                log.debug("[opencode-server] 会话 {} 缺少用量基线，跳过累计用量回填",
                        context.sessionId());
                return;
            }
            JsonNode tokens = data.path("tokens");
            inputTokens = Math.max(0L, tokens.path("input").asLong(0L) - base.inputTokens());
            outputTokens = Math.max(0L, tokens.path("output").asLong(0L) - base.outputTokens());
            reasoningTokens = Math.max(0L, tokens.path("reasoning").asLong(0L) - base.reasoningTokens());
            cacheTokens = Math.max(0L, tokens.path("cache").path("read").asLong(0L) - base.cacheTokens());
            BigDecimal total = BigDecimal.valueOf(data.path("cost").asDouble(0D));
            BigDecimal delta = total.subtract(base.cost());
            cost = delta.signum() > 0 ? delta : BigDecimal.ZERO;
        }

        /**
         * 单步失败。
         *
         * @param data 事件数据
         */
        private void onStepFailed(JsonNode data) {
            fail(new IllegalStateException(errorText(data.path("error"))));
        }

        /**
         * 提问询问：翻译为 QUESTION_REQUEST 并暂停本轮，等待 {@link #answerQuestion} 回传答案。
         *
         * @param data 事件数据
         */
        private void onQuestionAsked(JsonNode data) {
            String requestId = data.path("id").asText("");
            if (requestId.isBlank()) {
                log.warn("[opencode-server] 收到缺少请求 ID 的 question.v2.asked，已忽略");
                return;
            }
            List<AgentQuestion> questions = new ArrayList<>();
            List<String> questionIds = new ArrayList<>();
            JsonNode items = data.path("questions");
            int index = 0;
            if (items.isArray()) {
                for (JsonNode item : items) {
                    String questionId = requestId + "#" + index;
                    questionIds.add(questionId);
                    List<String> options = new ArrayList<>();
                    JsonNode optionNodes = item.path("options");
                    if (optionNodes.isArray()) {
                        for (JsonNode option : optionNodes) {
                            String label = option.path("label").asText("");
                            if (!label.isBlank()) {
                                options.add(label);
                            }
                        }
                    }
                    questions.add(AgentQuestion.builder()
                            .id(questionId)
                            .header(item.path("header").asText(""))
                            .question(item.path("question").asText(""))
                            .options(options)
                            .multiple(item.path("multiple").asBoolean(false))
                            .custom(item.path("custom").asBoolean(true))
                            .build());
                    index++;
                }
            }
            pendingQuestionIds.put(requestId, questionIds);
            sink.next(AgentStreamEvent.questionRequest(agentId(), requestId, questions));
            pause();
        }

        /**
         * 表单询问：翻译为 QUESTION_REQUEST 并暂停本轮，等待 {@link #answerQuestion} 回传答案。
         *
         * <p>2.x 把结构化提问改成了表单：一个表单可含多个字段，答案按键值回传。这里把每个
         * 可回答字段映射成一个 {@link AgentQuestion}，并把字段定义按顺序存入
         * {@link #pendingFormFields}，供回传时还原成表单要求的 JSON 类型。</p>
         *
         * @param form {@code form.created} 里的 {@code data.form}
         */
        private void onFormCreated(JsonNode form) {
            if (form == null || form.isMissingNode() || form.isNull()) {
                log.warn("[opencode-server] 收到缺少 form 的 form.created，已忽略");
                return;
            }
            String formId = form.path("id").asText("");
            if (formId.isBlank()) {
                log.warn("[opencode-server] 收到缺少 ID 的 form.created，已忽略");
                return;
            }
            String sessionID = form.path("sessionID").asText("");
            if (!sessionID.isBlank() && !context.sessionId().equals(sessionID)) {
                return;
            }
            String formTitle = form.path("title").asText("");
            List<AgentQuestion> questions = new ArrayList<>();
            List<String> questionIds = new ArrayList<>();
            List<FormField> fields = new ArrayList<>();
            JsonNode items = form.path("fields");
            int index = 0;
            if (items.isArray()) {
                for (JsonNode item : items) {
                    int ordinal = index++;
                    String key = item.path("key").asText("");
                    String type = item.path("type").asText("");
                    if (key.isBlank() || type.isBlank()) {
                        continue;
                    }
                    if (item.path("hidden").asBoolean(false)) {
                        continue;
                    }
                    if (FormField.TYPE_EXTERNAL.equals(type)) {
                        log.warn("[opencode-server] 表单 {} 的字段 {} 是 external 类型（由外部页面处理），"
                                + "本轮无法回答，已跳过", formId, key);
                        continue;
                    }
                    List<String> options = new ArrayList<>();
                    JsonNode optionNodes = item.path("options");
                    if (optionNodes.isArray()) {
                        for (JsonNode option : optionNodes) {
                            // 回传的是 option.value，界面展示 label
                            String value = option.path("value").asText("");
                            String label = option.path("label").asText("");
                            String answer = value.isBlank() ? label : value;
                            if (!answer.isBlank()) {
                                options.add(answer);
                            }
                        }
                    }
                    if (FormField.TYPE_BOOLEAN.equals(type)) {
                        options.add(FormField.VALUE_TRUE);
                        options.add(FormField.VALUE_FALSE);
                    }
                    String title = item.path("title").asText("");
                    String questionId = formId + "#" + ordinal;
                    questionIds.add(questionId);
                    fields.add(new FormField(key, type, title));
                    questions.add(AgentQuestion.builder()
                            .id(questionId)
                            .header(formTitle)
                            .question(title.isBlank() ? key : title)
                            .options(options)
                            .multiple(FormField.TYPE_MULTISELECT.equals(type))
                            .custom(item.path("custom").asBoolean(options.isEmpty()))
                            .build());
                }
            }
            if (questions.isEmpty()) {
                log.warn("[opencode-server] 表单 {} 没有可回答的字段，无法生成提问", formId);
                return;
            }
            pendingFormFields.put(formId, fields);
            pendingQuestionIds.put(formId, questionIds);
            sink.next(AgentStreamEvent.questionRequest(agentId(), formId, questions));
            pause();
        }

        /**
         * 权限询问：先执行 shell 禁令；配置决策模型时执行审批裁决，其余转人工审批。
         *
         * @param data 事件数据
         */
        private void onPermissionAsked(JsonNode data) {
            String requestId = data.path("id").asText("");
            String action = data.path("action").asText("");
            if (!shellAllowed && isShellAction(action)) {
                log.info("[opencode-server] 非管理员账号禁止 shell，自动拒绝权限请求 {}（action={}）",
                        requestId, action);
                rejectPermission(requestId, "非管理员账号禁止执行 shell 命令");
                return;
            }
            String resources = rawResources(data.path("resources"));
            String riskLevel = ToolRiskPolicy.classify(action, resources);
            AgentRiskAdjudicator adjudicator = riskAdjudicator();
            if (adjudicator != null) {
                try {
                    AgentRiskDecision decision = adjudicator.adjudicate(
                            new AgentRiskRequest(agentId(), sessionId, action, resources, riskLevel, null));
                    if (decision != null && decision.verdict() == AgentRiskDecision.Verdict.DENY) {
                        rejectPermission(requestId, decision.reason());
                        return;
                    }
                    if (decision != null && decision.verdict() == AgentRiskDecision.Verdict.ALLOW
                            && (!ToolRiskPolicy.RISK_HIGH.equals(riskLevel)
                                || decisionConfig().enabled() && decisionConfig().riskAssessment()
                                    && decisionConfig().autoApproveHighRisk())
                            && !ToolRiskPolicy.isDangerous(riskLevel)) {
                        Map<String, Object> body = permissionReplyBody(context.profile(), PERMISSION_ONCE,
                                decision.reason());
                        context.client().postNoContent(SESSION_PATH + "/" + context.sessionId()
                                + "/permission/" + requestId + "/reply", body);
                        return;
                    }
                } catch (Exception e) {
                    log.warn("[opencode-server] 决策审批失败，转人工确认 request={} : {}", requestId, e.getMessage());
                }
            }
            List<ConfirmationItem> items = List.of(ConfirmationItem.builder()
                    .toolCallId(requestId)
                    .toolName(action)
                    .title("需要确认：" + action)
                    .description(truncate(resources))
                    .riskLevel(riskLevel)
                    .build());
            nativeRuntime.pendingPermissions.add(requestId);
            sink.next(AgentStreamEvent.confirmationRequest(agentId(), requestId, items));
            pause();
        }

        /**
         * 自动拒绝权限请求。
         *
         * @param requestId 权限请求 ID
         * @param message   拒绝原因
         */
        private void rejectPermission(String requestId, String message) {
            Map<String, Object> body = permissionReplyBody(context.profile(), PERMISSION_REJECT, message);
            try {
                context.client().postNoContent(SESSION_PATH + "/" + context.sessionId()
                        + "/permission/" + requestId + "/reply", body);
            } catch (Exception e) {
                log.warn("[opencode-server] 自动拒绝权限请求 {} 失败: {}", requestId, e.getMessage());
            }
        }

        /**
         * 判断权限动作是否为 shell。
         *
         * @param action 权限动作
         * @return 是否 shell
         */
        private boolean isShellAction(String action) {
            String value = action == null ? "" : action.toLowerCase();
            return value.contains("bash") || value.contains("shell") || value.contains("command");
        }

        /**
         * 权限资源摘要（截断版，用于确认卡片描述）。
         *
         * @param resources 资源数组节点
         * @return 摘要文本
         */
        private String describeResources(JsonNode resources) {
            return truncate(rawResources(resources));
        }

        /**
         * 权限资源完整摘要（不截断；风险分级需要看到完整命令行/路径）。
         *
         * @param resources 资源数组节点
         * @return 摘要文本
         */
        private String rawResources(JsonNode resources) {
            if (!resources.isArray()) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            int index = 0;
            for (JsonNode item : resources) {
                if (index > 0) {
                    sb.append(", ");
                }
                sb.append(item.asText(""));
                index++;
            }
            return sb.toString();
        }

        /**
         * 汇总工具结果文本。
         *
         * @param data 事件数据
         * @return 结果文本
         */
        private String toolContent(JsonNode data) {
            JsonNode structured = data.path("structured");
            if (!structured.isMissingNode() && !structured.isNull()) {
                return text(structured);
            }
            JsonNode result = data.path("result");
            if (!result.isMissingNode() && !result.isNull()) {
                return text(result);
            }
            StringBuilder sb = new StringBuilder();
            JsonNode content = data.path("content");
            if (content.isArray()) {
                for (JsonNode item : content) {
                    String part = item.path("text").asText("");
                    if (!part.isBlank()) {
                        sb.append(part);
                    }
                }
            }
            return sb.toString();
        }

        /**
         * 节点转文本。
         *
         * @param node 节点
         * @return 文本
         */
        private String text(JsonNode node) {
            if (node == null || node.isMissingNode() || node.isNull()) {
                return "";
            }
            return node.isTextual() ? node.asText() : node.toString();
        }

        /**
         * 提取错误文本。
         *
         * @param error 错误节点
         * @return 错误文本
         */
        private String errorText(JsonNode error) {
            if (error == null || error.isMissingNode() || error.isNull()) {
                return "未知错误";
            }
            if (error.isTextual()) {
                return error.asText();
            }
            JsonNode message = error.path("message");
            if (message.isTextual()) {
                return message.asText();
            }
            return error.toString();
        }

        /**
         * 构造聚合用量。
         *
         * @return 用量
         */
        private AiUsage buildUsage() {
            if (context.v2() && !usageSeen && !stepTokensSeen) {
                log.warn("[opencode-server] 会话 {} 本轮没有收到任何用量事件，用量按 0 上报",
                        context.sessionId());
            }
            long total = inputTokens + outputTokens;
            ModelRef ref = resolveModelRef();
            return AiUsage.builder()
                    .inputTokens((int) inputTokens)
                    .outputTokens((int) outputTokens)
                    .totalTokens((int) total)
                    .reasoningTokens((int) reasoningTokens)
                    .cacheTokens((int) cacheTokens)
                    .totalCost(cost.signum() > 0 ? cost : null)
                    .model(ref == null ? model : ref.id())
                    .provider(ref == null ? null : ref.providerID())
                    .finishReason(finishReason)
                    .startTime(startTime)
                    .durationMillis(System.currentTimeMillis() - startTime)
                    .build();
        }
    }
}
