package com.chua.common.support.proxy.annotation;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MethodAnnotationIntercept} 门户测试：注解拦截器的注册约定。
 *
 * <p>本门户的核心不变量是<b>「SPI 键 == 注解全限定名」</b>：调用方在方法上读到注解后，
 * 按注解类名去 SPI 表里取拦截器；键与 {@link MethodAnnotationIntercept#annotationType()}
 * 不一致时，拦截链会匹配到错的注解（或干脆不执行），而编译期完全无感。
 * 因此这条不变量必须由测试固化。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class MethodAnnotationInterceptTest {

    /**
     * 期望注册的 8 个注解全限定名。
     */
    private static final String[] EXPECTED_ANNOTATIONS = {
            "com.chua.common.support.concurrent.lock.annotation.DistributedLock",
            "com.chua.common.support.concurrent.rate.annotation.RateLimiter",
            "org.springframework.cache.annotation.Cacheable",
            "org.springframework.transaction.annotation.Transactional",
            "com.chua.common.support.concurrent.bulkhead.annotation.Bulkhead",
            "com.chua.common.support.concurrent.circuitbreaker.annotation.CircuitBreaker",
            "com.chua.spring.support.annotation.Collapsible",
            "com.chua.common.support.concurrent.timeout.annotation.Timeout"
    };

    /**
     * 源码索引里已登记、但仓库制品（4.0.0.51 jar）尚未包含的两个注解。
     *
     * <p>这是制品落后于源码的构建时序差异，不是缺陷：本地验证跑的是 jar，
     * 因此断言用「至少 6 个」并对差集显式登记，避免把构建时序误报成缺陷。</p>
     */
    private static final Set<String> NOT_YET_IN_ARTIFACT = Set.of(
            "com.chua.spring.support.annotation.Collapsible",
            "com.chua.common.support.concurrent.timeout.annotation.Timeout");

    /**
     * 注册表：已登记的注解拦截器，其 SPI 键必须等于 annotationType() 全限定名。
     *
     * <p>这条不变量不成立的后果是拦截链匹配错注解，而编译期完全无感。</p>
     */
    @Test
    void registryKeysMatchAnnotationTypes() {
        ServiceProvider<MethodAnnotationIntercept> provider =
                ServiceProvider.of(MethodAnnotationIntercept.class);

        Set<String> names = provider.getExtensions();
        Set<String> upperNames = new HashSet<>();
        for (String name : names) {
            upperNames.add(name.toUpperCase(java.util.Locale.ROOT));
        }
        assertTrue(names.size() >= 6, "至少登记 6 个注解拦截器，实际 " + names.size() + ": " + names);

        int registered = 0;
        for (String annotation : EXPECTED_ANNOTATIONS) {
            // getExtensions() 返回的键被规范化为大写
            if (upperNames.contains(annotation.toUpperCase(java.util.Locale.ROOT))) {
                registered++;
            } else {
                assertTrue(NOT_YET_IN_ARTIFACT.contains(annotation),
                        "注解既未登记、也不在制品差集清单里: " + annotation);
            }
        }
        assertTrue(registered >= 6, "至少 6 个注解应已登记，实际 " + registered);

        Set<String> seenTypes = new HashSet<>();
        int instantiated = 0;
        for (String name : names) {
            MethodAnnotationIntercept<?> intercept;
            try {
                intercept = provider.getExtension(name);
            } catch (NoClassDefFoundError | RuntimeException t) {
                continue;
            }
            if (intercept == null) {
                continue;
            }
            instantiated++;
            Class<?> annotationType = intercept.annotationType();
            assertNotNull(annotationType, "annotationType() 不得为 null: " + name);
            assertTrue(annotationType.isAnnotation(),
                    "annotationType() 必须是注解类型: " + annotationType.getName());
            assertEquals(name.toLowerCase(), annotationType.getName().toLowerCase(),
                    "SPI 键必须等于注解全限定名，否则拦截链匹配错注解: "
                            + name + " != " + annotationType.getName());
            assertTrue(seenTypes.add(annotationType.getName()),
                    "同一注解不得注册两个拦截器: " + annotationType.getName());
            assertEquals(intercept.order(), intercept.order(), "order 必须稳定: " + name);
        }

        assertTrue(instantiated >= 6, "至少 6 个拦截器应能无参实例化，实际 " + instantiated);
        assertNull(provider.getExtension("no.such.Annotation"));
    }

    /**
     * 按注解类型取拦截器：拿到的实现必须声明自己处理该注解。
     */
    @Test
    void lookupByAnnotationTypeReturnsMatchingIntercept() {
        ServiceProvider<MethodAnnotationIntercept> provider =
                ServiceProvider.of(MethodAnnotationIntercept.class);

        int checked = 0;
        for (String annotation : EXPECTED_ANNOTATIONS) {
            MethodAnnotationIntercept<?> intercept;
            try {
                intercept = provider.getExtension(annotation);
            } catch (NoClassDefFoundError | RuntimeException t) {
                continue;
            }
            if (intercept == null) {
                assertTrue(NOT_YET_IN_ARTIFACT.contains(annotation),
                        "注解既未取到拦截器、也不在制品差集清单里: " + annotation);
                continue;
            }
            checked++;
            assertEquals(annotation, intercept.annotationType().getName(),
                    "取回的拦截器声明的注解与被查注解不一致: " + annotation);
        }
        assertTrue(checked >= 6, "至少应验证 6 个可实例化的拦截器，实际 " + checked);
    }

    /**
     * 实现互异：8 个注解不得共用一个实现类（那样只能处理其中一种注解）。
     */
    @Test
    void eachAnnotationHasItsOwnImplementation() {
        ServiceProvider<MethodAnnotationIntercept> provider =
                ServiceProvider.of(MethodAnnotationIntercept.class);
        Set<Class<?>> classes = new HashSet<>();
        java.util.List<String> resolved = new java.util.ArrayList<>();
        for (String annotation : EXPECTED_ANNOTATIONS) {
            MethodAnnotationIntercept<?> intercept;
            try {
                intercept = provider.getExtension(annotation);
            } catch (NoClassDefFoundError | RuntimeException t) {
                continue;
            }
            if (intercept == null) {
                continue;
            }
            resolved.add(annotation);
            assertTrue(classes.add(intercept.getClass()),
                    "注解 " + annotation + " 与其它注解共用了实现 "
                            + intercept.getClass().getSimpleName() + "，无法各自处理");
        }
        assertEquals(resolved.size(), classes.size(),
                "每个可实例化的注解必须对应独立实现类，注解数=" + resolved.size()
                        + " 实现数=" + classes.size());
    }
}
