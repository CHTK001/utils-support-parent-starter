package com.chua.playwright.support.browser;

import com.chua.common.support.browser.BrowserEngine;
import com.chua.common.support.browser.BrowserOptions;
import com.chua.common.support.browser.BrowserPage;
import com.chua.common.support.browser.BrowserResponse;
import com.chua.common.support.spi.annotations.ConditionalOnClass;
import com.chua.common.support.spi.annotations.Spi;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.Cookie;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Playwright SPI 实现。
 *
 * <p>保持与通用 {@link BrowserEngine} 约定一致，浏览器在第一次 {@link #openPage(BrowserOptions)}
 * 时按需启动；调用方负责 {@link #close()} 清理资源。</p>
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
        return new PlaywrightPageAdapter(context, page);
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

    private static final class PlaywrightPageAdapter implements BrowserPage {
        private final BrowserContext context;
        private final Page page;

        private PlaywrightPageAdapter(BrowserContext context, Page page) {
            this.context = context;
            this.page = page;
        }

        @Override
        public String url() {
            return page.url();
        }

        @Override
        public String title() {
            return page.title();
        }

        @Override
        public String content() {
            return page.content();
        }

        @Override
        public void navigate(String url) {
            page.navigate(url);
        }

        @Override
        public String evaluate(String expression, boolean awaitPromise) {
            Object value = page.evaluate(expression);
            return value == null ? null : String.valueOf(value);
        }

        @Override
        public Object evaluateJson(String expression, boolean awaitPromise) {
            return page.evaluate(expression);
        }

        @Override
        public Object evaluateJson(String expression, Object arg, boolean awaitPromise) {
            return page.evaluate(expression, arg);
        }

        @Override
        public void click(String selector) {
            page.click(selector);
        }

        @Override
        public void focus(String selector) {
            page.focus(selector);
        }

        @Override
        public void setCookies(Map<String, String> cookies, String domain) {
            if (cookies == null || cookies.isEmpty()) {
                return;
            }
            List<Cookie> list = new ArrayList<>(cookies.size());
            cookies.forEach((name, value) -> list.add(new Cookie(name, value).setDomain(domain).setPath("/")));
            context.addCookies(list);
        }

        @Override
        public void setCookiesForUrl(Map<String, String> cookies, String url) {
            if (cookies == null || cookies.isEmpty()) {
                return;
            }
            List<Cookie> list = new ArrayList<>(cookies.size());
            cookies.forEach((name, value) -> list.add(new Cookie(name, value).setUrl(url)));
            context.addCookies(list);
        }

        @Override
        public void setExtraHeaders(Map<String, String> headers) {
            page.setExtraHTTPHeaders(headers);
        }

        @Override
        public Map<String, String> cookies() {
            var result = new LinkedHashMap<String, String>();
            for (Cookie cookie : context.cookies()) {
                if (cookie != null && cookie.name != null) {
                    result.put(cookie.name, cookie.value == null ? "" : cookie.value);
                }
            }
            return result;
        }

        @Override
        public BrowserResponse waitForResponse(String urlPart, long timeoutMs, Runnable trigger) {
            if (urlPart == null || urlPart.isBlank()) {
                throw new IllegalArgumentException("urlPart 不能为空");
            }
            Response response = page.waitForResponse(
                    item -> item.url() != null && item.url().contains(urlPart),
                    new Page.WaitForResponseOptions().setTimeout(Math.max(timeoutMs, 0L)),
                    trigger == null ? () -> { } : trigger);
            return new BrowserResponse(response.url(), response.status(), response.text());
        }

        @Override
        public byte[] screenshot(boolean fullPage) {
            return page.screenshot(new Page.ScreenshotOptions().setFullPage(fullPage)
                    .setType(com.microsoft.playwright.options.ScreenshotType.PNG));
        }

        @Override
        public int fetchStream(String method, String url, String body, Map<String, String> headers,
                              long timeoutMs, FetchSink sink) {
            throw new UnsupportedOperationException("PlaywrightBrowserEngine.fetchStream 未实现");
        }

        @Override
        public void close() {
            if (page != null) {
                page.close();
            }
            if (context != null) {
                context.close();
            }
        }
    }
}
