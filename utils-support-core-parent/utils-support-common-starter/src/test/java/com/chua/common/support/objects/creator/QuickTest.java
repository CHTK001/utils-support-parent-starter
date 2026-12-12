package com.chua.common.support.objects.creator;

import com.google.common.collect.Table;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Quick} 门户测试：脚本式 DSL 门面的真实链。
 *
 * <p>门户入口 = {@link Quick#create()}（静态工厂，内部独立 ObjectContext）；
 * 断言落在「常量/变量/环境链式绑定并可回读、map/list/table 三种集合构造、
 * fromJson 导入后变量被覆盖、execute 片段与类型化执行、register 按名取 Bean、
 * init 按全限定名建实例、两实例上下文互不干扰」上。execute 底层走 Compiler SPI
 * 的 jdk 实现（模块内默认），真实编译执行，无 mock。</p>
 */
class QuickTest {

    @Test
    void chainBindsConstantVariableAndEnv() throws Exception {
        try (Quick quick = Quick.create()) {
            assertNotNull(quick.context(), "每实例必须持有独立 ObjectContext");
            Quick chained = quick.importPackage("java.time", "java.util")
                    .constant("PI", 3.14)
                    .variable("name", "zhang")
                    .env("server.port", "8080");
            assertEquals(quick, chained, "链式方法必须返回自身");
            assertEquals("zhang", quick.variable("name"));
            assertEquals("8080", quick.context().getEnvironment().getProperty("server.port"));
            assertEquals(3.14, quick.get("PI"),
                    "常量经 registerNamedBean 注册为 Bean，按名 get 取（不走 variable 表）");
            assertEquals(3.14, ((Number) quick.execute("return variables.get(\"PI\");")).doubleValue(),
                    "常量必须进入 execute 的 variables 快照");
        }
    }

    @Test
    void collectionBuildersProduceExpectedContents() throws Exception {
        try (Quick quick = Quick.create()) {
            Map<String, Integer> map = quick.<String, Integer>map().put("a", 1).put("b", 2).build();
            assertEquals(Map.of("a", 1, "b", 2), map);
            Map<String, Integer> linked = quick.<String, Integer>map().type("linked").put("x", 9).build();
            assertEquals(9, linked.get("x"));

            List<Object> list = quick.list().add("x").add("y").build();
            assertEquals(List.of("x", "y"), list);

            Table<String, String, Integer> table = quick.<String, String, Integer>table()
                    .put("r1", "c1", 1).put("r1", "c2", 2).build();
            assertEquals(1, table.get("r1", "c1"));
            assertEquals(2, table.get("r1", "c2"));
            assertEquals(List.of("r1"), List.copyOf(table.rowKeySet()));
        }
    }

    @Test
    void fromJsonBindsVariablesAndInitUsesImportedData() throws Exception {
        try (Quick quick = Quick.create()) {
            quick.variable("name", "zhang");
            quick.fromJson("{\"name\":\"li\",\"age\":25}");
            assertEquals("li", quick.variable("name"),
                    "fromJson 导入的字段必须覆盖同名变量");
            assertEquals(25, ((Number) quick.variable("age")).intValue());
            Object typed = quick.fromJson("{\"name\":\"wang\",\"age\":30}", Map.class);
            assertEquals("wang", ((Map<?, ?>) typed).get("name"));
        }
    }

    @Test
    void executeRunsSnippetWithVariablesAndTypedReturn() throws Exception {
        try (Quick quick = Quick.create()) {
            quick.variable("factor", 2);
            assertEquals(3, ((Number) quick.execute("return 1 + 2;")).intValue());
            assertEquals(3, ((Number) quick.execute(
                    "return ((Number) variables.get(\"factor\")).intValue() + 1;")).intValue(),
                    "片段内 variables 必须是当前绑定快照");
            Double area = quick.execute("2 * Math.PI", Double.class);
            assertEquals(2 * Math.PI, area, 1e-9);
        }
    }

    @Test
    void registerByNameAndInitByClassName() throws Exception {
        try (Quick quick = Quick.create()) {
            quick.register("mybean", "bean-val");
            assertEquals("bean-val", quick.get("mybean"), "按名取 Bean 必须命中");
            assertNull(quick.get("missing-bean"), "不存在必须返回 null");
            Object inst = quick.init("java.lang.String");
            assertEquals("", inst);
            Object sb = quick.init(StringBuilder.class);
            assertTrue(sb instanceof StringBuilder);
        }
    }

    @Test
    void instancesHaveIndependentContexts() throws Exception {
        try (Quick first = Quick.create(); Quick second = Quick.create()) {
            first.variable("who", "first");
            second.variable("who", "second");
            assertEquals("first", first.variable("who"));
            assertEquals("second", second.variable("who"),
                    "两实例变量互不干扰");
            assertTrue(first.context() != second.context());
        }
    }
}
