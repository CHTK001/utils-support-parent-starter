package com.chua.common.support.objects.inject;

import com.chua.common.support.objects.annotation.AutoInject;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BeanDefinitionServiceInjector} 门户测试：{@code @AutoInject} 字段注入。
 *
 * <p>门户入口 = {@code ServiceProvider.of(BeanDefinitionServiceInjector.class).getExtension("default")}；
 * 注入器只返回应注入的值（字段赋值由容器做）。断言落在「按名优先于按类型、
 * required 缺失抛 IllegalStateException、optional 缺失回 null、空参回 null、
 * 无注解字段不支持」上，查找回调用真实函数（模拟容器 provider），不 mock 产品逻辑。</p>
 */
class BeanDefinitionServiceInjectorTest {

    static class Dep {
    }

    static class FieldBean {
        @AutoInject
        private Dep dep;
        @AutoInject("byName")
        private Dep named;
        @AutoInject(required = false)
        private Dep optional;
        private Dep plain;
    }

    private static BeanDefinitionServiceInjector injector() {
        BeanDefinitionServiceInjector injector =
                ServiceProvider.of(BeanDefinitionServiceInjector.class).getExtension("default");
        assertNotNull(injector, "default 服务注入器必须已注册");
        return injector;
    }

    @Test
    void defaultInjectorIsRegistered() {
        Set<String> names = ServiceProvider.of(BeanDefinitionServiceInjector.class).getExtensions();
        assertEquals(Set.of("DEFAULT"), names, "注册表必须只有 DEFAULT，实际 " + names);
    }

    @Test
    void supportJudgedByAnnotationPresence() throws Exception {
        BeanDefinitionServiceInjector injector = injector();
        assertTrue(injector.isSupport(FieldBean.class.getDeclaredField("dep"), null));
        assertTrue(injector.isSupport(FieldBean.class.getDeclaredField("named"), null));
        assertFalse(injector.isSupport(FieldBean.class.getDeclaredField("plain"), null),
                "无 @AutoInject 的字段不得支持");
        assertFalse(injector.isSupport(null, null), "null 字段不得支持");
    }

    @Test
    void nameLookupWinsOverTypeLookup() throws Exception {
        BeanDefinitionServiceInjector injector = injector();
        FieldBean bean = new FieldBean();
        Dep byType = new Dep();
        Dep byName = new Dep();
        Field named = FieldBean.class.getDeclaredField("named");
        Object value = injector.inject(named, bean, null, n -> byName, t -> byType);
        assertSame(byName, value, "注解指定名称时必须按名查找，不得按类型覆盖");
    }

    @Test
    void typeLookupWhenNoNameGiven() throws Exception {
        BeanDefinitionServiceInjector injector = injector();
        Dep byType = new Dep();
        Field dep = FieldBean.class.getDeclaredField("dep");
        Object value = injector.inject(dep, new FieldBean(), null, n -> null, t -> byType);
        assertSame(byType, value, "未指定名称时必须按字段类型查找");
    }

    @Test
    void requiredMissingThrowsAndOptionalMissingReturnsNull() throws Exception {
        BeanDefinitionServiceInjector injector = injector();
        FieldBean bean = new FieldBean();
        Field dep = FieldBean.class.getDeclaredField("dep");
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> injector.inject(dep, bean, null, n -> null, t -> null),
                "required=true 且找不到 Bean 必须抛 IllegalStateException");
        assertTrue(String.valueOf(error.getMessage()).contains("dep"),
                "错误信息必须带字段名，实际 " + error.getMessage());

        Field optional = FieldBean.class.getDeclaredField("optional");
        assertNull(injector.inject(optional, bean, null, n -> null, t -> null),
                "required=false 时找不到必须回 null 而不是抛错");
        assertNull(injector.inject(dep, null, null, n -> "x", t -> new Dep()),
                "bean 为 null 必须回 null 而不是 NPE");
    }
}
