package com.chua.common.support.lang.placeholder;

import com.chua.common.support.objects.DefaultObjectContext;
import com.chua.common.support.objects.ObjectContext;
import com.chua.common.support.objects.environment.DefaultEnvironment;
import com.chua.common.support.objects.environment.Environment;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link EnvironmentPlaceholderResolver} 门户测试。
 *
 * <p>门户入口 = SPI 按名取 {@code environment} 实现、直接 {@code new} 绑环境、
 * {@link Environment} 默认方法与 {@link ObjectContext} 默认方法四条路径；
 * 环境为真实 {@link DefaultEnvironment}，断言落在业务结论上：
 * 环境值优先于默认值、缺失回落默认值并转换、函数/三元/数组求值、
 * 整段文本多占位、{@code #{...}} 经表达式链、null 归一、注册表只含预期别名。
 * 独立使用路径不依赖 Spring（本类路径未装配 spring-starter）。</p>
 */
class EnvironmentPlaceholderPortalTest {

    private static Environment env() {
        return new DefaultEnvironment(Map.of(
                "server.port", "9090",
                "app.name", "demo",
                "feature.on", "true",
                "ratio", "0.5",
                "items", "[a,b,c]",
                "props", "{k1:v1,k2:v2}"));
    }

    private static EnvironmentPlaceholderResolver portal(Environment environment) {
        return new EnvironmentPlaceholderResolver(environment);
    }

    @Test
    void spiRegistrationExposesEnvironmentAndSystem() {
        Set<String> names = ServiceProvider.of(PlaceholderResolver.class).getExtensions();
        assertTrue(names.contains("ENVIRONMENT"), "注册表必须含 ENVIRONMENT，实际 " + names);
        assertTrue(names.contains("SYSTEM"), "注册表必须含 SYSTEM，实际 " + names);
        PlaceholderResolver resolver = ServiceProvider.of(PlaceholderResolver.class).getExtension("environment");
        assertNotNull(resolver, "environment 门户必须可经 SPI 取到");
        assertTrue(resolver instanceof EnvironmentPlaceholderResolver);
        assertNotNull(ServiceProvider.of(PlaceholderResolver.class).getExtension("system"),
                "system 解析器必须可经 SPI 取到（同包扫描或索引）");
    }

    @Test
    void environmentValueWinsAndDefaultFallsBackWithConversion() {
        EnvironmentPlaceholderResolver resolver = portal(env());
        assertEquals("9090", resolver.resolvePlaceholder("${server.port:8080}"),
                "环境已有值必须优先于默认值");
        assertEquals("8080", resolver.resolvePlaceholder("${missing.port:8080}"),
                "缺失时默认值必须回落");
        assertEquals(Integer.valueOf(9090), resolver.resolve("${server.port:8080}", Integer.class));
        assertEquals(Integer.valueOf(8080), resolver.resolve("${missing.port:8080}", Integer.class),
                "缺失默认值必须按目标类型转换");
        assertEquals("demo", resolver.resolvePlaceholder("app.name"), "裸键名必须直查环境");
        assertEquals("9090", resolver.getProperty("server.port"), "getProperty 走环境直查");
    }

    @Test
    void functionsTernaryAndArrayAccessResolve() {
        EnvironmentPlaceholderResolver resolver = portal(env());
        assertEquals("DEMO", resolver.resolvePlaceholder("${upper(demo)}"), "函数 upper 必须可用");
        assertEquals("demo", resolver.resolvePlaceholder("${lower(DEMO)}"), "函数 lower 必须可用");
        assertEquals("success", resolver.resolvePlaceholder("${feature.on ? 'success' : 'failed'}"),
                "三元条件走环境变量时必须判真（变量名经环境直查）");
        assertEquals("b", resolver.resolvePlaceholder("items[1]"), "数组下标必须取值");
        assertEquals("v2", resolver.resolvePlaceholder("props[k2]"), "Map 字段必须取值");
        String len = resolver.resolvePlaceholder("${length(demo)}");
        assertEquals("4", len, "函数 length 必须返回文本长度");
        assertEquals(Integer.valueOf(4), resolver.resolve("${length(demo)}", Integer.class),
                "函数结果必须可按目标类型转换");
    }

    @Test
    void textResolutionCoversMultiplePlaceholders() {
        String resolved = portal(env()).resolveText("port=${server.port:8080},name=${app.name},missing=${nope:fb}");
        assertEquals("port=9090,name=demo,missing=fb", resolved,
                "整段文本必须逐个展开且各用默认值口径");
    }

    @Test
    void spelExpressionGoesThroughExpressionChain() {
        // 无 Spring 时经默认表达式实现：未知变量回落内层文本（不得伪造求值、不得抛异常）
        String value = portal(env()).resolvePlaceholder("#{app.name}");
        assertEquals("app.name", value,
                "#{app.name} 无变量时默认链必须回落内层文本，实际 " + value);
    }

    @Test
    void environmentAndObjectContextDefaultMethodsReachSamePortal() {
        Environment environment = env();
        assertEquals("9090", environment.resolvePlaceholder("${server.port:8080}"),
                "Environment 默认方法必须直达门户");
        assertEquals("port=9090", environment.resolvePlaceholders("port=${server.port}"));

        ObjectContext context = new DefaultObjectContext();
        context.getEnvironment().setProperty("server.port", "9090");
        assertEquals("9090", context.resolvePlaceholder("${server.port:8080}"),
                "ObjectContext 默认方法必须经其 Environment 直达门户");
        assertEquals("name=demo", context.resolvePlaceholders("name=${app.name:demo}"));
    }

    @Test
    void nullInputsReturnNullAndMissingWithoutDefaultReturnsNull() {
        EnvironmentPlaceholderResolver resolver = portal(env());
        assertNull(resolver.resolvePlaceholder(null));
        assertNull(resolver.resolvePlaceholder("${missing}"), "无默认值且缺失必须返回 null");
        assertNull(resolver.resolve(null, String.class));
        assertNull(resolver.resolveText(null));
        assertNull(resolver.getProperty(null));
        assertThrows(IllegalArgumentException.class, () -> new EnvironmentPlaceholderResolver(null),
                "null 环境必须拒绝构造（不得静默回落系统属性）");
    }
}
