package com.chua.common.support.task.script;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ScriptFlow} 门户测试：脚本引擎发现 + 加载/热重载/卸载生命周期。
 *
 * <p>门户口径：调用方只经 {@code ScriptFlow} 找引擎、执行脚本，因此断言全部落在
 * 「引擎名可枚举、按名解析、改文件后自动重编译、卸载后不再缓存」这些调用方可见的结论上。</p>
 *
 * <p>用 Java 引擎做生命周期验证：它是仓库内置的编译型引擎，真实文件 + 真实
 * {@code JdkCompiler}，不 mock 任何产品逻辑。</p>
 */
class ScriptFlowPortalTest {

    /**
     * 已注册引擎必须包含内置的 java 与 kotlin，未知引擎解析为 null。
     */
    @Test
    void enginesExposeBuiltinEngines() {
        Set<String> engines = ScriptFlow.engines();
        assertTrue(engines.stream().anyMatch("java"::equalsIgnoreCase), "缺少 java 引擎: " + engines);
        assertTrue(engines.stream().anyMatch("kotlin"::equalsIgnoreCase), "缺少 kotlin 引擎: " + engines);
        assertNotNull(ScriptFlow.resolve("java"));
        assertNull(ScriptFlow.resolve("no-such-script-engine"));
    }

    /**
     * 未变更时复用编译产物，改文件后自动重编译，卸载后状态清空。
     *
     * @param dir 临时目录
     */
    @Test
    void javaEngineReloadsChangedFileAndUnloads(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("Probe.java");
        write(file, "public class Probe { public String execute() { return \"v1\"; } }");

        ScriptProvider provider = ScriptFlow.resolve("java");
        assertNotNull(provider);

        assertEquals("v1", provider.executeScript(file, null));
        assertEquals("v1", provider.executeScript(file, null));
        assertTrue(provider.isLoaded(file));

        write(file, "public class Probe { public String execute() { return \"v2\"; } }");
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 2000));
        assertEquals("v2", provider.executeScript(file, null));

        provider.unloadScript(file);
        assertFalse(provider.isLoaded(file));
    }

    /**
     * 卸载后编译产物必须可被回收：脚本返回自己的 ClassLoader，unload 后弱引用应清空。
     *
     * <p>动态类会被反射缓存静态强引用；只把 isLoaded 置 false 而不清缓存，
     * ClassLoader 与 Metaspace 仍不可回收。</p>
     *
     * @param dir 临时目录
     */
    @Test
    void unloadReleasesClassLoaderForGc(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("GcProbe.java");
        write(file, "public class GcProbe { public Object execute() { return getClass().getClassLoader(); } }");

        ScriptProvider provider = ScriptFlow.resolve("java");
        Object loader = provider.executeScript(file, null);
        assertNotNull(loader);
        WeakReference<Object> reference = new WeakReference<>(loader);

        provider.unloadScript(file);
        loader = null;

        assertTrue(waitCollected(reference), "卸载后 ClassLoader 仍被强引用，Metaspace 无法回收");
    }

    /**
     * 等待弱引用被 GC 清空。
     *
     * @param reference 目标弱引用
     * @return 已回收返回 true
     * @throws InterruptedException 等待被中断
     */
    private static boolean waitCollected(WeakReference<?> reference) throws InterruptedException {
        for (int i = 0; i < 50 && reference.get() != null; i++) {
            System.gc();
            Thread.sleep(50L);
        }
        return reference.get() == null;
    }

    /**
     * 写入 UTF-8 脚本源码。
     *
     * @param file   脚本文件
     * @param source 源码
     * @throws Exception 写入失败
     */
    private static void write(Path file, String source) throws Exception {
        Files.writeString(file, source, StandardCharsets.UTF_8);
    }
}
