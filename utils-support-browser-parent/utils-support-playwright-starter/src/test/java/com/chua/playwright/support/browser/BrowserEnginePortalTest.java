package com.chua.playwright.support.browser;

import com.chua.common.support.browser.BrowserEngine;
import com.chua.common.support.browser.BrowserOptions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PlaywrightBrowserEngine} / {@link HyperbrowserBrowserEngine} 门户测试：
 * 经 {@link BrowserEngine#of(String)} 按名取引擎，断言关闭后的生命周期拒绝语义
 * （不启动本机浏览器、不创建云端会话）。
 *
 * @author CH
 * @since 4.0.0.51
 */
class BrowserEnginePortalTest {

    /**
     * 本地 Playwright 引擎关闭后 openPage 必须显式失败。
     */
    @Test
    void closedPlaywrightEngineRejectsOpenPage() {
        BrowserEngine engine = BrowserEngine.of("playwright");
        engine.close();
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> engine.openPage(new BrowserOptions()),
                "playwright 关闭后 openPage 必须显式失败");
        assertTrue(error.getMessage().contains("已关闭"),
                "关闭错误信息应说明已关闭，实际 " + error.getMessage());
    }

    /**
     * 云端 Hyperbrowser 引擎关闭后 openPage 不得再创建计费会话，必须显式失败。
     */
    @Test
    void closedHyperbrowserEngineRejectsOpenPage() {
        BrowserEngine engine = BrowserEngine.of("hyperbrowser");
        engine.close();
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> engine.openPage(new BrowserOptions()),
                "hyperbrowser 关闭后 openPage 必须显式失败");
        assertTrue(error.getMessage().contains("已关闭"),
                "关闭错误信息应说明已关闭，实际 " + error.getMessage());
    }
}
