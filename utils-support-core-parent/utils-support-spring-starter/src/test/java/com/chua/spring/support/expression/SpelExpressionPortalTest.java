package com.chua.spring.support.expression;

import com.chua.common.support.expression.ExpressionResolver;
import com.chua.common.support.expression.ExpressionResolvers;
import com.chua.common.support.lang.placeholder.EnvironmentPlaceholderResolver;
import com.chua.common.support.lang.placeholder.PlaceholderResolver;
import com.chua.common.support.objects.environment.DefaultEnvironment;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.spring.support.configuration.SpringBeanUtils;
import com.chua.spring.support.lang.placeholder.SpelPlaceholderResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SpelExpressionResolver} 真实 SpEL 求值门户测试。
 *
 * <p>门户入口 = SPI 按名取 {@code spel} 实现、静态聚合链
 * {@link ExpressionResolvers#resolve}、{@link SpelPlaceholderResolver} 委托
 * 与 common 的 {@link EnvironmentPlaceholderResolver}（Spring 类路径下）四条路径；
 * 真实链路：起真实 {@link AnnotationConfigApplicationContext} 注册
 * {@code config} Bean 并经 {@link SpringBeanUtils#setApplicationContext} 接线，
 * 断言：注册表、纯表达式算术/三目/字符串方法、根对象属性、上下文变量、
 * {@code @beanName} Bean 引用、坏表达式回 null、非包裹文本不被误解析。
 * 不 mock 产品逻辑；Bean 为测试夹具（真实 Spring 容器实例）。
 * 本轮实测修真缺陷：退化表达式 {@code #{}} 在 SpEL 与默认实现里
 * substring 越界抛 {@code StringIndexOutOfBoundsException}——现两处
 * {@code resolve} 先经 {@code isSupport} 守卫再剥包裹，坏输入统一回 null。</p>
 */
class SpelExpressionPortalTest {

    /** 测试用配置 Bean：timeout 供 @beanName 方法调用断言。 */
    static class BeanConfig {
        private int timeout = 30;

        public int getTimeout() {
            return timeout;
        }

        public void setTimeout(int timeout) {
            this.timeout = timeout;
        }
    }

    /** 根对象夹具：name 供属性访问断言。 */
    static class RootBean {
        private final String name = "root-name";

        public String getName() {
            return name;
        }
    }

    @Configuration
    static class TestConfig {
        @Bean(name = "config")
        BeanConfig config() {
            return new BeanConfig();
        }
    }

    @AfterEach
    void clearContext() {
        SpringBeanUtils.clearApplicationContext();
    }

    private static ExpressionResolver spel() {
        ExpressionResolver resolver = ServiceProvider.of(ExpressionResolver.class).getExtension("spel");
        assertNotNull(resolver, "spel 实现必须已注册");
        assertEquals(SpelExpressionResolver.class, resolver.getClass());
        return resolver;
    }

    @Test
    void spelIsRegisteredAndSupportJudged() {
        Set<String> names = ServiceProvider.of(ExpressionResolver.class).getExtensions();
        assertTrue(names.contains("SPEL"), "注册表必须含 SPEL，实际 " + names);
        ExpressionResolver resolver = spel();
        // getOrder() 走接口默认 0（与 common 默认实现同口径，已由 ExpressionResolverTest 锁死）；
        // @Spi(order=100) 是注解排序口径，聚合链按 SpiOrder 排序后 SpEL 仍在默认实现之前
        assertEquals(0, resolver.getOrder(), "SpEL 实现未覆写 getOrder，走接口默认 0");
        assertTrue(resolver.isSupport("#{1+1}"));
        assertEquals(false, resolver.isSupport("plain"), "无包裹不得支持");
        assertEquals(false, resolver.isSupport("#{1+1"), "缺后缀不得支持");
        assertEquals(false, resolver.isSupport(null));
    }

    @Test
    void evaluatesArithmeticTernaryStringAndRootAndVariables() {
        ExpressionResolver resolver = spel();
        assertEquals("2", resolver.resolve("#{1+1}", null, Map.of()), "算术必须真求值");
        assertEquals("yes", resolver.resolve("#{true ? 'yes' : 'no'}", null, Map.of()),
                "三目运算必须真求值");
        assertEquals("ABC", resolver.resolve("#{'abc'.toUpperCase()}", null, Map.of()),
                "字符串方法调用必须真求值");
        assertEquals("root-name", resolver.resolve("#{name}", new RootBean(), Map.of()),
                "根对象属性必须可达");
        // SpEL 变量引用语法为 #name；裸 name 在无根对象时无属性可达，须回 null 不得伪造
        assertEquals("Tom", resolver.resolve("#{#name}", null, Map.of("name", "Tom")),
                "上下文变量必须经 #name 语法可达");
        assertNull(resolver.resolve("#{name}", null, Map.of("name", "Tom")),
                "裸变量名无根对象时必须回 null，不得冒充已解析");
    }

    @Test
    void resolvesBeanReferenceThroughRealSpringContext() {
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext(TestConfig.class)) {
            SpringBeanUtils.setApplicationContext(ctx);
            ExpressionResolver resolver = spel();
            assertEquals("30", resolver.resolve("#{@config.getTimeout()}", null, Map.of()),
                    "@beanName 方法调用必须经真实 Spring 容器求值");
            assertEquals("30", ExpressionResolvers.resolve("#{@config.getTimeout()}", null, Map.of()),
                    "聚合链必须同样命中 SpEL 并求值（高优先级优先于默认兜底）");
            PlaceholderResolver placeholder = ServiceProvider.of(PlaceholderResolver.class).getExtension("spel");
            assertNotNull(placeholder, "spel 占位符解析器必须已注册");
            assertEquals(SpelPlaceholderResolver.class, placeholder.getClass());
            assertEquals("30", placeholder.resolvePlaceholder("#{@config.getTimeout()}"),
                    "SpelPlaceholderResolver 必须委托同一 SpEL 链求值");
            EnvironmentPlaceholderResolver portal = new EnvironmentPlaceholderResolver(
                    new DefaultEnvironment(Map.of("app.name", "demo")));
            assertEquals("30", portal.resolvePlaceholder("#{@config.getTimeout()}"),
                    "common 门户在 Spring 类路径下必须经表达式链命中 SpEL");
        }
    }

    @Test
    void badExpressionAndNonWrappedTextReturnNull() {
        ExpressionResolver resolver = spel();
        assertNull(resolver.resolve("#{", null, Map.of()), "未闭合必须回 null，不得抛异常冒充已解析");
        assertNull(resolver.resolve("#{noSuchMethod()}", null, Map.of()),
                "坏表达式求值失败必须回 null");
        assertNull(ExpressionResolvers.resolve("plain", "root", Map.of()),
                "非包裹文本聚合链必须回 null（不得原样返回冒充已解析）");
        assertNull(ExpressionResolvers.resolve(null, "root", Map.of()));
    }

    @Test
    void placeholderResolverIgnoresNonSpelText() {
        PlaceholderResolver placeholder = new SpelPlaceholderResolver();
        assertNull(placeholder.resolvePlaceholder("${server.port:8080}"),
                "${} 文本必须交回链中其它解析器（environment 门户）");
        assertNull(placeholder.getProperty("server.port"), "占位符解析器不直接查属性键");
    }
}
