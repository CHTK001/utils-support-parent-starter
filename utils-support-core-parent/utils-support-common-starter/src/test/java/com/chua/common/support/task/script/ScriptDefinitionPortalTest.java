package com.chua.common.support.task.script;

import com.chua.common.support.lang.script.marker.JavaScriptMarker;
import com.chua.common.support.lang.script.marker.listener.FileScriptListener;
import com.chua.common.support.lang.script.marker.listener.Listener;
import com.chua.common.support.objects.definition.AbstractScriptDefinition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ScriptDefinition} 门户测试：脚本转对象 + 热重载 + 销毁后的 GC 回收。
 *
 * <p>门户口径：调用方通过脚本定义拿「对象实例」（不是直接执行脚本），因此断言落在
 * 「首次创建对象、源码未变复用同一实例、改文件后换新实例、销毁后类加载器可回收」。</p>
 */
class ScriptDefinitionPortalTest {

    /**
     * 脚本转对象：未变更复用实例，改文件后重新编译，销毁后 ClassLoader 可被 GC。
     *
     * @param dir 临时目录
     */
    @Test
    void createsObjectReloadsAndReleasesClassLoader(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("Bean.java");
        write(file, "public class Bean { public String version() { return \"v1\"; } }");

        AbstractScriptDefinition definition = newDefinition(file);
        Object first = definition.createInstance();
        assertNotNull(first);
        assertEquals("v1", first.getClass().getMethod("version").invoke(first));
        assertSame(first, definition.createInstance(), "源码未变化时必须复用同一个实例");

        write(file, "public class Bean { public String version() { return \"v2\"; } }");
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 2000));
        Object second = definition.createInstance();
        assertNotSame(first, second, "源码变化后必须重新编译出新实例");
        assertEquals("v2", second.getClass().getMethod("version").invoke(second));

        ClassLoader loader = definition.getScriptClassLoader();
        assertNotNull(loader);
        WeakReference<ClassLoader> reference = new WeakReference<>(loader);

        definition.destroyBean();
        assertNull(definition.getScriptClassLoader(), "销毁后不应继续持有脚本类加载器");

        first = null;
        second = null;
        loader = null;
        definition = null;

        assertTrue(waitCollected(reference), "销毁后 ClassLoader 仍被强引用，Metaspace 无法回收");
    }

    /**
     * 构造带 Java 标记器与文件监听器的脚本定义。
     *
     * @param file 脚本文件
     * @return 脚本定义
     */
    private static AbstractScriptDefinition newDefinition(Path file) {
        Listener listener = new FileScriptListener(file);
        AbstractScriptDefinition definition = new AbstractScriptDefinition() {
            @Override
            public String getName() {
                return "portal-probe";
            }

            @Override
            public String getType() {
                return "portal-probe";
            }
        };
        definition.setListener(listener);
        definition.setScriptMarker(new JavaScriptMarker());
        return definition;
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
