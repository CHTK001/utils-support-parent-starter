package com.chua.common.support.task.lazy.integration;

import com.chua.common.support.task.lazy.LazyAggregationConfig;
import com.chua.common.support.task.lazy.LazyRecord;
import com.chua.common.support.task.taskrunner.RunnerContext;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * TaskRunner DAG 编排的 Lazy 聚合动作：把聚合任务接入 {@code TaskRunner.task(id, action)}。
 *
 * <p>数据来源优先级：配置 {@code inputNode} → {@link RunnerContext#get(String)}（前序节点结果）；
 * 配置 {@code inputAttribute} → {@link RunnerContext#getAttribute(String)}；
 * 否则取 {@link RunnerContext#getInput()} 初始输入。返回值（{@code List<LazyRecord>}）
 * 由 TaskRunner 写入节点结果，下游可用 {@code dependsNode}/{@code afterNode} 依赖并读取；
 * 配置 {@code outputAttribute} 时同步写入运行上下文属性。</p>
 *
 * <pre>{@code
 * TaskRunner.of("barrier")
 *     .policy(CompletionPolicy.allSuccess())
 *     .task("agg", LazyRunnerAction.of(LazyAggregationConfig.fromMap(
 *             Map.of("plugin", "barrier-gate", "windowMillis", 500))))
 *     .task("save", ctx -> save(ctx.get("agg", List.class)))
 *     .dependsNode("agg")
 *     .executeSync(raws);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.52
 */
public final class LazyRunnerAction implements Function<RunnerContext, Object> {

    /**
     * 聚合配置
     */
    private final LazyAggregationConfig config;

    /**
     * 构造动作。
     *
     * @param config 聚合配置
     */
    public LazyRunnerAction(LazyAggregationConfig config) {
        this.config = Objects.requireNonNull(config, "config must not be null");
    }

    /**
     * 由聚合配置创建动作。
     *
     * @param config 聚合配置
     * @return 动作
     */
    public static LazyRunnerAction of(LazyAggregationConfig config) {
        return new LazyRunnerAction(config);
    }

    /**
     * 由属性 Map 创建动作（键同 {@link LazyAggregationConfig#fromMap(Map)}）。
     *
     * @param params 属性 Map
     * @return 动作
     */
    public static LazyRunnerAction of(Map<String, Object> params) {
        return new LazyRunnerAction(LazyAggregationConfig.fromMap(params));
    }

    @Override
    public List<LazyRecord> apply(RunnerContext context) {
        Objects.requireNonNull(context, "context must not be null");
        Object input;
        if (config.inputNode() != null) {
            input = context.get(config.inputNode());
        } else if (config.inputAttribute() != null) {
            input = context.getAttribute(config.inputAttribute());
        } else {
            input = context.getInput();
        }
        List<LazyRecord> records = config.aggregate(input);
        if (config.outputAttribute() != null) {
            context.setAttribute(config.outputAttribute(), records);
        }
        return records;
    }
}
