package com.chua.common.support.task.lazy;

import com.chua.common.support.task.lazy.integration.LazyPipelineNode;
import com.chua.common.support.task.lazy.integration.LazyRunnerAction;
import com.chua.common.support.task.pipeline.builder.PipelineBuilder;
import com.chua.common.support.task.pipeline.core.Pipeline;
import com.chua.common.support.task.pipeline.core.PipelineContext;
import com.chua.common.support.task.pipeline.core.PipelineNode;
import com.chua.common.support.task.taskrunner.CompletionPolicy;
import com.chua.common.support.task.taskrunner.RunResult;
import com.chua.common.support.task.taskrunner.TaskRunner;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lazy 聚合任务与编排引擎集成门户测试：围绕 Pipeline/TaskRunner 节点对象验证端到端聚合效果。
 *
 * <p>门户入口：{@link LazyPipelineNode}（编程式与 {@code PipelineBuilder.fromJson} JSON 节点）、
 * {@link LazyRunnerAction}（{@code TaskRunner} DAG 节点），底层经 {@link TaskPortal}/{@link LazyTask} 聚合。</p>
 * <p>业务结论：编排节点读取输入数据（当前数据/inputNode 前序结果）后产出有序唯一 LazyRecord，
 * 写入当前数据、节点输出与 outputAttribute，下游任务和调用方均可回读。</p>
 * <p>替身边界：无外部依赖、无 mock；全部使用仓库内置插件与真实 Pipeline/TaskRunner 引擎。</p>
 * <p>验证命令：{@code mvn -o -f utils-support-parent-starter/pom.xml -pl utils-support-core-parent/utils-support-common-starter
 * test -Dtest=LazyTaskIntegrationTest -Dmaven.test.skip=false -DskipTests=false}。</p>
 */
class LazyTaskIntegrationTest {

    /**
     * Pipeline 编程式集成：LazyPipelineNode 从当前输入聚合车闸数据，输出写入节点输出与 outputAttribute，
     * 下游 TaskNode 实际读到有序唯一记录。
     */
    @Test
    void pipelineNodeAggregatesAndExposesResultToDownstream() {
        List<Map<String, Object>> raws = List.of(
                raw("plateNo", "粤B1", "eventType", "pass",
                        "passTime", "2026-12-24 10:00:02", "externalId", "2"),
                raw("plateNo", "粤B1", "eventType", "open",
                        "passTime", "2026-12-24 10:00:01", "externalId", "1"),
                raw("plateNo", "粤B1", "eventType", "open",
                        "passTime", "2026-12-24 10:00:01", "externalId", "1"));

        AtomicReference<Object> seenByNext = new AtomicReference<>();
        Pipeline pipeline = PipelineBuilder.newBuilder("lazy-pipe")
                .task("agg", new LazyPipelineNode("agg", Map.of(
                        "plugin", "barrier-gate", "outputAttribute", "pipeOut")))
                .taskEnd()
                .task("next", (PipelineNode) ctx -> {
                    seenByNext.set(ctx.getData("agg"));
                    return null;
                })
                .pipelineEnd();

        PipelineContext<List<Map<String, Object>>> context = pipeline.execute(raws);

        List<?> seen = assertInstanceOf(List.class, seenByNext.get(), "下游任务应读取到聚合节点输出");
        assertEquals(List.of("1", "2"), keys(seen));
        assertEquals(2, context.<List<?>>getAttribute("pipeOut").size(), "outputAttribute 应写入流水线上下文属性");
        assertEquals(List.of("1", "2"), keys(context.getNodeOutput("agg")));
    }

    /**
     * Pipeline JSON 集成：PipelineBuilder.fromJson 解析 lazyAggregate 节点参数（门禁插件 + 输出属性），
     * 执行后去重聚合结果写入上下文属性与节点输出。
     */
    @Test
    void jsonPipelineRunsLazyAggregateNode() {
        String json = "{\"id\":\"lazy-json\",\"nodes\":["
                + "{\"id\":\"agg\",\"type\":\"lazyAggregate\",\"params\":{"
                + "\"plugin\":\"access-control\",\"windowMillis\":\"100ms\",\"outputAttribute\":\"jsonOut\"}},"
                + "{\"id\":\"done\",\"type\":\"task\"}]}";
        Pipeline pipeline = PipelineBuilder.fromJson(json).build();
        List<Map<String, Object>> accessRaws = List.of(
                raw("cardNo", "C1", "eventType", "刷卡开门",
                        "occurredAt", "2026-12-24 09:00:00", "externalId", "a1"),
                raw("cardNo", "C1", "eventType", "刷卡开门",
                        "occurredAt", "2026-12-24 09:00:00", "externalId", "a1"),
                raw("cardNo", "C1", "eventType", "出门按钮",
                        "occurredAt", "2026-12-24 09:00:05", "externalId", "a2"));

        PipelineContext<List<Map<String, Object>>> context = pipeline.execute(accessRaws);

        List<?> records = assertInstanceOf(List.class, context.getAttribute("jsonOut"));
        assertEquals(2, records.size());
        assertEquals("刷卡开门", ((LazyRecord) records.get(0)).event());
        assertEquals("出门按钮", ((LazyRecord) records.get(1)).event());
        assertEquals(2, context.getNodeOutput("agg", List.class).size());
    }

    /**
     * TaskRunner DAG 集成：LazyRunnerAction 读取 inputNode 前序节点结果完成聚合，
     * 下游 sink 节点通过 dependsNode 数据依赖拿到有序唯一记录并统计。
     */
    @Test
    void runnerActionAggregatesUpstreamNodeAndFeedsDependentNode() {
        List<Map<String, Object>> raws = List.of(
                raw("plateNo", "粤B1", "eventType", "close",
                        "passTime", "2026-12-24 10:00:03", "externalId", "3"),
                raw("plateNo", "粤B1", "eventType", "open",
                        "passTime", "2026-12-24 10:00:01", "externalId", "1"),
                raw("plateNo", "粤B1", "eventType", "open",
                        "passTime", "2026-12-24 10:00:01", "externalId", "1"));

        RunResult result = TaskRunner.of("lazy-dag")
                .policy(CompletionPolicy.allSuccess())
                .task("prepare", ctx -> raws)
                .task("agg", LazyRunnerAction.of(Map.of("plugin", "barrier-gate", "inputNode", "prepare")))
                .dependsNode("prepare")
                .task("sink", ctx -> {
                    List<?> records = assertInstanceOf(List.class, ctx.get("agg"));
                    return records.size();
                })
                .dependsNode("agg")
                .executeSync(null);

        assertTrue(result.success(), () -> "TaskRunner 执行失败: " + result.error());
        List<?> aggRecords = assertInstanceOf(List.class, result.findNode("agg").orElseThrow().data());
        assertEquals(List.of("1", "3"), keys(aggRecords));
        assertEquals(2, result.findNode("sink").orElseThrow().data());
    }

    /**
     * 提取记录幂等键序列。
     *
     * @param records LazyRecord 列表
     * @return 幂等键列表
     */
    private static List<String> keys(List<?> records) {
        return records.stream().map(item -> ((LazyRecord) item).idempotencyKey()).toList();
    }

    /**
     * 构造 Map 原始数据（保持插入顺序）。
     *
     * @param pairs 交替的键值对
     * @return Map
     */
    private static Map<String, Object> raw(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return map;
    }
}
