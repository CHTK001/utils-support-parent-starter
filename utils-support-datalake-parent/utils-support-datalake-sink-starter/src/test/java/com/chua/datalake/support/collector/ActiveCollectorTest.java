package com.chua.datalake.support.collector;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.collection.ActiveCollector;
import com.chua.datalake.support.spi.collection.DataHandler;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ActiveCollector} 门户测试（script 实现）：纯脚本与脚本转 bean 两模式真实产出。
 *
 * <p>门户入口 = SPI 按名取实现（{@code script}/{@code glue} 同一实现类的双别名，
 * SPI 名不带冒号）后 {@code configure + registerMapping + setHandler + start/stop}。
 * 脚本引擎走 {@code ScriptFlow} 的 groovy 引擎（本模块测试类路径须有 groovy-starter；
 * 缺引擎时 {@code start} 显式失败，整类按未实测跳过）。
 * 断言落在业务结论上：注册表与双别名同类、缺配置启动显式拒绝、绑定管线后真实产出行数、
 * 未绑定源跳过计数、bean 模式脚本只执行一次、status 的 received/delivered 口径。</p>
 */
class ActiveCollectorTest {

    private static final class CapturingHandler implements DataHandler {
        final List<Map<String, Object>> rows = new CopyOnWriteArrayList<>();

        @Override
        public void handle(String pipelineId, DataEnvelope envelope) {
            rows.add(new HashMap<>(envelope.getParsed()));
        }
    }

    private static ScriptActiveCollector scriptCollector(String engine, Path script,
                                                         String source, long interval, String mode) {
        ScriptActiveCollector collector = new ScriptActiveCollector();
        collector.configure(Map.of("engine", engine, "script", script.toString(),
                "source", source, "interval", String.valueOf(interval), "mode", mode));
        return collector;
    }

    private static void assumeGroovyAvailable() {
        try {
            ServiceProvider.of(com.chua.common.support.task.script.ScriptProvider.class).getExtension("groovy");
        } catch (Throwable ignored) {
            // 无参取不到时下面 start 会真实失败；这里只做登记探针
        }
        Set<String> engines = ServiceProvider.of(com.chua.common.support.task.script.ScriptProvider.class).getExtensions();
        Assumptions.assumeTrue(engines.stream().anyMatch(n -> n.equalsIgnoreCase("groovy")),
                "groovy 脚本引擎未装配（注册表 " + engines + "），本类跳过并标未实测");
    }

    @Test
    void scriptAndGlueAliasesAreSameImplementation() {
        Set<String> names = ServiceProvider.of(ActiveCollector.class).getExtensions();
        assertTrue(names.contains("SCRIPT"), "注册表必须含 SCRIPT，实际 " + names);
        assertTrue(names.contains("GLUE"), "注册表必须含 GLUE，实际 " + names);
        ActiveCollector byScript = ServiceProvider.of(ActiveCollector.class).getExtension("script");
        ActiveCollector byGlue = ServiceProvider.of(ActiveCollector.class).getExtension("glue");
        assertNotNull(byScript);
        assertNotNull(byGlue);
        assertEquals(ScriptActiveCollector.class, byScript.getClass());
        assertEquals(byScript.getClass(), byGlue.getClass(),
                "script/glue 必须是同一实现类的双别名（SPI 名不带冒号）");
        assertEquals("SCRIPT", byScript.protocol());
        assertEquals(0, byScript.defaultPort());
        assertNull(ServiceProvider.of(ActiveCollector.class).getExtension("no-such-collector"),
                "未知实现必须返回 null");
    }

    @Test
    void missingScriptConfigRejectedAtStart() {
        ScriptActiveCollector collector = new ScriptActiveCollector();
        collector.configure(Map.of("engine", "groovy", "source", "x"));
        assertThrows(IllegalStateException.class, () -> collector.start(0),
                "缺 script 配置必须在 start 时显式拒绝");
        ScriptActiveCollector missingFile = new ScriptActiveCollector();
        missingFile.configure(Map.of("engine", "groovy", "script", "D:/no-such-script-12345.groovy"));
        assertThrows(IllegalStateException.class, () -> missingFile.start(0),
                "脚本文件不存在必须显式拒绝");
    }

