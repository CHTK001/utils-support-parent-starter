package com.chua.playwright.support.browser;

import com.chua.common.support.browser.BrowserPage;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PlaywrightBrowserEngine} / {@link HyperbrowserBrowserEngine} 门户测试：
 * 引擎可经 SPI 按名取到、页面适配器方法集合与 {@link BrowserPage} 契约一致。
 *
 * <p>只做静态契约断言（不启动浏览器、不拉真实浏览器）：</p>
 * <ul>
 *   <li>按名 {@code playwright} / {@code hyperbrowser} 经 {@link ServiceProvider} 能取到引擎；</li>
 *   <li>{@link PlaywrightPageAdapter} 覆写了 {@link BrowserPage} 的全部契约方法
 *   （契约新增方法而适配器没跟上 → 红）；</li>
 *   <li>默认方法（{@code navigateEarly}、{@code evaluate(String)} 等）在接口上仍存在
 *   （删默认方法会让只实现少数方法的适配器编译不过，适配器签名即证据）。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
class BrowserEnginePortalTest {

    /**
     * SPI 按名可取到两个引擎（common 索引 + playwright 索引各一份）。
     */
    @Test
    void enginesAreDiscoverableByName() {
        assertNotNull(ServiceProvider.of(com.chua.common.support.browser.BrowserEngine.class).getNewExtension("playwright"),
                "playwright 引擎必须可经 SPI 取到");
        assertNotNull(ServiceProvider.of(com.chua.common.support.browser.BrowserEngine.class).getNewExtension("hyperbrowser"),
                "hyperbrowser 引擎必须可经 SPI 取到");
        assertNotNull(com.chua.common.support.browser.BrowserEngine.of("playwright"),
                "BrowserEngine.of(playwright) 必须能取到");
    }

    /**
     * 页面适配器方法集合与 BrowserPage 契约一致（契约新增抽象方法必须被适配器覆写）。
     *
     * <p>契约分两类：抽象方法适配器必须覆写（缺一个编译不过，此处断言覆盖关系）；
     * 默认方法（{@code evaluate(String)}、{@code fill} 等）允许适配器不覆写——
     * 接口默认实现即行为，断言只锁「抽象方法全覆写 + 适配器直接实现接口」，
     * 不把「没覆写默认方法」误判成缺失（playwright 适配器有意不覆写
     * {@code fill/exists/text/texts/attribute/waitForSelector/fetchText/scrollTo}，
     * 走接口默认实现，这是实测的设计而非遗漏）。</p>
     */
    @Test
    void pageAdapterImplementsEveryContractMethod() {
        Set<String> abstractContract = declaredSignatures(BrowserPage.class, true);
        Set<String> adapter = declaredSignatures(PlaywrightPageAdapter.class, false);
        Set<String> missing = abstractContract.stream()
                .filter(s -> !adapter.contains(s))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        assertTrue(missing.isEmpty(),
                "PlaywrightPageAdapter 未覆写 BrowserPage 抽象契约方法: " + missing);
        assertTrue(adapter.size() >= abstractContract.size(),
                "适配器签名数应不少于抽象契约: adapter=" + adapter.size() + " contract=" + abstractContract.size());
        assertEquals(true, Arrays.asList(PlaywrightPageAdapter.class.getInterfaces()).contains(BrowserPage.class),
                "适配器必须直接实现 BrowserPage");
    }

    /**
     * 取类上声明的方法签名集（名称 + 参数类型简单名）。
     *
     * @param type            目标类
     * @param abstractOnly    只取抽象方法（接口契约判定用）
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