package com.chua.common.support.task.lazy.integration;

import com.chua.common.support.task.flow.FlowContext;
import com.chua.common.support.task.flow.FlowNode;
import com.chua.common.support.task.flow.FlowNodeField;
import com.chua.common.support.task.flow.FlowNodeOption;
import com.chua.common.support.task.flow.FlowProps;
import com.chua.common.support.task.lazy.LazyAggregationConfig;
import com.chua.common.support.task.lazy.LazyRecord;
import com.chua.common.support.task.lazy.TaskPortal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Flow 流程编排的 Lazy 聚合任务节点（节点类型 {@value #TYPE}）。
 *
 * <p>读取当前节点属性（{@link LazyAggregationConfig#fromMap(Map)} 支持的键）构造配置：</p>
 * <ul>
 *   <li>输入：默认取 {@link FlowContext#getData()} 当前数据；配置了 {@code inputAttribute}
 *       时取对应上下文属性（流程实例 {@code run(params)} 的入参即写入上下文属性）；</li>
 *   <li>输出：把有序唯一记录写入 {@link FlowContext#setData(Object)} 供下游节点消费；
 *       配置了 {@code outputAttribute} 时同步写入上下文属性。</li>
 * </ul>
 *
 * <p>典型 JSON 流程定义：</p>
 * <pre>{@code
 * {"id":"agg-flow","nodes":[
 *   {"id":"start","type":"start"},
 *   {"id":"agg","type":"lazyAggregate","props":{"plugin":"barrier-gate","windowMillis":500,"inputAttribute":"records"}},
 *   {"id":"end","type":"end"}
 * ],"edges":[{"from":"start","to":"agg"},{"from":"agg","to":"end"}]}
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.52
 */
public class LazyFlowNode implements FlowNode {

    /**
     * 节点类型标识
     */
    public static final String TYPE = "lazyAggregate";

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public void execute(FlowContext context) {
        FlowProps props = context.currentNodeProps();
        Map<String, Object> values = props == null ? Map.of() : props.toMap();
        LazyAggregationConfig config = LazyAggregationConfig.fromMap(values);
        Object input = config.inputAttribute() != null
                ? context.getAttribute(config.inputAttribute())
                : context.getData();
        List<LazyRecord> records = config.aggregate(input);
        context.setData(records);
        if (config.outputAttribute() != null) {
            context.setAttribute(config.outputAttribute(), records);
        }
    }

    @Override
    public FlowNode cloneNode() {
        return new LazyFlowNode();
    }

    @Override
    public List<FlowNodeField> configSchema() {
        List<FlowNodeOption> pluginOptions = new ArrayList<>();
        pluginOptions.add(FlowNodeOption.of("自动路由", ""));
        for (String name : TaskPortal.plugins()) {
            pluginOptions.add(FlowNodeOption.of(name, name));
        }
        List<FlowNodeOption> converterOptions = new ArrayList<>();
        converterOptions.add(FlowNodeOption.of("自动选择", ""));
        for (String name : TaskPortal.converters()) {
            converterOptions.add(FlowNodeOption.of(name, name));
        }
        return List.of(
                FlowNodeField.select("plugin", "事件插件", pluginOptions),
                FlowNodeField.select("converter", "数据转换器", converterOptions),
                FlowNodeField.number("windowMillis", "短窗口(毫秒)"),
                FlowNodeField.number("maxRecords", "最大记录数"),
                FlowNodeField.input("inputAttribute", "输入属性名（留空取当前数据）"),
                FlowNodeField.input("outputAttribute", "输出属性名（可选）")
        );
    }
}
