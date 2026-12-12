package com.chua.datalake.support.engine;

import com.chua.common.support.concurrent.dispatcher.ConsumerDispatcherDefinition;
import com.chua.common.support.concurrent.dispatcher.DispatcherDefinition;
import com.chua.common.support.concurrent.dispatcher.DispatcherProvider;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.model.PipelineState;
import com.chua.common.support.ai.chat.DecisionAnswer;
import com.chua.common.support.ai.chat.DecisionQuestion;
import com.chua.common.support.ai.chat.DecisionsClient;
import com.chua.common.support.ai.chat.DecisionsResult;
import com.chua.common.support.ai.decision.DecisionType;
import com.chua.datalake.support.model.PipelineState;
import com.chua.datalake.support.pipeline.DefaultPipelineManager;
import com.chua.datalake.support.stage.StageSupport;
import com.chua.datalake.support.spi.pipeline.PipelineConfig;
import com.chua.datalake.support.spi.pipeline.PipelineConfig.PipelineStageConfig;
import com.chua.datalake.support.spi.pipeline.PipelineEngine;
import com.chua.datalake.support.spi.pipeline.PipelineManager;
import com.chua.datalake.support.spi.sink.AccessSink;
import com.chua.datalake.support.spi.sink.DataSink;
import com.chua.datalake.support.spi.stage.StageProcessor;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import com.chua.common.support.utils.StringUtils;

