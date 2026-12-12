package com.chua.common.support.objects.environment;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ConfigValueExpressionResolver} 门户测试：{@code ${key:default}} 占位解析。
 *
 * <p>门户入口 = {@code ServiceProvider.of(ConfigValueExpressionResolver.class).getExtension("default")}；
 * 环境为真实 {@link DefaultEnvironment}（手动属性最高优先级）。
 * 断言落在「支持判定、命中值优先于默认、缺失回落默认并按目标类型转换、
 * 无默认且缺失返回 null、null 输入返回 null、不可转换类型回落 null」上。</p>
 */
class ConfigValueExpressionResolverTest {

    private static Environment env() {
        return new DefaultEnvironment(Map.of(
                "server.port", "9090",
                "app.name", "demo",
                "feature.on", "true",
                "ratio", "0.5"));
    }

    private static ConfigValueExpressionResolver resolver() {
        ConfigValueExpressionResolver resolver =
                ServiceProvider.of(ConfigValueExpressionResolver.class).getExtension("default");
        assertNotNull(resolver, "default 解析器必须已注册");
        return resolver;
    }

    @Test
    void defaultResolverIsRegisteredAndSupportJudged() {
        Set<String> names = ServiceProvider.of(ConfigValueExpressionResolver.class).getExtensions();
        assertEquals(Set.of("DEFAULT"), names, "注册表必须只有 DEFAULT，实际 " + names);
        ConfigValueExpressionResolver resolver = resolver();
        assertTrue(resolver.isSupport("${server.port:8080}"), "${} 占位必须支持");
        assertTrue(resolver.isSupport("${server.port}"), "无默认值的占位同样支持");
        assertFalse(resolver.isSupport("plain-text"), "普通文本不支持");
        assertFalse(resolver.isSupport("#{1+1}"), "SpEL 风格表达式本实现不支持");
        assertFalse(resolver.isSupport(null), "null 不支持");
        assertFalse(resolver.isSupport("${unclosed"), "未闭合占位不支持");
    }

    @Test
    void presentValueWinsOverDefaultAndConverts() {
        ConfigValueExpressionResolver resolver = resolver();
        Environment env = env();
        assertEquals("9090", resolver.resolve("${server.port:8080}", String.class, env),
                "环境已有值必须优先于默认值");
        assertEquals(Integer.valueOf(9090), resolver.resolve("${server.port:8080}", Integer.class, env),
                "字符串值必须按目标类型转 Integer");
        assertEquals(Boolean.TRUE, resolver.resolve("${feature.on:false}", Boolean.class, env));
        assertEquals(Double.valueOf(0.5), resolver.resolve("${ratio:1.5}", Double.class, env));
        assertEquals("demo", resolver.resolve("${app.name}", String.class, env));
    }

    @Test
    void missingKeyFallsBackToDefaultWithConversion() {
        ConfigValueExpressionResolver resolver = resolver();
        Environment env = env();
        assertEquals(Integer.valueOf(8080), resolver.resolve("${missing.port:8080}", Integer.class, env),
                "缺失时默认值必须按 Integer 转换");
        assertEquals("fallback", resolver.resolve("${missing.name:fallback}", String.class, env));
        assertEquals(Boolean.TRUE, resolver.resolve("${feature.off:true}", Boolean.class, env));
        assertEquals(Double.valueOf(1.5), resolver.resolve("${no.ratio:1.5}", Double.class, env));
    }

    @Test
    void missingWithoutDefaultAndNullInputsReturnNull() {
        ConfigValueExpressionResolver resolver = resolver();
        Environment env = env();
        assertNull(resolver.resolve("${missing}", String.class, env),
                "无默认值且缺失必须返回 null");
        assertNull(resolver.resolve(null, String.class, env), "null 表达式必须返回 null");
        assertNull(resolver.resolve("${server.port}", String.class, null), "null 环境必须返回 null");
        // 不可转换目标类型：转换失败后按契约回 null，不抛异常冒充已解析
        assertNull(resolver.resolve("${server.port:8080}", UUID.class, env),
                "不可转换类型必须回 null");
    }
}
