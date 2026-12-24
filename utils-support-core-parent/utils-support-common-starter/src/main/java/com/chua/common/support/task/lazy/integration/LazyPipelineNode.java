package com.chua.common.support.task.lazy.integration;

import com.chua.common.support.task.lazy.LazyAggregationConfig;
import com.chua.common.support.task.lazy.LazyRecord;
import com.chua.common.support.task.pipeline.core.PipelineContext;
import com.chua.common.support.task.pipeline.core.PipelineNode;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pipeline 流水线编排的 Lazy 聚合任务节点（节点类型 {@value #TYPE}）。
 *
 * <p>可直接用于 {@code PipelineBuilder.task("agg", new LazyPipelineNode(config))}，
 * 也可作为 JSON 流水线的 {@code lazyAggregate}/{@code lazyTask}/{@code lazy} 类型节点
 * （params 按 {@link LazyAggregationConfig#fromMap(Map)} 解析，由 {@code PipelineJsonParser} 创建）。</p>
 *
 * <p>数据来源优先级：配置 {@code inputNode} → {@link PipelineContext#getNodeOutput(String)}；
 * 配置 {@code inputAttribute} → {@link PipelineContext#getAttribute(String)}；
 * 否则取 {@link PipelineContext#getCurrentData()}。执行结果写入 {@code setCurrentData(records)}
 * 供下游节点消费（引擎同时写入节点输出），配置 {@code outputAttribute} 时同步写入上下文属性。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public class LazyPipelineNode implements PipelineNode {

    /**
     * 节点类型标识
     */
    public static final String TYPE = "lazyAggregate";

    /**
     * 节点 ID（可为 null）
     */
    private final String id;

    /**
     * 聚合配置
     */
    private final LazyAggregationConfig config;

    /**
     * 节点参数快照（JSON 定义时提供）
     */
    private final Map<String, Object> params;

    /**
     * 由聚合配置创建节点。
     *
     * @param config 聚合配置
     */
    public LazyPipelineNode(LazyAggregationConfig config) {
        this(null, config, Map.of());
    }

    /**
     * 由节点 ID 与参数 Map 创建节点（供 JSON 流水线解析使用）。
     *
     * @param id     节点 ID
     * @param params 节点参数（按 {@link LazyAggregationConfig#fromMap(Map)} 解析）
     */
    public LazyPipelineNode(String id, Map<String, Object> params) {
        this(id, LazyAggregationConfig.fromMap(params),
                params == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(params)));
    }

    /**
     * 内部构造。
     *
     * @param id     节点 ID
     * @param config 聚合配置
     * @param params 节点参数
     */
    private LazyPipelineNode(String id, LazyAggregationConfig config, Map<String, Object> params) {
        this.id = id;
        this.config = config;
        this.params = params;
    }

    @Override
    public String getId() {
        return id;
    }

    @Override
    public String getType() {
        return TYPE;
    }

    @Override
    public Map<String, Object> getParams() {
        return params;
    }

    @Override
    @SuppressWarnings("unchecked")
    public String execute(PipelineContext<?> context) {
        Object input;
        if (config.inputNode() != null) {
            input = context.getNodeOutput(config.inputNode());
        } else if (config.inputAttribute() != null) {
            input = context.getAttribute(config.inputAttribute());
        } else {
            input = context.getCurrentData();
        }
        List<LazyRecord> records = config.aggregate(input);
        ((PipelineContext<Object>) context).setCurrentData(records);
        if (config.outputAttribute() != null) {
            context.setAttribute(config.outputAttribute(), records);
        }
        return null;
    }
}