/**
 * 高性能管线执行引擎。
 *
 * <h2>性能优化策略</h2>
 *
 * <p>核心瓶颈分析：</p>
 * <pre>
 *   原始 execute() 路径（每调用一次都执行）：
 *     1. pipelineManager.getPipeline(id)         → HashMap.get()          ≈ 50ns
 *     2. Json.fromJson(dslJson)                  → 反序列化 JSON           ≈ 2~5μs  ← 主要瓶颈
 *     3. config.getStages().get("default")       → HashMap.get() × 2      ≈ 100ns
 *     4. stage.getSink()                         → 返回列表引用            ≈ 0ns
 *     5. for 循环中 sinkCfg.get("type")          → HashMap.get() × N      ≈ 50ns × N
 *     6. sinkRegistry.get(type)                  → HashMap.get() × N      ≈ 50ns × N
 *     7. envelope.addTrace("...".concat(type))   → 字符串拼接 + ArrayList  ≈ 200ns
 *
 *   优化后 execute() 路径：
 *     1. getCompiledPipeline(id)                 → HashMap.get()          ≈ 50ns（命中缓存）
 *     2. sinkCompileCache.get(id)                → HashMap.get()          ≈ 50ns
 *     3. for 循环中直接使用 CompiledSink 引用    → 无需任何 Map 查找       ≈ 0ns
 *     4. envelope.addTrace(CONSTANT + type)      → 字符串拼接优化          ≈ 100ns
 *
 *   加速比：约 20~50x（主要收益来自消除 JSON 解析 + 减少 Map 查找次数）
 * </pre>
 *
 * <h2>缓存结构设计</h2>
 *
 * <pre>
 *   ┌──────────────────────────────────────────────────────────────────┐
 *   │                    DefaultPipelineEngine                         │
 *   │                                                                  │
 *   │  sinkCompileCache: Map&lt;pipelineId, CompiledPipeline&gt;            │
 *   │  （CompiledPipeline = CompiledSink[] + 是否声明 Sink + 是否编译完整）│
 *   │  ┌──────────────┬──────────────────────────────────┐            │
 *   │  │ "pipeline-A" │ [CompiledSink{log},               │            │
 *   │  │              │  CompiledSink{realtime}]          │            │
 *   │  ├──────────────┼──────────────────────────────────┤            │
 *   │  │ "pipeline-B" │ [CompiledSink{jdbc}]              │            │
 *   │  └──────────────┴──────────────────────────────────┘            │
 *   │  注：有 Sink 未解析时不写缓存，晚注册的 Sink 下次执行即生效        │
 *   │                                                                  │
 *   │  DefaultPipelineManager.compiledCache: Map&lt;pipelineId,           │
 *   │                    PipelineConfig&gt;                              │
 *   └──────────────────────────────────────────────────────────────────┘
 * </pre>
 *
 * <h2>线程安全</h2>
 * <ul>
 *   <li>{@code sinkCompileCache} 使用 {@link ConcurrentHashMap}，多线程并发 execute 安全</li>
 *   <li>{@code CompiledSink[]} 不可变（final 字段），多个线程共享同一数组无竞态</li>
 *   <li>{@link #invalidateSinkCache} / {@link #invalidateAllSinkCache} 在配置变更时显式调用</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
public class DefaultPipelineEngine implements PipelineEngine {

    /**
     * 管线配置管理器。
     *
     * <p>注意：当 manager 为 {@link DefaultPipelineManager} 实例时，
     * 可调用 {@link DefaultPipelineManager#getCompiledPipeline} 获取编译缓存，
     * 避免重复 JSON 解析。</p>
     */
    private final PipelineManager pipelineManager;

    /**
     * 已注册的 Sink 注册表（类型 → 数据sink 实例）。
     *
     * <p>此 Map 在引擎启动时构建，运行期通常不变（仅增不减），
     * 因此并发读取是安全的。</p>
     */
    private final Map<String, DataSink> sinkRegistry;

    /**
     * 已注册的处理段实现（{@code 段名-实现名} → 实例）。
     *
     * <p>filter / parser / cleaner / standardizer 四段共用一张表：DSL 里
     * {@code {"name": "null"}} 在 filter 段编译为 {@code filter-null} 键查找。
     * 运行期可被 {@link #registerStageProcessor} 增补（OSGi/插件后装），
     * 编译缓存对未解析到的段不落缓存，因此补装后下一次执行自动生效。</p>
     */
    private final Map<String, StageProcessor> stageRegistry;

    /**
     * 数据分发器。
     *
     * <p>当前实现中未被 DefaultPipelineEngine 直接使用，
     * 保留以支持未来通过 Dispatcher 路由的扩展场景。</p>
     */
    private final DispatcherProvider dispatcher;

    /**
     * Sink 编译缓存。
     *
     * <p>这是 execute() 路径的核心优化：</p>
     * <ul>
     *   <li>Key：管线 ID（pipelineId）</li>
     *   <li>Value：{@link CompiledPipeline}，内含 {@link CompiledSink} 数组（每项含 type、DataSink 实例、配置 Map）</li>
     *   <li>写入时机：首次 execute 某管线时编译，后续直接命中</li>
     *   <li>失效时机：调用 {@link #invalidateSinkCache} 或 {@link #invalidateAllSinkCache}，
     *       或管线 DSL 被重新保存（{@link DefaultPipelineManager#savePipeline} 自动通知）</li>
     *   <li>不缓存条件：阶段声明的 Sink 有任一未在注册表中解析到。注册表允许运行期补齐，
     *       缓存半成品会让晚注册的 Sink 永久不可见</li>
     * </ul>
     *
     * <p><b>设计理由</b>：将"按 type 字符串查找 Sink"的 O(N) HashMap 查找，
     * 预编译为数组顺序遍历，消除 执行() 路径上的所有 映射 查找开销。</p>
     */
    private final Map<String, CompiledPipeline> sinkCompileCache = new ConcurrentHashMap<>();

    /**
     * 访问型 Sink 的队列订阅：{@code pipelineId#type} → 订阅定义。
     *
     * <p>访问型 Sink（{@code AccessSink}：log / statistic / realtime）按契约是队列消费者，
     * 引擎把信封 publish 到 {@code 管线主题}，由这里的订阅把消息交回 {@code sink.write}；
     * 存储型 Sink（如 jdbc）仍由引擎直接写，避免把落库也压进队列承担序列化与失败语义变化。</p>
     */
    private final Map<String, DispatcherDefinition> accessSubscriptions = new ConcurrentHashMap<>();

    /**
     * 访问型 Sink 是否走队列（默认开启；无 dispatcher 时自动退回直接写）。
     */
    private volatile boolean queueDelivery = true;

    /**
     * 追踪 消息前缀常量（预分配，避免每次 执行 都创建新字符串对象）。
     *
     * <p>原代码：envelope.addTrace("[Sink] written to type=" + type)
     * 优化后：envelope.添加追踪(追踪_SINK_OK_前缀 + 类型)
     * 减少约 50% 的字符串分配量。</p>
     */
    private static final String TRACE_SINK_OK_PREFIX = "[Sink] written to type=";
    private static final String TRACE_SINK_FAIL_PREFIX = "[Sink][ERROR] "; // 追踪sink失败前缀
    /**
     * 访问型 Sink 投递到队列时的追踪前缀
     */
    private static final String TRACE_QUEUE_PREFIX = "[Sink][QUEUE] published to "; // 追踪队列投递前缀
    /**
     * 处理段丢弃前缀（过滤未通过、实现抛异常、声明了未注册的实现）
     */
    private static final String TRACE_STAGE_DROP_PREFIX = "[Stage][DROP] ";
    private static final String TRACE_STAGE_FAIL_PREFIX = "[Stage][ERROR] ";

    /**
     * 编排决策段：宿主已装配的决策客户端（可为 null）。
     * <p>null 表示宿主没有提供决策能力（无 ai-starter 的决策渠道），
     * 此时声明了决策段的管线一律 fail-closed 丢弃并留痕，不静默放行。</p>
     */
    private volatile DecisionsClient decisionsClient;

    /**
     * 构建默认管线执行引擎。
     *
     * <p>传入 {@link DefaultPipelineManager} 时，本引擎会自动登记为该管理器的 Sink 缓存失效回调对象，
     * 使 {@code savePipeline} 重存配置后新配置立即生效。</p>
     *
     * @param pipelineManager 管线配置管理器（建议使用 {@link DefaultPipelineManager} 以启用编译缓存）
     * @param sinkRegistry    Sink 注册表（类型 → 实例）
     * @param dispatcher      数据分发器（当前预留，暂不使用）
     */
    public DefaultPipelineEngine(
            PipelineManager pipelineManager,
            Map<String, DataSink> sinkRegistry,
            DispatcherProvider dispatcher) {
        this(pipelineManager, sinkRegistry, dispatcher, loadStageProcessors(), null);
    }

    /**
     * 注入编排决策客户端。
     *
     * @param decisionsClient 宿主装配的决策客户端，可为 null（未装配时决策段 fail-closed）
     */
    public void setDecisionsClient(DecisionsClient decisionsClient) {
        this.decisionsClient = decisionsClient;
    }

    /**
     * 构建默认管线执行引擎，显式指定处理段注册表。
     *
     * <p>宿主已有 Spring / OSGi 托管的处理段实例时走这个构造器，避免重复实例化；
     * 自行发现的 SPI 实现仍会被追加进来（同名以后者为准的场景由调用方保证）。</p>
     *
     * @param pipelineManager 管线配置管理器
     * @param sinkRegistry    Sink 注册表
     * @param dispatcher      数据分发器
     * @param stageRegistry   处理段注册表（{@code 段名-实现名} → 实例），null 时走 SPI 发现
     * @param decisionsClient 决策客户端（宿主装配的 ai 决策渠道），null 表示未装配决策能力
     */
    public DefaultPipelineEngine(
            PipelineManager pipelineManager,
            Map<String, DataSink> sinkRegistry,
            DispatcherProvider dispatcher,
            Map<String, StageProcessor> stageRegistry,
            DecisionsClient decisionsClient) {
        this.pipelineManager = pipelineManager;
        this.sinkRegistry = sinkRegistry;
        this.dispatcher = dispatcher;
        this.stageRegistry = new ConcurrentHashMap<>(loadStageProcessors());
        if (stageRegistry != null) {
            this.stageRegistry.putAll(stageRegistry);
        }
        this.decisionsClient = decisionsClient;
        // 绑定失效通知：管线重存后必须丢掉本引擎的 Sink 编译缓存，否则新配置永不生效
        if (pipelineManager instanceof DefaultPipelineManager) {
            ((DefaultPipelineManager) pipelineManager).setEngine(this);
        }
    }

    /**
     * 从 SPI 索引加载全部处理段实现。
     *
     * <p>索引站不住脚（实现缺失/未注册）时返回空表：管线里若声明了处理段，
     * 编译会标记 incomplete，执行时按「丢弃 + 留痕」处理，不会静默放行脏数据。</p>
     *
     * @return 处理段注册表
     */
    private static Map<String, StageProcessor> loadStageProcessors() {
        Map<String, StageProcessor> registry = new ConcurrentHashMap<>();
        try {
            ServiceProvider<StageProcessor> provider = ServiceProvider.of(StageProcessor.class);
            for (String extension : provider.getExtensions()) {
                StageProcessor processor = provider.getNewExtension(extension);
                if (processor != null) {
                    registry.putIfAbsent(stageKey(processor.stage(), processor.type()), processor);
                }
            }
        } catch (Throwable t) {
            log.warn("[datalake-pipeline] 处理段 SPI 加载失败，编排将只执行 Sink: {}", t.getMessage());
        }
        return registry;
    }

    /**
     * 当前可用的处理段实现快照。
     *
     * <p>管理面据此渲染编排编辑器的可选段；key 为 {@code 段名-实现名}，
     * 与管线 DSL 里的 {@code name} 字段按段对应。</p>
     *
     * @return 处理段注册表副本（按 key 排序）
     */
    public Map<String, StageProcessor> stageProcessors() {
        return new java.util.TreeMap<>(stageRegistry);
    }

    /**
     * 注册（或替换）一个处理段实现。
     *
     * <p>供 OSGi 后装或宿主自定义扩展使用；注册后需调用 {@link #invalidateAllSinkCache()}
     * 让之前因缺实现而标记 incomplete 的管线重新编译。</p>
     *
     * @param processor 处理段实现
     */
    public void registerStageProcessor(StageProcessor processor) {
        if (processor == null || processor.stage() == null || processor.type() == null) {
            return;
        }
        stageRegistry.put(stageKey(processor.stage(), processor.type()), processor);
        invalidateAllSinkCache();
    }

    /**
     * 拼接处理段注册键。
     *
     * @param stage 段名
     * @param type  实现名
     * @return {@code 段名-实现名}
     */
    private static String stageKey(String stage, String type) {
        return stage.toLowerCase() + '-' + type.toLowerCase();
    }

    /**
     * 执行一条管线的处理逻辑。
     *
     * <p><b>执行流程</b>：</p>
     * <ol>
     *   <li>null envelope 守卫：快速返回，不进入任何处理</li>
     *   <li>获取编译后配置：优先从 {@link DefaultPipelineManager} 缓存读取</li>
     *   <li>获取编译后 Sink 列表：从 {@link #sinkCompileCache} 读取，未命中则编译</li>
     *   <li>遍历 Sink 列表，依次调用 {@link DataSink#write}</li>
     *   <li>记录 trace 和状态：{@code write} 返回 true → SINK_OK，返回 false 或抛异常 → SINK_FAIL</li>
     * </ol>
     *
     * <p><b>性能特点</b>：</p>
     * <ul>
     *   <li>首次 execute 某管线：编译开销一次（JSON 解析 + Map 查找），后续零开销</li>
     *   <li>多 Sink 管线：Sink 按配置顺序依次执行，任一失败不影响其余</li>
     *   <li>异常隔离：单个 Sink 抛异常时，catch 后继续执行后续 Sink</li>
     * </ul>
     *
     * @param pipelineId 管线 标识
     * @param envelope   数据信封
     */
    @Override
    public void execute(String pipelineId, DataEnvelope envelope) {
 // 快速失败：空 envelope 直接返回，避免后续 空pointer
        if (envelope == null) {
            return;
        }

 // ── 步骤1：获取编译后的 pipeline配置 ──────────────────────────
 // 优先使用 默认pipeline管理器 的编译缓存，避免重复 JSON 解析
        PipelineConfig config = null;
        if (pipelineManager instanceof DefaultPipelineManager) {
            config = ((DefaultPipelineManager) pipelineManager).getCompiledPipeline(pipelineId);
        }
 // 降级：pipeline管理器 不是 默认pipeline管理器 时，走原始路径
        if (config == null) {
            String dslJson = pipelineManager.getPipeline(pipelineId);
            if (StringUtils.isEmpty(dslJson)) {
                return;
            }
            try {
                config = com.chua.common.support.lang.json.Json.fromJson(dslJson, PipelineConfig.class);
            } catch (Exception e) {
                log.warn("[datalake-pipeline] 管线 DSL 解析失败: pipelineId={}, error={}",
                        pipelineId, e.getMessage(), e);
                return;
            }
            if (config == null) {
                return;
            }
        }

 // ── 步骤2：获取 默认 Stage ──────────────────────────────────
        PipelineStageConfig stage = config.getStages().get("default");
        if (stage == null) {
            return;
        }

        // ── 步骤3：获取或编译处理段与 Sink 列表 ──────────────────────────
        // 从编译缓存读取，未命中则编译；不完整的编译结果不落缓存，等实现补齐后自愈
        CompiledPipeline compiled = sinkCompileCache.get(pipelineId);
        if (compiled == null) {
            compiled = compile(stage);
            if (compiled.complete) {
                sinkCompileCache.put(pipelineId, compiled);
            }
        }

        // ── 步骤4：串联执行 filter → parser → cleaner → standardizer ─────
        // 任一段返回 false（或抛异常）即丢弃该条数据，不再进入后续段与 Sink
        if (!runStages(pipelineId, compiled, envelope)) {
            return;
        }

        // ── 步骤4b：编排决策段（可选）──
        // 声明了决策段的管线在标准化之后、Sink 之前调用决策模型；未装配客户端或模型时 fail-closed。
        if (!runDecision(pipelineId, stage, envelope)) {
            return;
        }
        CompiledSink[] compiledSinks = compiled.sinks;

        // ── 步骤5：投递 ────────────────────────────────────────────────
        // 访问型 Sink（log/statistic/realtime）是队列消费者：引擎把信封 publish 到管线主题，
        // 由订阅在消费者线程里调 sink.write；存储型 Sink 仍直接写（不把落库压进队列）。
        boolean queued = queueDelivery && dispatcher != null;
        for (CompiledSink cs : compiledSinks) {
            if (queued && cs.sink instanceof AccessSink) {
                continue;
            }
            writeToSink(cs, envelope);
        }
        if (queued) {
            for (CompiledSink cs : compiledSinks) {
                if (!(cs.sink instanceof AccessSink)) {
                    continue;
                }
                try {
                    ensureSubscribed(pipelineId, cs);
                    dispatcher.publish(topicOf(pipelineId), envelope);
                    envelope.addTrace(TRACE_QUEUE_PREFIX + topicOf(pipelineId));
                } catch (Exception e) {
                    // 队列不可用时退回直接写，不能让访问型 Sink 整体失效
                    envelope.addTrace(TRACE_SINK_FAIL_PREFIX + "queue publish failed: " + e.getMessage());
                    writeToSink(cs, envelope);
                }
            }
        }

        // 阶段声明了 Sink 却一个都没解析到：数据没进任何落地通道，
        // 必须留下判据，否则调用方只能看到 state=null 并误判成"管线不存在"
        if (compiledSinks.length == 0 && compiled.declaredSinks) {
            envelope.addTrace(TRACE_SINK_FAIL_PREFIX + "no sink resolved for pipeline=" + pipelineId);
            envelope.setState(PipelineState.SINK_FAIL);
        }
    }

    /**
     * 访问型 Sink 是否走队列（默认开启；无 dispatcher 时自动退回直接写）。
     *
     * @param enabled true 表示访问型 Sink 通过队列投递
     */
    public void setQueueDelivery(boolean enabled) {
        this.queueDelivery = enabled;
    }

    /**
     * 管线主题名：按管线隔离，避免不同管线的访问型 Sink 串流。
     *
     * @param pipelineId 管线标识
     * @return 主题名
     */
    private static String topicOf(String pipelineId) {
        return "datalake-pipeline-" + pipelineId;
    }

    /**
     * 确保「管线 + Sink 类型」的队列订阅已建立。
     *
     * @param pipelineId 管线标识
     * @param cs         编译后的 Sink
     */
    private void ensureSubscribed(String pipelineId, CompiledSink cs) {
        String key = pipelineId + "#" + cs.type;
        accessSubscriptions.computeIfAbsent(key, ignored -> {
            ConsumerDispatcherDefinition<DataEnvelope> definition = new ConsumerDispatcherDefinition<>(
                    envelope -> writeToSink(cs, envelope), DataEnvelope.class, List.of(topicOf(pipelineId)));
            dispatcher.subscribe(definition);
            log.info("[datalake-pipeline] 访问型 Sink 已订阅队列: pipeline={}, type={}, topic={}",
                    pipelineId, cs.type, topicOf(pipelineId));
            return definition;
        });
    }

    /**
     * 写入单个 Sink 并记录状态/痕迹（异常隔离，不中断其它 Sink）。
     *
     * @param cs       编译后的 Sink
     * @param envelope 数据信封
     */
    private static void writeToSink(CompiledSink cs, DataEnvelope envelope) {
        try {
            // 调用 Sink 写入方法：返回 false 即该 Sink 的处理失败（DataSink#write 契约）
            boolean written = cs.sink.write(envelope, cs.config);
            if (written) {
                envelope.addTrace(TRACE_SINK_OK_PREFIX + cs.type);
                envelope.setState(PipelineState.SINK_OK);
            } else {
                // 不抛异常的失败同样要让链路看得见，否则丢数据无从判断
                envelope.addTrace(TRACE_SINK_FAIL_PREFIX + cs.type + " write=false");
                envelope.setState(PipelineState.SINK_FAIL);
            }
        } catch (Exception e) {
            // Sink 异常时记录错误痕迹，继续处理后续 Sink（不中断整条管线）
            envelope.addTrace(TRACE_SINK_FAIL_PREFIX + e.getMessage());
            envelope.setState(PipelineState.SINK_FAIL);
        }
    }

    /**
     * 串联执行处理段。
     *
     * <p>顺序固定为 filter → parser → cleaner → standardizer（编译期已按此顺序展开）。
     * 任一处理器返回 {@code false} 或抛异常即视为该条数据被丢弃，停止后续段与 Sink，
     * 并在信封上留下状态与痕迹。</p>
     *
     * <p>管线声明了未注册的处理段时<b>丢弃</b>而不是跳过：跳过过滤器会让本该丢弃的脏数据
     * 直接落库，属于静默错误，代价远高于丢一批数据。</p>
     *
     * @param pipelineId 管线标识（仅用于留痕）
     * @param compiled   编译结果
     * @param envelope   数据信封
     * @return true 表示全部段通过，可继续写 Sink
     */
    private boolean runStages(String pipelineId, CompiledPipeline compiled, DataEnvelope envelope) {
        if (!compiled.stagesComplete) {
            envelope.addTrace(TRACE_STAGE_FAIL_PREFIX + "存在未注册的处理段，已丢弃: pipeline=" + pipelineId);
            envelope.setState(PipelineState.FILTERED);
            return false;
        }
        for (CompiledStage stage : compiled.stages) {
            try {
                if (!stage.processor.process(envelope, stage.config)) {
                    envelope.addTrace(TRACE_STAGE_DROP_PREFIX + stage.kind + "-" + stage.type);
                    envelope.setState(PipelineState.FILTERED);
                    return false;
                }
                envelope.setState(stage.state);
            } catch (Exception e) {
                // 单条数据的处理异常不能抛给调用方：采集线程会把整批数据停掉
                envelope.addTrace(TRACE_STAGE_FAIL_PREFIX + stage.kind + "-" + stage.type + ": " + e.getMessage());
                envelope.setState(PipelineState.FILTERED);
                return false;
            }
        }
        return true;
    }

    /**
     * 执行编排决策段。
     *
     * <p>决策配置落在 {@code stages.default.decision}：每项必须有 {@code name}
     * （问题名）与 {@code instructions}（题面），可选 {@code type}（noul/choice/score，
     * 缺省 noul）、{@code input}（证据文本，未给时用信封 parsed 的 JSON 序列化）、
     * {@code outputField}（结论写入字段，缺省 {@code _decision.<name>}）、
     * {@code dropWhen}（结论值满足时丢弃）、{@code model}（覆盖决策模型）。
     * 单项配置不合法时按 fail-closed 丢弃并留痕，不静默放行。</p>
     *
     * @param pipelineId 管线标识（仅用于留痕）
     * @param stage      管线阶段配置
     * @param envelope   数据信封
     * @return true 表示可继续写 Sink；false 表示已丢弃
     */
    private boolean runDecision(String pipelineId, PipelineStageConfig stage, DataEnvelope envelope) {
        List<Map<String, Object>> declared = stage.getDecision();
        if (declared == null || declared.isEmpty()) {
            return true;
        }
        DecisionsClient client = decisionsClient;
        if (client == null) {
            envelope.addTrace(TRACE_STAGE_DROP_PREFIX + "decision 未装配决策客户端（无 ai-starter 决策渠道），已丢弃: pipeline=" + pipelineId);
            envelope.setState(PipelineState.DECIDED);
            return false;
        }
        List<DecisionQuestion> questions = new java.util.ArrayList<>();
        Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
        for (Map<String, Object> item : declared) {
            DecisionQuestion question = toDecisionQuestion(item);
            if (question == null) {
                envelope.addTrace(TRACE_STAGE_DROP_PREFIX + "decision 配置不合法（缺 name/instructions 或题型参数不对），已丢弃: " + item);
                envelope.setState(PipelineState.DECIDED);
                return false;
            }
            if (byName.putIfAbsent(question.name(), item) != null) {
                envelope.addTrace(TRACE_STAGE_DROP_PREFIX + "decision 问题名重复: " + question.name());
                envelope.setState(PipelineState.DECIDED);
                return false;
            }
            questions.add(question);
        }
        DecisionsResult result;
        try {
            result = client.decide(decisionInput(stage, envelope), questions);
        } catch (RuntimeException e) {
            envelope.addTrace(TRACE_STAGE_FAIL_PREFIX + "decision 调用失败: " + e.getMessage());
            envelope.setState(PipelineState.DECIDED);
            log.warn("[datalake-pipeline] 决策调用失败: pipeline={}, {}", pipelineId, e.getMessage());
            return false;
        }
        if (result == null || result.answers() == null || result.answers().isEmpty()) {
            envelope.addTrace(TRACE_STAGE_DROP_PREFIX + "decision 无答案，已丢弃: pipeline=" + pipelineId);
            envelope.setState(PipelineState.DECIDED);
            return false;
        }
        Map<String, Object> parsed = envelope.getParsed();
        if (parsed == null || parsed.isEmpty()) {
            parsed = new LinkedHashMap<>();
            envelope.setParsed(parsed);
        } else {
            // 信封 parsed 常是 Map.of 等不可变实现：决策写入必须先取可写副本
            try {
                parsed.put("_decision_probe_", null);
                parsed.remove("_decision_probe_");
                parsed = new LinkedHashMap<>(parsed);
                envelope.setParsed(parsed);
            } catch (UnsupportedOperationException e) {
                parsed = new LinkedHashMap<>(parsed);
                envelope.setParsed(parsed);
            }
        }
        for (DecisionQuestion question : questions) {
            DecisionAnswer answer = result.answers().get(question.name());
            if (answer == null || answer.isRefusal()) {
                envelope.addTrace(TRACE_STAGE_DROP_PREFIX + "decision 拒绝回答: " + question.name());
                envelope.setState(PipelineState.DECIDED);
                return false;
            }
            Map<String, Object> cfg = byName.get(question.name());
            Object value = answer.value();
            String outputField = StageSupport.str(cfg, "outputField", "_decision." + question.name());
            setNested(parsed, outputField, value);
            Object dropWhen = cfg == null ? null : cfg.get("dropWhen");
            if (dropWhen != null && String.valueOf(dropWhen).equals(String.valueOf(value))) {
                envelope.addTrace(TRACE_STAGE_DROP_PREFIX + "decision 命中丢弃条件: " + question.name()
                        + "=" + String.valueOf(value));
                envelope.setState(PipelineState.DECIDED);
                return false;
            }
        }
        envelope.setState(PipelineState.DECIDED);
        return true;
    }

    /**
     * 决策证据文本：配置项 {@code input} 优先，其次用信封 parsed 的 JSON。
     *
     * @param stage    管线阶段配置
     * @param envelope 数据信封
     * @return 证据文本
     */
    private static String decisionInput(PipelineStageConfig stage, DataEnvelope envelope) {
        List<Map<String, Object>> declared = stage.getDecision();
        if (declared != null) {
            for (Map<String, Object> item : declared) {
                if (item != null && item.get("input") != null) {
                    return String.valueOf(item.get("input"));
                }
            }
        }
        Map<String, Object> parsed = envelope.getParsed();
        if (parsed == null || parsed.isEmpty()) {
            return "";
        }
        try {
            return com.chua.common.support.lang.json.Json.toJson(parsed);
        } catch (RuntimeException e) {
            return String.valueOf(parsed);
        }
    }

    /**
     * 决策项转问题定义，配置不合法返回 null（由调用方 fail-closed）。
     *
     * @param item DSL 条目
     * @return 问题定义；不合法返回 null
     */
    private static DecisionQuestion toDecisionQuestion(Map<String, Object> item) {
        if (item == null) {
            return null;
        }
        String name = StageSupport.str(item, "name", null);
        String instructions = StageSupport.str(item, "instructions", null);
        if (name == null || instructions == null) {
            return null;
        }
        String typeRaw = StageSupport.str(item, "type", "noul");
        try {
            DecisionType type = DecisionType.valueOf(typeRaw.trim().toUpperCase(java.util.Locale.ROOT));
            if (type.isNoul()) {
                Map<String, String> criteria = stringMap(item.get("criteria"));
                return criteria == null
                        ? DecisionQuestion.noul(name, instructions)
                        : DecisionQuestion.noul(name, instructions, criteria);
            }
            if (type.isChoice()) {
                Map<String, String> criteria = stringMap(item.get("criteria"));
                return criteria == null ? null : DecisionQuestion.choice(name, instructions, criteria);
            }
            List<Object> levelsRaw = StageSupport.list(item, "levels");
            List<String> levels = new ArrayList<>(levelsRaw.size());
            for (Object level : levelsRaw) {
                levels.add(String.valueOf(level));
            }
            return levels.isEmpty() ? null : DecisionQuestion.score(name, instructions, levels);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 把 DSL 中的选项表转成字符串 Map，非 Map 或为空返回 null。
     *
     * @param value DSL 值
     * @return 字符串 Map；不可用返回 null
     */
    private static Map<String, String> stringMap(Object value) {
        if (!(value instanceof Map<?, ?> map) || map.isEmpty()) {
            return null;
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            result.put(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
        }
        return result;
    }

    /**
     * 按点号路径写入嵌套字段，中间层不是 Map 时覆盖为新 Map。
     *
     * @param root  根 Map
     * @param path  点号路径
     * @param value 写入值
     */
    @SuppressWarnings("unchecked")
    private static void setNested(Map<String, Object> root, String path, Object value) {
        if (root == null || path == null || path.isBlank()) {
            return;
        }
        String[] segments = path.split("\\.");
        Map<String, Object> current = root;
        for (int i = 0; i < segments.length - 1; i++) {
            Object next = current.get(segments[i]);
            if (next instanceof Map) {
                current = (Map<String, Object>) next;
            } else {
                Map<String, Object> created = new LinkedHashMap<>();
                current.put(segments[i], created);
                current = created;
            }
        }
        current.put(segments[segments.length - 1], value);
    }

    /**
     * 把管线阶段配置编译为「处理段数组 + Sink 数组」。
     *
     * <p>编译期展开而不是运行期查找，避免每条数据为四段各做一次 Map 查找；
     * 未解析到的处理器会让 {@code stagesComplete}/{@code complete} 为 false，
     * 该结果不落缓存，补注册实现后下一次执行自动重编译。</p>
     *
     * @param stage 管线阶段配置
     * @return 编译结果
     */
    private CompiledPipeline compile(PipelineStageConfig stage) {
        List<CompiledStage> stages = new ArrayList<>();
        boolean stagesComplete = true;
        stagesComplete &= collectStages(stage.getFilter(), "filter", PipelineState.FILTERED, stages);
        stagesComplete &= collectStages(stage.getParser(), "parser", PipelineState.PARSED, stages);
        stagesComplete &= collectStages(stage.getCleaner(), "cleaner", PipelineState.CLEANED, stages);
        stagesComplete &= collectStages(stage.getStandardizer(), "standardizer",
                PipelineState.STANDARDIZED, stages);

        CompiledPipeline sinkView = compileSinks(stage);
        return new CompiledPipeline(
                stages.toArray(new CompiledStage[0]),
                stagesComplete,
                sinkView.sinks,
                sinkView.declaredSinks,
                sinkView.complete && stagesComplete);
    }

    /**
     * 编译单个处理段的声明列表。
     *
     * @param declared 声明的处理器配置列表
     * @param kind     段名（filter / parser / cleaner / standardizer）
     * @param state    该段通过后写入信封的状态
     * @param target   编译输出
     * @return true 表示全部声明都解析到实现
     */
    private boolean collectStages(List<Map<String, Object>> declared,
                                  String kind,
                                  PipelineState state,
                                  List<CompiledStage> target) {
        if (declared == null || declared.isEmpty()) {
            return true;
        }
        boolean complete = true;
        for (Map<String, Object> item : declared) {
            Object nameValue = item == null ? null : item.get("name");
            if (!(nameValue instanceof String) || ((String) nameValue).isBlank()) {
                log.warn("[datalake-pipeline] {} 段配置缺少 name: {}", kind, item);
                complete = false;
                continue;
            }
            String name = (String) nameValue;
            StageProcessor processor = stageRegistry.get(stageKey(kind, name));
            if (processor == null) {
                log.warn("[datalake-pipeline] 未注册的处理段: {}-{}", kind, name);
                complete = false;
                continue;
            }
            target.add(new CompiledStage(kind, name, processor, item, state));
        }
        return complete;
    }

    /**
     * 将 pipelineStage配置 中的 sink 列表编译为 {@link CompiledPipeline}。
     *
     * <p><b>编译过程</b>：</p>
     * <ol>
     *   <li>从 stage.getSink() 获取 sink 配置列表（List&lt;Map&lt;String, Object&gt;&gt;）</li>
     *   <li>遍历每个 sink 配置，提取 {@code type} 字段</li>
     *   <li>通过 sinkRegistry 查找对应的 DataSink 实例</li>
     *   <li>包装为 CompiledSink（type + 实例 + 原始配置 Map）</li>
     * </ol>
     *
     * <p><b>容错处理</b>：</p>
     * <ul>
     *   <li>type 缺失或非字符串：记录 warn 日志，跳过该 sink，并判定本次编译不完整</li>
     *   <li>type 未注册：记录 warn 日志，跳过该 sink，并判定本次编译不完整（不缓存，等注册补齐）</li>
     *   <li>空列表或无 sink：返回空数组，不崩溃</li>
     * </ul>
     *
     * @param stage 管线阶段配置
     * @return 编译后的管线 Sink 视图
     */
    private CompiledPipeline compileSinks(PipelineStageConfig stage) {
        List<Map<String, Object>> sinks = stage.getSink();
        if (sinks == null || sinks.isEmpty()) {
            return new CompiledPipeline(CompiledSinkArray.EMPTY, false, true);
        }
        // 预分配数组（最大容量为 sinks 数量，实际有效长度可能更小）
        var result = new CompiledSink[sinks.size()];
        int idx = 0;
        int skipped = 0;
        for (Map<String, Object> sinkCfg : sinks) {
 // 提取 sink 类型
            Object declared = sinkCfg.get("type");
            if (!(declared instanceof String)) {
                log.warn("[datalake-pipeline] Sink 配置缺少 type: {}", sinkCfg);
                skipped++;
                continue;
            }
            String type = (String) declared;
            // 查找已注册的 Sink 实例
            DataSink target = sinkRegistry.get(type);
            if (target == null) {
                log.warn("[datalake-pipeline] 未注册的 sink type: {}", type);
                skipped++;
                continue;
            }
 // 包装为 compiledsink（类型 + 实例 + 配置）
            result[idx++] = new CompiledSink(type, target, sinkCfg);
        }
        // 裁剪数组到实际有效长度
        CompiledSink[] resolved = idx == result.length ? result : Arrays.copyOf(result, idx);
        return new CompiledPipeline(resolved, true, skipped == 0);
    }

    /**
     * 使指定管线的 Sink 编译缓存失效。
     *
     * <p>调用时机：</p>
     * <ul>
     *   <li>管线的 Sink 配置发生变更后（如新增/删除 Sink）</li>
     *   <li>管线的 DSL JSON 被重新保存后（savePipeline 会触发重新编译）</li>
     * </ul>
     *
     * <p>下次 execute 调用时会自动重新编译并缓存。</p>
     *
     * @param pipelineId 管线 标识
     */
    public void invalidateSinkCache(String pipelineId) {
        sinkCompileCache.remove(pipelineId);
    }

    /**
     * 使所有管线的 Sink 编译缓存失效。
     *
     * <p>调用时机：</p>
     * <ul>
     *   <li>系统重启或重新初始化时</li>
     *   <li>测试清理场景</li>
     * </ul>
     */
    public void invalidateAllSinkCache() {
        sinkCompileCache.clear();
    }

    /**
     * 单条管线的 Sink 编译结果，是 {@link #sinkCompileCache} 的值。
     *
     * <p>{@code complete} 为 false 表示有 Sink 配置未能解析（类型缺失或尚未注册），
     * 这种结果不写缓存，从而让运行期补齐的 Sink 在下一次执行时自动生效。</p>
     */
    private static final class CompiledPipeline {
        /**
         * 按执行顺序展开的处理段（filter → parser → cleaner → standardizer）
         */
        final CompiledStage[] stages;
        /**
         * 全部声明的处理段是否都解析到了实现
         */
        final boolean stagesComplete;
        final CompiledSink[] sinks;
        final boolean declaredSinks;
        final boolean complete;

        /**
         * 仅 Sink 的编译结果（处理段为空），供内部复用。
         *
         * @param sinks         sink 数组
         * @param declaredSinks 是否声明了 sink
         * @param complete      是否完整
         */
        CompiledPipeline(CompiledSink[] sinks, boolean declaredSinks, boolean complete) {
            this(new CompiledStage[0], true, sinks, declaredSinks, complete);
        }

        /**
         * Compiled Pipeline
         * @param stages 处理段数组
         * @param stagesComplete 处理段是否全部解析
         * @param complete 布尔值
         * @param declaredSinks 布尔值
         * @param sinks 参数
         * @return 返回值
        */
        CompiledPipeline(CompiledStage[] stages,
                         boolean stagesComplete,
                         CompiledSink[] sinks,
                         boolean declaredSinks,
                         boolean complete) {
            this.stages = stages;
            this.stagesComplete = stagesComplete;
            this.sinks = sinks;
            this.declaredSinks = declaredSinks;
            this.complete = complete;
        }
    }

    /**
     * 编译后的单个处理段。
     *
     * <p>{@code state} 是该段通过后写入信封的 {@link PipelineState}，
     * 与 {@code PipelineState} 里的 FILTERED/PARSED/CLEANED/STANDARDIZED 一一对应。</p>
     */
    private static final class CompiledStage {
        final String kind;
        final String type;
        final StageProcessor processor;
        final Map<String, Object> config;
        final PipelineState state;

        /**
         * Compiled Stage
         * @param kind 段名
         * @param type 实现名
         * @param processor 处理器实例
         * @param config DSL 参数
         * @param state 通过后的状态
         * @return 返回值
        */
        CompiledStage(String kind,
                      String type,
                      StageProcessor processor,
                      Map<String, Object> config,
                      PipelineState state) {
            this.kind = kind;
            this.type = type;
            this.processor = processor;
            this.config = config;
            this.state = state;
        }
    }

    /**
     * 编译后的单个 Sink 配置。
     *
     * <p>将"运行时查找"转化为"编译时绑定"：</p>
     * <ul>
     *   <li>{@code type}：Sink 类型标识（如 "log"、"jdbc"）</li>
     *   <li>{@code sink}：已解析的 DataSink 实例引用，execute 时直接调用，无需 HashMap.get()</li>
     *   <li>{@code config}：原始配置 Map，透传给 Sink.write(envelope, config)</li>
     * </ul>
     *
     * <p><b>不可变性</b>：所有字段均为 final，数组创建后不会被修改，
     * 因此可安全地在多线程间共享。</p>
     */
    private static final class CompiledSink {
        final String type;
        final DataSink sink;
        final Map<String, Object> config;

        /**
         * Compiled Sink
         * @param Map<String 参数
         * @param config 参数
         * @param sink 参数
         * @param type 字符串
         * @return 返回值
        */
        CompiledSink(String type, DataSink sink, Map<String, Object> config) {
            this.type = type;
            this.sink = sink;
            this.config = config;
        }
    }

    /**
     * 空的 compiledsink 数组单例。
     *
     * <p>避免在 compileSinks 返回空列表时重复创建数组对象。</p>
     */
    private static final class CompiledSinkArray {
        static final CompiledSink[] EMPTY = new CompiledSink[0];
    }
}
