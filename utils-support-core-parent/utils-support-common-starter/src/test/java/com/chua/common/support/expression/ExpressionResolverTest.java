package com.chua.common.support.expression;

import com.chua.common.support.expression.impl.DefaultExpressionResolver;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ExpressionResolver} 门户测试：default 实现与聚合链的真实求值。
 *
 * <p>门户入口 = SPI 按名取 {@code default} 实现与静态聚合门面
 * {@link ExpressionResolvers#resolve}（按优先级链遍历，首个支持者负责）。
 * 断言落在业务结论上：注册表、isSupport 的包裹判定、变量取值、{@code #{this}} 根对象、
 * 无变量时原样返回内层文本、空表达式与 null 的归一、非包裹文本不被误解析。</p>
 *
 * <p>注：SpEL 实现（spring-starter）需 Spring 上下文，本类路径未装配，真实 SpEL 求值标未实测；
 * 聚合链在无 SpEL 时只走默认实现，口径与直接调默认实现一致。</p>
 */
class ExpressionResolverTest {

    @Test
    void defaultResolverIsRegistered() {
        Set<String> names = ServiceProvider.of(ExpressionResolver.class).getExtensions();
        assertTrue(names.contains("DEFAULT"), "注册表必须含 DEFAULT，实际 " + names);
        ExpressionResolver resolver = ServiceProvider.of(ExpressionResolver.class).getExtension("default");
        assertTrue(resolver instanceof DefaultExpressionResolver);
        assertEquals(0, resolver.getOrder(),
                "默认实现未覆写 getOrder，走接口默认 0（-100 是 @Spi 注解排序兜底口径，二者 distinct）");
    }

    @Test
    void supportRequiresSpelWrapper() {
        ExpressionResolver resolver = ServiceProvider.of(ExpressionResolver.class).getExtension("default");
        assertTrue(resolver != null && resolver.isSupport("#{name}"));
        assertEquals(false, resolver.isSupport("name"), "无包裹不得支持");
        assertEquals(false, resolver.isSupport("#{name"), "缺后缀不得支持");
        assertEquals(false, resolver.isSupport(null), "null 不得支持");
    }

    @Test
    void resolvesVariableThisAndLiteral() {
        ExpressionResolver resolver = ServiceProvider.of(ExpressionResolver.class).getExtension("default");
        Map<String, Object> variables = Map.of("name", "Tom");
        assertEquals("Tom", resolver.resolve("#{name}", "root", variables),
                "变量名必须优先从上下文变量取值");
        assertEquals("rootobj", resolver.resolve("#{this}", "rootobj", variables),
                "this 必须返回根对象字符串");
        assertEquals("foo.bar", resolver.resolve("#{foo.bar}", null, variables),
                "无对应变量时返回内层文本原样（复杂表达式由 SpEL 实现负责）");
        assertNull(resolver.resolve("#{}", "r", variables), "空包裹必须返回 null");
        assertNull(resolver.resolve(null, "r", variables), "null 表达式必须返回 null");
    }

    @Test
    void aggregateChainFallsThroughToDefault() {
        assertEquals("Tom", ExpressionResolvers.resolve("#{name}", "root", Map.of("name", "Tom")));
        assertEquals("foo.bar", ExpressionResolvers.resolve("#{foo.bar}", null, Map.of()),
                "聚合链无变量时必须回落默认实现的内层文本口径");
        assertNull(ExpressionResolvers.resolve("plain", "root", Map.of()),
                "非包裹文本无解析器支持时必须返回 null，不得原样返回冒充已解析");
        assertNull(ExpressionResolvers.resolve(null, "root", Map.of()));
    }
}
