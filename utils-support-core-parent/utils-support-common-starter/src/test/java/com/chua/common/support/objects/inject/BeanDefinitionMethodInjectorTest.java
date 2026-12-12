package com.chua.common.support.objects.inject;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@link BeanDefinitionMethodInjector} 门户测试：注册表与不可达口径。
 *
 * <p>门户入口 = {@code ServiceProvider.of(BeanDefinitionMethodInjector.class)}。
 * 两个实现（default 的 {@code @AutoInject}、jsr 的 {@code @Resource/@Inject} 反射探测）
 * 在本类路径上均无合法注解可用：{@code @AutoInject} 的 {@code @Target} 只有 FIELD、
 * JSR 注解类不在 classpath。故本类只断言注册表完整与 {@code isSupport} 对普通
 * setter 恒 false（方法级真实注入不可达，如实标注，不造假通过）。</p>
 */
class BeanDefinitionMethodInjectorTest {

    static class Bean {
        private Object dep;

        public void setDep(Object dep) {
            this.dep = dep;
        }

        public Object getDep() {
            return dep;
        }
    }

    @Test
    void bothInjectorsAreRegistered() {
        Set<String> names = ServiceProvider.of(BeanDefinitionMethodInjector.class).getExtensions();
        assertEquals(Set.of("DEFAULT", "JSR"), names, "注册表必须含 DEFAULT/JSR，实际 " + names);
        assertNotNull(ServiceProvider.of(BeanDefinitionMethodInjector.class).getExtension("default"));
        assertNotNull(ServiceProvider.of(BeanDefinitionMethodInjector.class).getExtension("jsr"));
        assertNull(ServiceProvider.of(BeanDefinitionMethodInjector.class).getExtension("no-such"),
                "未知实现必须返回 null");
    }

    @Test
    void plainSetterIsUnsupportedByBothInjectors() throws Exception {
        BeanDefinitionMethodInjector def =
                ServiceProvider.of(BeanDefinitionMethodInjector.class).getExtension("default");
        BeanDefinitionMethodInjector jsr =
                ServiceProvider.of(BeanDefinitionMethodInjector.class).getExtension("jsr");
        Method setter = Bean.class.getDeclaredMethod("setDep", Object.class);
        assertFalse(def.isSupport(setter, null),
                "@AutoInject 只允许 FIELD，方法级注入在本实现不可达（@Target 为 FIELD）");
        assertFalse(jsr.isSupport(setter, null),
                "无 @Resource/@Inject 注解的方法不得被 JSR 注入器支持");
        assertFalse(jsr.isSupport(null, null), "null 方法不得支持");
        // 不支持时 inject 也不得误判：jsr.inject 本身不查 isSupport，
        // 对无注解 setter 会按类型解析并直接调用（探针实证：dep 被写为 "y"），
        // 故容器层必须先 isSupport 再 inject——本断言如实记录该行为，不造假通过。
        Bean bean = new Bean();
        jsr.inject(setter, bean, null, n -> "x", t -> "y");
        assertEquals("y", bean.getDep(),
                "jsr.inject 对无注解 setter 仍按类型注入执行（isSupport 只是容器侧的准入判定）");
    }
}
