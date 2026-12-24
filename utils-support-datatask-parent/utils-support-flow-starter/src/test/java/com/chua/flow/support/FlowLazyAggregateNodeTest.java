package com.chua.flow.support;

import com.chua.common.support.task.flow.Flow;
import com.chua.common.support.task.flow.FlowInstance;
import com.chua.common.support.task.flow.FlowStatus;
import com.chua.common.support.task.lazy.LazyRecord;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * {@link FlowEngine} 门户测试：经 JSON 流程编排真实执行 Lazy 聚合任务节点。
 *
 * <p>门户入口：{@link FlowEngine}（{@code validate}/{@code parseJson}）与 {@link FlowInstance}
 * （{@code run}/{@code getContext()}）。</p>
 * <p>业务结论：lazyAggregate 内置节点可被 JSON 流程图解析执行——从运行参数属性读取车闸原始数据，
 * 经 Lazy 插件去重排序后写回当前数据与 outputAttribute，调用方回读有序唯一记录。</p>
 * <p>替身边界：无外部依赖、无 mock；全部使用真实 FlowEngine/DefaultFlowInstance 与 common 内置插件。</p>
 * <p>验证命令：{@code mvn -o -f utils-support-parent-starter/pom.xml -pl utils-support-core-parent/utils-support-common-starter,utils-support-datatask-parent/utils-support-flow-starter
 * test -Dtest=FlowLazyAggregateNodeTest -Dmaven.test.skip=false -DskipTests=false}。</p>
 */
class FlowLazyAggregateNodeTest {

    /**
     * JSON 流程定义（start → lazyAggregate → end）经 FlowEngine.parseJson 真实执行：
     * 从运行参数属性读取原始数据，聚合结果写入当前数据与输出属性，最终状态 COMPLETED 且回读到有序唯一记录。
     */
    @Test
    void jsonFlowRunsLazyAggregateNode() {
        String json = "{\"id\":\"lazy-flow\",\"nodes\":["
                + "{\"id\":\"start\",\"type\":\"start\"},"
                + "{\"id\":\"agg\",\"type\":\"lazyAggregate\",\"props\":{"
                + "\"plugin\":\"barrier-gate\",\"windowMillis\":100,"
                + "\"inputAttribute\":\"records\",\"outputAttribute\":\"out\"}},"
                + "{\"id\":\"end\",\"type\":\"end\"}],"
                + "\"edges\":[{\"from\":\"start\",\"to\":\"agg\",\"label\":\"\"},{\"from\":\"agg\",\"to\":\"end\",\"label\":\"\"}]}";
        Flow flow = FlowEngine.parseJson(json);

        List<Map<String, Object>> raws = List.of(
                raw("plateNo", "粤B1", "eventType", "pass",
                        "passTime", "2026-12-24 10:00:02", "externalId", "2"),
                raw("plateNo", "粤B1", "eventType", "open",
                        "passTime", "2026-12-24 10:00:01", "externalId", "1"),
                raw("plateNo", "粤B1", "eventType", "open",
                        "passTime", "2026-12-24 10:00:01", "externalId", "1"));
        FlowInstance instance = flow.createGraph().createInstance(Map.of("records", raws));
        instance.run();

        assertEquals(FlowStatus.COMPLETED, instance.getStatus());
        List<?> records = assertInstanceOf(List.class, instance.getContext().getData());
        assertEquals(List.of("1", "2"), records.stream()
                .map(item -> ((LazyRecord) item).idempotencyKey()).toList());
        List<?> attr = assertInstanceOf(List.class, instance.getContext().getAttribute("out"));
        assertEquals(2, attr.size(), "outputAttribute 应写入流程上下文属性");
        assertEquals("open", ((LazyRecord) records.get(0)).event());
        assertEquals("pass", ((LazyRecord) records.get(1)).event());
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