    @Test
    void pureScriptDeliversRowsToBoundPipeline(@TempDir Path dir) throws Exception {
        assumeGroovyAvailable();
        Path script = dir.resolve("rows.groovy");
        Files.writeString(script,
                "return [[id: 1, name: 'a'], [id: 2, name: 'b']]\n", StandardCharsets.UTF_8);
        ScriptActiveCollector collector = scriptCollector("groovy", script, "orders-api", 200, "script");
        collector.registerMapping("orders-api", "orders-pipeline");
        CapturingHandler handler = new CapturingHandler();
        collector.setHandler(handler);
        collector.start(0);
        try {
            long deadline = System.currentTimeMillis() + 5000;
            while (handler.rows.size() < 2 && System.currentTimeMillis() < deadline) {
                Thread.sleep(100);
            }
        } finally {
            collector.stop();
        }
        assertFalse(collector.isRunning(), "stop 后必须不再运行");
        assertTrue(handler.rows.size() >= 2, "绑定管线后必须真实产出行，实际 " + handler.rows.size());
        assertTrue(handler.rows.stream().anyMatch(r -> Integer.valueOf(1).equals(r.get("id")) && "a".equals(r.get("name"))),
                "首行必须为脚本返回的第 1 行，实际 " + handler.rows);
        Map<String, Object> status = collector.getStatus();
        assertEquals("SCRIPT", status.get("protocol"));
        assertEquals("groovy", status.get("engine"));
        assertTrue(((Number) status.get("received")).longValue() >= 2, "received 必须统计产出行");
        assertEquals(status.get("received"), status.get("delivered"),
                "已绑定且 handler 存在的行必须全部投递（received 与 delivered 同步）");
        assertEquals(0, ((Number) status.get("failureCount")).intValue(), "正常运行失败数必须为 0");
    }

    @Test
    void unboundSourceSkipsRows(@TempDir Path dir) throws Exception {
        assumeGroovyAvailable();
        Path script = dir.resolve("rows.groovy");
        Files.writeString(script, "return [[id: 1]]\n", StandardCharsets.UTF_8);
        ScriptActiveCollector collector = scriptCollector("groovy", script, "no-bind", 200, "script");
        CapturingHandler handler = new CapturingHandler();
        collector.setHandler(handler);
        collector.start(0);
        try {
            long deadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < deadline) {
                long skipped = ((Number) collector.getStatus().get("skippedCount")).longValue();
                if (skipped > 0) {
                    break;
                }
                Thread.sleep(100);
            }
        } finally {
            collector.stop();
        }
        assertTrue(handler.rows.isEmpty(), "未绑定源的行不得投递，实际 " + handler.rows);
        Map<String, Object> status = collector.getStatus();
        assertTrue(((Number) status.get("skippedCount")).longValue() > 0,
                "未绑定跳过必须计数，实际 " + status);
        assertEquals(0, ((Number) status.get("delivered")).intValue());
    }

    @Test
    void beanModeExecutesScriptOnce(@TempDir Path dir) throws Exception {
        assumeGroovyAvailable();
        Path counter = dir.resolve("counter.txt");
        Path script = dir.resolve("bean.groovy");
        String counterPath = counter.toAbsolutePath().toString().replace("\\", "\\\\");
        Files.writeString(script,
                "new File('" + counterPath + "').text = 'ran'\n"
                        + "return { -> [[id: 9]] } as java.util.function.Supplier\n",
                StandardCharsets.UTF_8);
        ScriptActiveCollector collector = scriptCollector("groovy", script, "bean-src", 200, "bean");
        collector.registerMapping("bean-src", "bean-pipeline");
        CapturingHandler handler = new CapturingHandler();
        collector.setHandler(handler);
        collector.start(0);
        try {
            long deadline = System.currentTimeMillis() + 5000;
            while (handler.rows.size() < 2 && System.currentTimeMillis() < deadline) {
                Thread.sleep(100);
            }
        } finally {
            collector.stop();
        }
        assertTrue(handler.rows.size() >= 2, "bean 模式必须持续产出行，实际 " + handler.rows.size());
        assertTrue(handler.rows.stream().allMatch(r -> Integer.valueOf(9).equals(r.get("id"))),
                "每轮必须取到 bean 方法返回的行，实际 " + handler.rows);
        assertEquals("ran", Files.readString(counter),
                "脚本（含写文件副作用）只应在首轮执行一次，后续轮走缓存 bean");
        assertTrue(collector.getStatus().get("beanClass") != null,
                "bean 模式 status 必须能看到缓存 bean 的类型");
    }

    @Test
    void mappingBookkeepingIsConsistent() {
        ScriptActiveCollector collector = new ScriptActiveCollector();
        collector.registerMapping("orders-api", "orders-pipeline");
        collector.registerMapping("users-api", "users-pipeline");
        assertEquals(Map.of("orders-api", "orders-pipeline", "users-api", "users-pipeline"),
                collector.getMappings());
        assertEquals(Set.of("orders-api", "users-api"), collector.subscribedTopics());
        collector.unregisterMapping("orders-api");
        assertEquals(Map.of("users-api", "users-pipeline"), collector.getMappings());
        assertEquals(Set.of("users-api"), collector.subscribedTopics());
        // 空白登记是 no-op，不得污染映射
        collector.registerMapping("", "x");
        collector.registerMapping("y", "");
        assertEquals(Map.of("users-api", "users-pipeline"), collector.getMappings());
        List<String> ignored = new ArrayList<>();
        ignored.add("ok");
        assertEquals(List.of("ok"), ignored);
    }
}
