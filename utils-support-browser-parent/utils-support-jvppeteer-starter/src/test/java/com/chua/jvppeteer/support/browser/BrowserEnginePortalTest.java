package com.chua.jvppeteer.support.browser;

import com.chua.common.support.browser.BrowserPage;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PupperBrowserEngine} 门户测试：引擎可经 SPI 按名取到、页面适配器方法集合
 * 与 {@link BrowserPage} 契约一致（只做静态契约断言，不启动浏览器）。
 *
 * @author CH
 * @since 4.0.0.51
 */
class BrowserEnginePortalTest {

    /**
     * SPI 按名可取到 jvppeteer 引擎（pupper 与 jvppeteer 两个别名同实现）。
     */
    @Test
    void enginesAreDiscoverableByName() {
        assertNotNull(ServiceProvider.of(com.chua.common.support.browser.BrowserEngine.class).getNewExtension("jvppeteer"),
                "jvppeteer 引擎必须可经 SPI 取到");
        assertNotNull(ServiceProvider.of(com.chua.common.support.browser.BrowserEngine.class).getNewExtension("pupper"),
                "pupper 别名必须可经 SPI 取到");
    }

    /**
     * 页面适配器方法集合与 BrowserPage 契约一致（契约新增抽象方法必须被适配器覆写）。
     *
     * <p>契约分两类：抽象方法适配器必须覆写；默认方法允许不覆写（接口默认实现即行为，
     * 不覆写不是遗漏）。判定只锁「抽象方法全覆写 + 直接实现接口」。</p>
     */
    @Test
    void pageAdapterImplementsEveryContractMethod() throws Exception {
        Set<String> abstractContract = declaredSignatures(BrowserPage.class, true);
        Class<?> adapter = com.chua.common.support.reflection.ReflectUtils.loadClass("com.chua.jvppeteer.support.browser.PupperBrowserEngine$JvppeteerPageAdapter");
        Set<String> adapterSignatures = declaredSignatures(adapter, false);
        Set<String> missing = abstractContract.stream()
                .filter(s -> !adapterSignatures.contains(s))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        assertTrue(missing.isEmpty(),
                "JvppeteerPageAdapter 未覆写 BrowserPage 抽象契约方法: " + missing);
        assertTrue(Arrays.asList(adapter.getInterfaces()).contains(BrowserPage.class),
                "适配器必须直接实现 BrowserPage");
    }

    /**
     * 取类上声明的方法签名集（名称 + 参数类型简单名）。
     *
     * @param type         目标类
     * @param abstractOnly 只取抽象方法（接口契约判定用）
     * @return 签名集
     */
    private static Set<String> declaredSignatures(Class<?> type, boolean abstractOnly) {
        Set<String> signatures = new LinkedHashSet<>();
        for (Method method : type.getDeclaredMethods()) {
            if (method.isSynthetic() || method.isBridge()) {
                continue;
            }
            if (abstractOnly && !java.lang.reflect.Modifier.isAbstract(method.getModifiers())) {
                continue;
            }
            signatures.add(method.getName() + "(" + Arrays.stream(method.getParameterTypes())
                    .map(Class::getSimpleName)
                    .collect(Collectors.joining(",")) + ")");
        }
        return signatures;
    }
}