package com.chua.asm.support.script;

import com.chua.common.support.lang.script.marker.ScriptMarker;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DynamicScriptMarker} 门户测试：纯字符串类源码（字段 / 方法 / 方法体）→ 对象，
 * 以及改源码重新编译与关闭后的 GC 回收。全部经 {@link ScriptMarker} 门户入口断言，
 * 不使用任何脚本文件。
 */
class DynamicScriptMarkerTest {

    /**
     * 编译含字段、方法与方法体的类源码，改源码后重新编译，关闭后类加载器可回收。
     */
    @Test
    void compilesFieldsMethodsAndReloads() throws Exception {
        ScriptMarker marker = ServiceProvider.of(ScriptMarker.class).getExtension("dynamic");
        assertNotNull(marker, "SPI 必须注册 dynamic 标记器");

        Object first = marker.createObject("package probe.dynamic;\n"
                + "public class DynamicBean {\n"
                + "    private String name;\n"
                + "    public void setName(String n) { this.name = n; }\n"
                + "    public String hello(String who) { return \"hi \" + who + \" from \" + name; }\n"
                + "}\n");
        assertNotNull(first);
        assertEquals("probe.dynamic.DynamicBean", first.getClass().getName(), "源码类名必须保留");
        first.getClass().getMethod("setName", String.class).invoke(first, "mysql");
        assertEquals("hi job from mysql",
                first.getClass().getMethod("hello", String.class).invoke(first, "job"));

        WeakReference<ClassLoader> reference = new WeakReference<>(marker.getScriptClassLoader());
        assertNotNull(reference.get());

        Object second = marker.createObject("package probe.dynamic;\n"
                + "public class DynamicBean {\n"
                + "    public String hello(String who) { return \"v2 \" + who; }\n"
                + "}\n");
        assertNotNull(second);
        assertNotSame(first.getClass(), second.getClass(), "源码变化必须重新编译出新类");
        assertEquals("v2 job", second.getClass().getMethod("hello", String.class).invoke(second, "job"));

        marker.close();
        assertNull(marker.getScriptClassLoader(), "关闭后不应继续持有类加载器");

        first = null;
        second = null;
        marker = null;

        assertTrue(waitCollected(reference), "关闭后类加载器仍被强引用，Metaspace 无法回收");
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
}