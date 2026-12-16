package com.chua.playwright.support.browser;

import com.chua.common.support.browser.BrowserEngine;
import com.chua.common.support.browser.BrowserOptions;
import com.chua.common.support.browser.BrowserPage;
import com.chua.common.support.spi.annotations.ConditionalOnClass;
import com.chua.common.support.spi.annotations.Spi;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;

import java.nio.file.Path;

/**
 * Playwright SPI 实现。
 *
 * <p>保持与通用 {@link BrowserEngine} 约定一致，浏览器在第一次 {@link #openPage(BrowserOptions)}
 * 时按需启动；调用方负责 {@link #close()} 清理资源。</p>
 *
 * <p>页面适配由 {@link PlaywrightPageAdapter} 承担，与云端会话实现
 * （{@code HyperbrowserBrowserEngine}）共用同一份页面逻辑。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi("playwright")
@ConditionalOnClass("com.microsoft.playwright.Playwright")
public class PlaywrightBrowserEngine implements BrowserEngine {

    private Playwright playwright;
    private Browser browser;
    private volatile boolean closed;

    @Override
    public BrowserPage openPage(BrowserOptions options) {
        if (closed) {
            throw new IllegalStateException("Playwright 浏览器引擎已关闭");
        }
        ensureStarted(options);
        BrowserContext context = browser.newContext();
        Page page = context.newPage();
        return new PlaywrightPageAdapter(context, page, true);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (browser != null) {
            browser.close();
            browser = null;
        }
        if (playwright != null) {
            playwright.close();
            playwright = null;
        }
    }

    /**
     * ensure Started
     * @param options 参数
     * @return 返回值
     */
    private void ensureStarted(BrowserOptions options) {
        if (browser != null) {
            return;
        }
        BrowserType.LaunchOptions launchOptions = new BrowserType.LaunchOptions();
        if (options != null) {
            launchOptions.setHeadless(options.isHeadless());
            if (options.getArgs() != null && !options.getArgs().isEmpty()) {
                launchOptions.setArgs(options.getArgs());
            }
            if (options.getExecutablePath() != null && !options.getExecutablePath().isBlank()) {
                launchOptions.setExecutablePath(Path.of(options.getExecutablePath()));
            }
        } else {
            launchOptions.setHeadless(true);
        }
        playwright = Playwright.create();
        browser = playwright.chromium().launch(launchOptions);
    }
}
