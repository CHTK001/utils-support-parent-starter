package com.chua.groovy.support.script;

import com.chua.common.support.task.script.ScriptFlow;
import com.chua.common.support.task.script.ScriptProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ScriptProvider} 门户测试：{@link ScriptFlow} 的引擎注册与 Groovy 真实执行。
 *
 * <p>门户入口 = {@code ScriptFlow.of/ resolve/ engines}；脚本真实写到临时文件并由
 * Groovy 5 编译执行，断言落在返回值与生命周期上。</p>
 */
class GroovyScriptProviderTest {

    private static Path script(Path dir, String name, String source) throws Exception {
        Path file = dir.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source, StandardCharsets.UTF_8);
        return file;
    }

    @Test
    void enginesExposeGroovyAndResolveConsistently() {
        Set<String> engines = ScriptFlow.engines();
        assertTrue(engines.contains("GROOVY"), "SPI 必须暴露 GROOVY，实际 " + engines);
        // 目录里出现的每个引擎都必须能被解析出来（防止索引有名字、实现却加载不到）
        for (String engine : engines) {
            assertNotNull(ScriptFlow.resolve(engine), "已注册引擎必须可解析: " + engine);
        }
        assertNull(ScriptFlow.resolve("no-such-engine"));
        assertNull(ScriptFlow.resolve(" "));
        assertNull(ScriptFlow.resolve(null));
        assertThrows(IllegalStateException.class, () -> ScriptFlow.of("no-such-engine"),
                "未知引擎必须显式失败，不能返回空流程");
    }

    @Test
    void executesArithmeticScript(@TempDir Path dir) throws Exception {
        Path file = script(dir, "add.groovy", "return 1 + 2");
        ScriptFlow flow = ScriptFlow.of("groovy");
        assertEquals("groovy", flow.getEngineName());

        Object result = flow.execute(file, null);
        assertNotNull(result);
        assertEquals(3, ((Number) result).intValue(), "Groovy 必须真实执行并返回 3");
        assertEquals("3", flow.run(file, null));
    }

    @Test
    void bindsContextMapAsVariables(@TempDir Path dir) throws Exception {
        Path file = script(dir, "greet.groovy", "return name + ':' + context['name']");
        ScriptFlow flow = ScriptFlow.of("groovy");

        assertEquals("abi:abi", flow.execute(file, Map.of("name", "abi")),
                "context Map 的键必须同时作为绑定变量与 context 可见");
    }

    @Test
    void unloadReleasesAndReloads(@TempDir Path dir) throws Exception {
        Path file = script(dir, "life.groovy", "return 7");
        ScriptProvider provider = ScriptFlow.resolve("groovy");
        assertNotNull(provider);

        assertTrue(provider.loadScript(file));
        assertTrue(provider.isLoaded(file), "加载后必须标记为已加载");
        assertEquals(7, ((Number) provider.executeScript(file, null)).intValue());

        provider.unloadScript(file);
        assertFalse(provider.isLoaded(file), "卸载后不得再标记已加载");

        // 卸载后可重新加载执行
        assertEquals(7, ((Number) provider.executeScript(file, null)).intValue());
    }

    @Test
    void executeBatchRunsEveryGroovyFile(@TempDir Path dir) throws Exception {
        script(dir, "01.groovy", "return 1");
        script(dir, "02.groovy", "return 2");
        script(dir, "ignore.txt", "not a groovy script");

        Map<String, Object> results = ScriptFlow.of("groovy").executeBatch(dir, null);
        assertEquals(2, results.size(), "只应执行 .groovy 文件，实际 " + results.keySet());
        assertEquals(1, ((Number) results.get("01.groovy")).intValue());
        assertEquals(2, ((Number) results.get("02.groovy")).intValue());
    }

    @Test
    void unloadReleasesClassLoaderForGc(@TempDir Path dir) throws Exception {
        Path file = script(dir, "gc.groovy", "this.class.classLoader");
        ScriptProvider provider = ScriptFlow.resolve("groovy");
        assertNotNull(provider);

        Object loader = provider.executeScript(file, null);
        assertNotNull(loader, "脚本必须返回自己的 ClassLoader");
        WeakReference<Object> reference = new WeakReference<>(loader);

        provider.unloadScript(file);
        loader = null;

        for (int i = 0; i < 50 && reference.get() != null; i++) {
            System.gc();
            Thread.sleep(50L);
        }
        assertTrue(reference.get() == null, "卸载后 GroovyClassLoader 仍被强引用，Metaspace 无法回收");
    }
}
