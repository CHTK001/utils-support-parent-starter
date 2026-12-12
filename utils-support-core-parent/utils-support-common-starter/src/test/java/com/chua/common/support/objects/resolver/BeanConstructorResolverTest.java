package com.chua.common.support.objects.resolver;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.lang.annotation.Annotation;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@link BeanConstructorResolver} 门户测试：default 兜底解析器的类型优先口径。
 *
 * <p>门户入口 = {@code ServiceProvider.of(BeanConstructorResolver.class).getExtension("default")}；
 * 解析顺序为类型查找优先、取不到再按名查找、两者皆无返回 null；
 * provider 抛异常时吞掉并回落下一级（不把单点失败放大为整体失败）。</p>
 */
class BeanConstructorResolverTest {

    private static BeanConstructorResolver resolver() {
        BeanConstructorResolver resolver =
                ServiceProvider.of(BeanConstructorResolver.class).getExtension("default");
        assertNotNull(resolver, "default 构造解析器必须已注册");
        return resolver;
    }

    private static Annotation[] noAnnotations() {
        return new Annotation[0];
    }

    @Test
    void defaultResolverIsRegistered() {
        Set<String> names = ServiceProvider.of(BeanConstructorResolver.class).getExtensions();
        assertEquals(Set.of("DEFAULT"), names, "注册表必须只有 DEFAULT，实际 " + names);
    }

    @Test
    void typeLookupWinsOverNameLookup() {
        BeanConstructorResolver resolver = resolver();
        Object byType = resolver.resolve(String.class, "myName", noAnnotations(),
                t -> "by-type", n -> "by-name", null);
        assertEquals("by-type", byType, "类型命中时必须优先返回类型结果，不得再查名称");

        Object byName = resolver.resolve(String.class, "myName", noAnnotations(),
                t -> null, n -> "by-name", null);
        assertEquals("by-name", byName, "类型未命中必须回落名称查找");
    }

    @Test
    void missingAndNullProvidersReturnNull() {
        BeanConstructorResolver resolver = resolver();
        assertNull(resolver.resolve(String.class, "x", noAnnotations(), t -> null, n -> null, null),
                "两级皆无必须返回 null");
        assertNull(resolver.resolve(String.class, "x", noAnnotations(), null, null, null),
                "provider 为 null 时不得 NPE");
    }

    @Test
    void throwingTypeProviderFallsBackToName() {
        BeanConstructorResolver resolver = resolver();
        Object result = resolver.resolve(String.class, "x", noAnnotations(),
                t -> {
                    throw new RuntimeException("boom");
                }, n -> "fallback-name", null);
        assertEquals("fallback-name", result,
                "类型查找抛异常必须吞掉并回落名称查找，不得中断构造解析");
    }
}
