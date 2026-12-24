package com.chua.jvppeteer.support.browser;

import com.chua.common.support.browser.BrowserEngine;
import com.chua.common.support.browser.BrowserOptions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PupperBrowserEngine} 门户测试：经 {@link BrowserEngine#of(String)} 按名取引擎，
 * 断言关闭后的生命周期拒绝语义（不启动浏览器、不拉起本机 Chromium）。
 *
 * @author CH
 * @since 4.0.0.51
 */
class BrowserEnginePortalTest {

    /**
     * 关闭后的引擎必须拒绝再打开页面，并明确说明已关闭（覆盖 jvppeteer / pupper 两个别名）。
     */
    @Test
    void closedEngineRejectsOpenPageForBothAliases() {
        for (String alias : new String[]{"jvppeteer", "pupper"}) {
            BrowserEngine engine = BrowserEngine.of(alias);
            engine.close();
            IllegalStateException error = assertThrows(IllegalStateException.class,
                    () -> engine.openPage(new BrowserOptions()),
                    alias + " 关闭后 openPage 必须显式失败");
            assertTrue(error.getMessage().contains("已关闭"),
                    alias + " 关闭错误信息应说明已关闭，实际 " + error.getMessage());
        }
    }
}
