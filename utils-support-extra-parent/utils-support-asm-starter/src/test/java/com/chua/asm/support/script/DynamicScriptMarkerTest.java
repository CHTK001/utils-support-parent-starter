package com.chua.asm.support.script;

import com.chua.common.support.lang.script.marker.BeanDefinition;
import com.chua.common.support.lang.script.marker.ScriptMarker;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.lang.ref.WeakReference;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DynamicScriptMarker} 门户测试：纯字符串类源码经 {@link ScriptMarker} /
 * {@link BeanDefinition} 门户编译成对象，改源码重编译，卸载后 GC 回收；
 * 另覆盖已有接口代码生成、跨类加载器代理桥接与兜底降级。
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
     * 链式构建（新风格）：field().string()、withXxx、覆盖区分、实现与继承、通配 import。
     */
    @Test
    void buildsBeanThroughWithStyleChains() throws Exception {
        ScriptMarker marker = ServiceProvider.of(ScriptMarker.class).getExtension("dynamic");
        assertNotNull(marker, "SPI 必须注册 dynamic 标记器");

        BeanDefinition definition = marker.create("probe.chain.Node")
                .importType("java.util.*")
                .extendsType(java.util.ArrayList.class)
                .implementsType(java.util.function.Supplier.class)
                .field("name").string().withDefaultValue("\"anonymous\"").withAccessors().done()
                .field("visits").intType().withGetter().done()
                .field("active").booleanType().withValue(true).isPublic().withGetter().done()
                .field("tags").withType(List.class).withDefaultValue("new ArrayList<>()").withGetter().withSetter().done()
                .constructor().withParam(String.class, "name").withBody("this.name = name;").done()
                .fieldDeclaration("private String extra;")
                .method("describe").withReturn(String.class).withParam(String.class, "prefix")
                .withBody("return prefix + name;").isPublic().done()
                .method("touch").isVoid().withBody("visits++;").done()
                .method("get").withReturn(String.class).withOverrider("return name;").done()
                .getterAndSetter("tags")
                .done();

        String source = definition.source();
        assertTrue(source.contains("import java.util.*;"), source);
        assertTrue(source.contains("extends java.util.ArrayList"), source);
        assertTrue(source.contains("implements java.util.function.Supplier"), source);
        assertTrue(source.contains("public boolean active = true;"), "字面量默认值必须渲染: " + source);
        assertTrue(source.contains("private int visits;"), source);
        assertTrue(source.contains("private java.util.List tags = new ArrayList<>();"), source);
        assertTrue(source.contains("    @Override\n"), "覆盖方法必须带 @Override: " + source);

        Object bean = definition.build("zhuge");
        assertEquals("probe.chain.Node", bean.getClass().getName());
        assertEquals("zhuge", bean.getClass().getMethod("getName").invoke(bean));
        assertEquals(0, bean.getClass().getMethod("getVisits").invoke(bean));
        bean.getClass().getMethod("touch").invoke(bean);
        assertEquals(1, bean.getClass().getMethod("getVisits").invoke(bean));
        assertEquals("n:zhuge", bean.getClass().getMethod("describe", String.class).invoke(bean, "n:"));
        assertEquals("zhuge", ((Supplier<?>) bean).get());
        assertEquals(true, bean.getClass().getMethod("isActive").invoke(bean));

        // 继承来的能力：ArrayList 真的在父类链上
        assertEquals(true, bean instanceof java.util.ArrayList);
        @SuppressWarnings("unchecked")
        List<Object> list = (List<Object>) bean;
        list.add("tag");
        assertEquals(1, list.size());
        assertEquals("tag", list.get(0));
    }

    /**
     * 构造器快捷方式：done 收尾、无参构造器、带参构造器；field().string() 内联类型。
     */
    @Test
    void buildsBeanWithConstructorShortcuts() throws Exception {
        ScriptMarker marker = ServiceProvider.of(ScriptMarker.class).getExtension("dynamic");
        assertNotNull(marker, "SPI 必须注册 dynamic 标记器");

        // 1) done 后回到类构建器（字段/方法之后还能继续链式）
        Object probe = marker.create("probe.item.Probe")
                .field("label").string().withAccessors().done()
                .method("shout").withReturn(String.class).withBody("return label.toUpperCase() + \"!\";").done()
                .field("count").string().withGetter().done()
                .done()
                .build();
        assertEquals("probe.item.Probe", probe.getClass().getName());
        probe.getClass().getMethod("setLabel", String.class).invoke(probe, "go");
        assertEquals("GO!", probe.getClass().getMethod("shout").invoke(probe));

        // 2) 无参构造器快捷方式（空体）
        BeanDefinition empty = marker.create("probe.item.Empty")
                .noArgConstructor().done()
                .field("name").string().withAccessors().done()
                .done();
        assertTrue(empty.source().contains("public Empty()"), empty.source());
        Object emptyBean = empty.build();
        assertEquals("probe.item.Empty", emptyBean.getClass().getName());

        // 3) 无参构造器带方法体
        BeanDefinition greeting = marker.create("probe.item.Greeting")
                .field("active").booleanType().withValue(true).withGetter().done()
                .noArgConstructor().withBody("this.active = true;").isPublic().done()
                .method("hello").withReturn(String.class).withBody("return active ? \"on\" : \"off\";").done()
                .done();
        assertTrue(greeting.source().contains("public Greeting()"), greeting.source());
        Object greetingBean = greeting.build();
        assertEquals("on", greetingBean.getClass().getMethod("hello").invoke(greetingBean));

        // 4) 指定参数构造器快捷方式：声明式形参
        BeanDefinition labelled = marker.create("probe.item.Labelled")
                .field("visits").intType().withGetter().done()
                .constructorWithParams("String label", "int visits")
                .withBody("this.label = label; this.visits = visits;")
                .done()
                .field("label").string().withGetter().done()
                .done();
        assertTrue(labelled.source().contains("public Labelled(String label, int visits)"), labelled.source());
        Object labelledBean = labelled.build("hot", 3);
        assertEquals("hot", labelledBean.getClass().getMethod("getLabel").invoke(labelledBean));
        assertEquals(3, labelledBean.getClass().getMethod("getVisits").invoke(labelledBean));
    }

    /**
     * 已有接口代码生成：按 {@link Supplier} 接口用链式拼装实现类，{@code instanceof} 与行为都成立。
     */
    @Test
    void buildsImplementationForExistingInterface() throws Exception {
        ScriptMarker marker = ServiceProvider.of(ScriptMarker.class).getExtension("dynamic");
        assertNotNull(marker, "SPI 必须注册 dynamic 标记器");

        BeanDefinition definition = marker.create("probe.iface.Answer")
                .implementsType(java.util.function.Supplier.class)
                .field("value").string().withValue("42").withGetter().withSetter().done()
                .noArgConstructor().withBody("this.value = \"42\";").done()
                .method("get").withReturn(String.class).withOverrider("return value;").done()
                .done();

        String source = definition.source();
        assertTrue(source.contains("implements java.util.function.Supplier"), source);
        assertTrue(source.contains("    @Override\n"), "已有接口方法必须覆写: " + source);

        Supplier<String> service = definition.buildAs(java.util.function.Supplier.class);
        assertEquals(true, service.getClass().getName().startsWith("probe.iface.Answer")
                || Supplier.class.isAssignableFrom(service.getClass()));
        assertEquals("42", service.get());
    }

    /**
     * 跨类加载器：父加载器指向独立 URLClassLoader 时，动态类在语义接口下仍能通过桥接代理使用。
     */
    @Test
    void bridgesAcrossClassLoaders() throws Exception {
        ScriptMarker marker = ServiceProvider.of(ScriptMarker.class).getExtension("dynamic");
        assertNotNull(marker, "SPI 必须注册 dynamic 标记器");

        // 独立子加载器：动态类在子加载器域里编译，语义接口在父域（本测试类加载器）
        Path dir = Files.createTempDirectory("bridge-probe");
        URLClassLoader isolated = new URLClassLoader(new java.net.URL[]{dir.toUri().toURL()},
                this.getClass().getClassLoader());
        try {
            BeanDefinition definition = marker.create("probe.bridge.Greeter")
                    .withClassLoader(isolated)
                    .field("name").string().withDefaultValue("\"hi\"").withGetter().withSetter().done()
                    .implementsType(java.util.function.Supplier.class)
                    .noArgConstructor().withBody("this.name = \"hi\";").done()
                    .method("get").withReturn(String.class).withOverrider("return name;").done()
                    .done();

            Class<?> type = definition.toClass();
            assertNotNull(type, "父加载器下动态类必须编译成功");
            assertEquals(isolated, type.getClassLoader().getParent(),
                    "动态类加载器父链必须包含指定的父加载器");

            Supplier<String> proxied = definition.buildAs(java.util.function.Supplier.class);
            assertEquals(true, proxied instanceof java.util.function.Supplier,
                    "代理必须在语义接口侧 instanceof 成立");
            assertEquals("hi", proxied.get());

            // 兜底：构建失败走 fallback（编译故意写坏源码）
            BeanDefinition broken = marker.create("probe.bridge.Broken")
                    .field("name").string().done()
                    .method("get").withReturn(String.class).withBody("return unknown;").done()
                    .withMapping(java.util.function.Supplier.class, Object.class)
                    .withFallback((java.util.function.Supplier<String>) () -> "fallback")
                    .done();
            assertEquals("fallback", broken.buildAs(java.util.function.Supplier.class).get());
        } finally {
            isolated.close();
        }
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
