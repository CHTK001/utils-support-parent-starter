package com.chua.asm.support.script;

import com.chua.common.support.lang.script.marker.ScriptMarker;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
     * 链式构建：字段 / 构造器 / getter / setter / 带参数方法 / 继承与接口都能拼出来。
     */
    @Test
    void buildsBeanThroughChainedMembers() throws Exception {
        ScriptMarker marker = ServiceProvider.of(ScriptMarker.class).getExtension("dynamic");
        assertNotNull(marker, "SPI 必须注册 dynamic 标记器");
        DynamicScriptMarker builder = (DynamicScriptMarker) marker;

        ScriptBeanBuilder definition = builder.create("probe.bean.Account")
                .importType("java.util.List")
                .implementsType("java.util.function.Supplier<String>")
                .field("String", "name")
                .field("private int visits;")
                .field("private boolean active = true;")
                .field("private List<String> tags = new java.util.ArrayList<>();")
                .getter("name")
                .setter("name")
                .getter("visits")
                .setter("visits")
                .getter("active")
                .constructor("String name", "this.name = name;")
                .method("describe").returns("String").param("String", "prefix")
                .body("return prefix + \":\" + name + \":\" + visits;")
                .done()
                .method("get", new String[]{}).returns("String")
                .body("return name")
                .done()
                .methodDeclaration("public int bump() { return ++visits; }");

        String source = definition.source();
        assertTrue(source.contains("import java.util.List;"), "import 必须写入源码: " + source);
        assertTrue(source.contains("public boolean isActive()"), "boolean 字段必须生成 isXxx: " + source);
        assertTrue(source.contains("public String getName()"), source);
        assertTrue(source.contains("public void setName(String name)"), source);
        assertTrue(source.contains("public String describe(String prefix)"), source);
        assertTrue(source.contains("private boolean active = true;"), "字段初始化必须保留: " + source);
        assertTrue(source.contains("public Account(String name)"), "构造器必须保留: " + source);
        assertTrue(source.contains("implements java.util.function.Supplier<String>"), source);
        assertFalse(source.contains("{{"), "构造器方法体不应多包一层花括号: " + source);

        Object bean = definition.build("zhuge");
        assertNotNull(bean);
        assertEquals("probe.bean.Account", bean.getClass().getName());
        assertEquals("zhuge", bean.getClass().getMethod("getName").invoke(bean));
        bean.getClass().getMethod("setName", String.class).invoke(bean, "kongming");
        assertEquals("kongming", bean.getClass().getMethod("getName").invoke(bean));
        bean.getClass().getMethod("setVisits", int.class).invoke(bean, 7);
        assertEquals(8, bean.getClass().getMethod("bump").invoke(bean));
        assertEquals(true, bean.getClass().getMethod("isActive").invoke(bean));
        assertEquals("u:kongming:8",
                bean.getClass().getMethod("describe", String.class).invoke(bean, "u"));
        assertEquals("kongming", ((java.util.function.Supplier<?>) bean).get());

        // 只编译：类型与实例化交给调用方
        Class<?> type = definition.toClass();
        assertEquals("probe.bean.Account", type.getName());
        assertEquals("kongming", type.getMethod("getName").invoke(type.getDeclaredConstructor(String.class)
                .newInstance("kongming")));
    }

    /**
     * 链式风格全量：field 链、构造器链、方法链、覆盖、实现与继承、通配 import。
     */
    @Test
    void buildsBeanThroughWithStyleChains() throws Exception {
        ScriptMarker marker = ServiceProvider.of(ScriptMarker.class).getExtension("dynamic");
        assertNotNull(marker, "SPI 必须注册 dynamic 标记器");
        DynamicScriptMarker builder = (DynamicScriptMarker) marker;

        ScriptBeanBuilder definition = builder.create("probe.chain.Node")
                .importType("java.util.*")
                .withExtend(java.util.ArrayList.class)
                .withImplement(java.util.function.Supplier.class)
                .stringField("name").withDefaultValue("\"anonymous\"").withAccessors().done()
                .intField("visits").withGetter().done()
                .booleanField("active").withValue(true).isPublic().withGetter().done()
                .withField("tags").withType(List.class).withDefaultValue("new ArrayList<>()").done()
                .constructor().withParam(String.class, "name").withBody("this.name = name;").done()
                .method("describe").withReturn(String.class).withParam(String.class, "prefix")
                .withBody("return prefix + name;").isPublic().done()
                .method("touch").isVoid().withBody("visits++;").done()
                .method("get").withReturn(String.class).withOverrider("return name;").done()
                .getterAndSetting("tags");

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
        assertEquals("zhuge", ((java.util.function.Supplier<?>) bean).get());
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
     * 构造器快捷方式：done 收尾、无参构造器、带参构造器。
     */
    @Test
    void buildsBeanWithConstructorShortcuts() throws Exception {
        ScriptMarker marker = ServiceProvider.of(ScriptMarker.class).getExtension("dynamic");
        assertNotNull(marker, "SPI 必须注册 dynamic 标记器");
        DynamicScriptMarker builder = (DynamicScriptMarker) marker;

        // 1) done 后回到类构建器（字段/方法之后还能继续链式）
        Object probe = builder.create("probe.item.Probe")
                .stringField("label").withAccessors().done()
                .method("shout").withReturn(String.class).withBody("return label.toUpperCase() + \"!\";").done()
                .withField("count").withType(String.class).withGetter().done()
                .build();
        assertEquals("probe.item.Probe", probe.getClass().getName());
        probe.getClass().getMethod("setLabel", String.class).invoke(probe, "go");
        assertEquals("GO!", probe.getClass().getMethod("shout").invoke(probe));

        // 2) 无参构造器快捷方式（空体）
        ScriptBeanBuilder empty = builder.create("probe.item.Empty")
                .noArgConstructor().done()
                .stringField("name").withAccessors().done();
        assertTrue(empty.source().contains("public Empty()"), empty.source());
        Object emptyBean = empty.build();
        assertEquals("probe.item.Empty", emptyBean.getClass().getName());

        // 3) 无参构造器带方法体
        ScriptBeanBuilder greeting = builder.create("probe.item.Greeting")
                .booleanField("active").withValue(true).withGetter().done()
                .noArgConstructor().withBody("this.active = true;").isPublic().done()
                .method("hello").withReturn(String.class).withBody("return active ? \"on\" : \"off\";").done();
        assertTrue(greeting.source().contains("public Greeting()"), greeting.source());
        assertTrue(greeting.source().contains("    public Greeting"), greeting.source());
        Object greetingBean = greeting.build();
        assertEquals("on", greetingBean.getClass().getMethod("hello").invoke(greetingBean));

        // 4) 指定参数构造器快捷方式：声明式形参
        ScriptBeanBuilder labelled = builder.create("probe.item.Labelled")
                .intField("visits").withGetter().done()
                .constructorWithParams("String label", "int visits")
                .withBody("this.label = label; this.visits = visits;")
                .done()
                .stringField("label").withGetter().done();
        assertTrue(labelled.source().contains("public Labelled(String label, int visits)"), labelled.source());
        Object labelledBean = labelled.build("hot", 3);
        assertEquals("hot", labelledBean.getClass().getMethod("getLabel").invoke(labelledBean));
        assertEquals(3, labelledBean.getClass().getMethod("getVisits").invoke(labelledBean));

        // 5) 指定参数但不指定具体参数时：空参 Object... 等价无参
        ScriptBeanBuilder noParam = builder.create("probe.item.NoParam")
                .constructorWithParams(new Object[0]).done()
                .stringField("x").withAccessors().done();
        assertTrue(noParam.source().contains("public NoParam()"), noParam.source());

        // 6) end() 旧名仍可用（deprecated 别名行为不变）
        Object oldStyle = builder.create("probe.item.OldStyle")
                .stringField("name").withAccessors().end()
                .method("greet").withReturn(String.class).withBody("return name;").end()
                .build();
        assertEquals("probe.item.OldStyle", oldStyle.getClass().getName());
        assertEquals(null, oldStyle.getClass().getMethod("greet").invoke(oldStyle));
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