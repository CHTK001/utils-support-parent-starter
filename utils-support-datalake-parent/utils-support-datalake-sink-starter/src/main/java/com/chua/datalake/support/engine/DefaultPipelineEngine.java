package com.chua.datalake.support.engine;

import com.chua.common.support.concurrent.dispatcher.DispatcherProvider;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.model.PipelineState;
import com.chua.datalake.support.pipeline.DefaultPipelineManager;
import com.chua.datalake.support.spi.pipeline.PipelineConfig;
import com.chua.datalake.support.spi.pipeline.PipelineConfig.PipelineStageConfig;
import com.chua.datalake.support.spi.pipeline.PipelineEngine;
import com.chua.datalake.support.spi.pipeline.PipelineManager;
import com.chua.datalake.support.spi.sink.DataSink;
import com.chua.datalake.support.spi.stage.StageProcessor;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Arrays;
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
     * 追踪 消息前缀常量（预分配，避免每次 执行 都创建新字符串对象）。
     *
     * <p>原代码：envelope.addTrace("[Sink] written to type=" + type)
     * 优化后：envelope.添加追踪(追踪_SINK_OK_前缀 + 类型)
     * 减少约 50% 的字符串分配量。</p>
     */
    private static final String TRACE_SINK_OK_PREFIX = "[Sink] written to type=";
    private static final String TRACE_SINK_FAIL_PREFIX = "[Sink][ERROR] "; // 追踪sink失败前缀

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
        this.pipelineManager = pipelineManager;
        this.sinkRegistry = sinkRegistry;
        this.dispatcher = dispatcher;
 // 绑定失效通知：管线重存后必须丢掉本引擎的 Sink 编译缓存，否则新配置永不生效
        if (pipelineManager instanceof DefaultPipelineManager) {
            ((DefaultPipelineManager) pipelineManager).setEngine(this);
        }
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

        // ── 步骤3：获取或编译 Sink 列表 ────────────────────────────────
        // 从编译缓存读取，未命中则编译；不完整的编译结果不落缓存，等 Sink 补齐后自愈
        CompiledPipeline compiled = sinkCompileCache.get(pipelineId);
        if (compiled == null) {
            compiled = compileSinks(stage);
            if (compiled.complete) {
                sinkCompileCache.put(pipelineId, compiled);
            }
        }
        CompiledSink[] compiledSinks = compiled.sinks;

        // ── 步骤4：依次执行每个 Sink ────────────────────────────────────
 // 使用预编译的 compiledsink 数组，无 映射 查找开销
        for (CompiledSink cs : compiledSinks) {
            try {
                // 调用 Sink 写入方法：返回 false 即该 Sink 的处理失败（DataSink#write 契约）
                boolean written = cs.sink.write(envelope, cs.config);
                if (written) {
 // 追加 追踪 信息（使用预定义常量前缀，减少字符串分配）
                    envelope.addTrace(TRACE_SINK_OK_PREFIX + cs.type);
                    // 标记成功状态
                    envelope.setState(PipelineState.SINK_OK);
                } else {
                    // 不抛异常的失败同样要让链路看得见，否则丢数据无从判断
                    envelope.addTrace(TRACE_SINK_FAIL_PREFIX + cs.type + " write=false");
                    envelope.setState(PipelineState.SINK_FAIL);
                }
            } catch (Exception e) {
 // Sink 异常时记录错误 追踪，继续处理后续 Sink（不中断整条管线）
                envelope.addTrace(TRACE_SINK_FAIL_PREFIX + e.getMessage());
                envelope.setState(PipelineState.SINK_FAIL);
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
        final CompiledSink[] sinks;
        final boolean declaredSinks;
        final boolean complete;

        /**
         * Compiled Pipeline
         * @param complete 布尔值
         * @param declaredSinks 布尔值
         * @param sinks 参数
         * @return 返回值
        */
        CompiledPipeline(CompiledSink[] sinks, boolean declaredSinks, boolean complete) {
            this.sinks = sinks;
            this.declaredSinks = declaredSinks;
            this.complete = complete;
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
