package com.chua.common.support.objects.inject;

import com.chua.common.support.objects.annotation.AutoInject;
import com.chua.common.support.objects.annotation.ConfigValue;
import com.chua.common.support.objects.environment.DefaultEnvironment;
import com.chua.common.support.objects.environment.Environment;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BeanDefinitionConfigInjector} 门户测试：{@code @ConfigValue} 字段注入判定。
 *
 * <p>门户入口 = {@code ServiceProvider.of(BeanDefinitionConfigInjector.class).getExtension("default")}；
 * 注入器只回原始表达式/默认值字符串（{@code ${}} 占位解析在容器层统一做，
 * 本类据实断言不解析）。方法级 {@code isSupport} 扫描参数注解，
 * 但 {@code @ConfigValue} 的 {@code @Target} 不含 PARAMETER，实际恒 false，一并断言以防误改。</p>
 */
class BeanDefinitionConfigInjectorTest {

    static class CfgBean {
        @ConfigValue("${server.port:8080}")
        private String port;
        @ConfigValue(defaultValue = "def-val")
        private String name;
        @ConfigValue
        private String bare;
        private String plain;

        @ConfigValue("${app.name:demo}")
        public void configure(String appName) {
        }
    }

    private static BeanDefinitionConfigInjector injector() {
        BeanDefinitionConfigInjector injector =
                ServiceProvider.of(BeanDefinitionConfigInjector.class).getExtension("default");
        assertNotNull(injector, "default 配置注入器必须已注册");
        return injector;
    }

    private static Environment env() {
        return new DefaultEnvironment(Map.of("app.name", "real-app"));
    }

    @Test
    void defaultInjectorIsRegistered() {
        Set<String> names = ServiceProvider.of(BeanDefinitionConfigInjector.class).getExtensions();
        assertEquals(Set.of("DEFAULT"), names, "注册表必须只有 DEFAULT，实际 " + names);
    }

    @Test
    void fieldSupportAndRawValueInjection() throws Exception {
        BeanDefinitionConfigInjector injector = injector();
        CfgBean bean = new CfgBean();
        Field port = CfgBean.class.getDeclaredField("port");
        Field name = CfgBean.class.getDeclaredField("name");
        Field plain = CfgBean.class.getDeclaredField("plain");

        assertTrue(injector.isSupport(port, null), "带 @ConfigValue 的字段必须支持");
        assertFalse(injector.isSupport(plain, null), "无注解字段不得支持");
        assertFalse(injector.isSupport((Field) null, null), "null 字段不得支持");

        // 注入器回原始表达式不解析：占位符原样返回，容器层再解析
        assertEquals("${server.port:8080}", injector.inject(port, bean, null, env()),
                "字段注入必须回原始表达式（解析在容器层）");
        assertEquals("def-val", injector.inject(name, bean, null, env()),
                "只有默认值时必须回默认值");
        assertNull(injector.inject(plain, bean, null, env()), "无注解字段注入必须回 null");
        assertNull(injector.inject(port, null, null, env()), "bean 为 null 必须回 null");
        assertNull(injector.inject(port, bean, null, null), "环境为 null 必须回 null");
    }

    @Test
    void methodSupportIsAlwaysFalseForParameterAnnotations() throws Exception {
        BeanDefinitionConfigInjector injector = injector();
        Method configure = CfgBean.class.getDeclaredMethod("configure", String.class);
        // @ConfigValue 的 @Target={FIELD,METHOD} 不含 PARAMETER：
        // isSupport(Method) 扫参数必然恒 false（方法级 @ConfigValue 不被此路径识别）
        assertFalse(injector.isSupport(configure, null),
                "方法级注入在本实现恒不支持（@Target 不含 PARAMETER）");
        assertNull(injector.inject(configure, new CfgBean(), null, env()),
                "不支持的方法注入必须回 null 而非抛错");
    }

    @Test
    void bareConfigValueWithoutValueOrDefaultReturnsNull() throws Exception {
        BeanDefinitionConfigInjector injector = injector();
        Field bare = CfgBean.class.getDeclaredField("bare");
        assertTrue(injector.isSupport(bare, null));
        assertNull(injector.inject(bare, new CfgBean(), null, env()),
                "既无 value 又无 defaultValue 时回 null（键名推断在容器层）");
    }
}
