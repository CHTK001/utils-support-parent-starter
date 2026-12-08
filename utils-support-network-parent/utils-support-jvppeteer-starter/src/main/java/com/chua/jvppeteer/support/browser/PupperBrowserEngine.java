package com.chua.jvppeteer.support.browser;

import com.chua.common.support.browser.BrowserEngine;
import com.chua.common.support.browser.BrowserOptions;
import com.chua.common.support.browser.BrowserPage;
import com.chua.common.support.browser.BrowserResponse;
import com.chua.common.support.spi.annotations.ConditionalOnClass;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.jvppeteer.support.JvppeteerSupport;
import com.ruiyun.jvppeteer.api.core.Browser;
import com.ruiyun.jvppeteer.api.core.Page;
import com.ruiyun.jvppeteer.api.core.Response;
import com.ruiyun.jvppeteer.api.events.PageEvents;
import com.ruiyun.jvppeteer.cdp.entities.Cookie;
import com.ruiyun.jvppeteer.cdp.entities.CookieParam;
import com.ruiyun.jvppeteer.cdp.entities.ScreenshotOptions;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * Jvppeteer / Pupper SPI 实现。
 *
 * <p>保持与通用 {@link BrowserEngine} 约定一致，浏览器在第一次 {@link #openPage(BrowserOptions)}
 * 时按需启动，关闭时释放争用的浏览器进程。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi({"pupper", "jvppeteer"})
@ConditionalOnClass("com.ruiyun.jvppeteer.cdp.core.Puppeteer")
public class PupperBrowserEngine implements BrowserEngine {

    private Browser browser;
    private volatile boolean closed;

    @Override
    public BrowserPage openPage(BrowserOptions options) {
        if (closed) {
            throw new IllegalStateException("Pupper 浏览器引擎已关闭");
        }
        if (browser == null) {
            browser = JvppeteerSupport.launch(true, options == null ? null : options.getExecutablePath());
        }
        Page page = browser.newPage();
        return new JvppeteerPageAdapter(page);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        JvppeteerSupport.closeQuietly(browser);
        browser = null;
    }

    private static final class JvppeteerPageAdapter implements BrowserPage {
        private final Page page;

        private JvppeteerPageAdapter(Page page) {
            this.page = page;
        }

        @Override
        public String url() {
            return page.url();
        }

        @Override
        public String title() {
            try {
                return page.title();
            } catch (Exception e) {
                throw new IllegalStateException("Pupper 获取页面标题失败", e);
            }
        }

        @Override
        public String content() {
            try {
                return page.content();
            } catch (Exception e) {
                throw new IllegalStateException("Pupper 获取页面内容失败", e);
            }
        }

        @Override
        public void navigate(String url) {
            try {
                page.goTo(url);
            } catch (Exception e) {
                throw new IllegalStateException("Pupper 导航失败: " + url, e);
            }
        }

        @Override
        public String evaluate(String expression, boolean awaitPromise) {
            try {
                Object value = page.evaluate(expression);
                return value == null ? null : String.valueOf(value);
            } catch (Exception e) {
                throw new IllegalStateException("Pupper 执行脚本失败: " + expression, e);
            }
        }

        @Override
        public Object evaluateJson(String expression, boolean awaitPromise) {
            try {
                return page.evaluate(expression);
            } catch (Exception e) {
                throw new IllegalStateException("Pupper 执行脚本失败: " + expression, e);
            }
        }

        @Override
        public Object evaluateJson(String expression, Object arg, boolean awaitPromise) {
            try {
                return page.evaluate(expression, arg);
            } catch (Exception e) {
                throw new IllegalStateException("Pupper 执行脚本失败: " + expression, e);
            }
        }

        @Override
        public void click(String selector) {
            try {
                page.click(selector);
            } catch (Exception e) {
                throw new IllegalStateException("Pupper 点击元素失败: " + selector, e);
            }
        }

        @Override
        public void focus(String selector) {
            try {
                page.focus(selector);
            } catch (Exception e) {
                throw new IllegalStateException("Pupper 聚焦元素失败: " + selector, e);
            }
        }

        @Override
        public void setCookies(Map<String, String> cookies, String domain) {
            if (cookies == null || cookies.isEmpty()) {
                return;
            }
            List<CookieParam> params = new ArrayList<>(cookies.size());
            cookies.forEach((name, value) -> {
                CookieParam param = new CookieParam();
                param.setName(name);
                param.setValue(value);
                param.setDomain(domain);
                param.setPath("/");
                params.add(param);
            });
            page.setCookie(params.toArray(new CookieParam[0]));
        }

        @Override
        public void setCookiesForUrl(Map<String, String> cookies, String url) {
            if (cookies == null || cookies.isEmpty()) {
                return;
            }
            List<CookieParam> params = new ArrayList<>(cookies.size());
            cookies.forEach((name, value) -> {
                CookieParam param = new CookieParam();
                param.setName(name);
                param.setValue(value);
                param.setUrl(url);
                params.add(param);
            });
            page.setCookie(params.toArray(new CookieParam[0]));
        }

        @Override
        public void setExtraHeaders(Map<String, String> headers) {
            try {
                page.setExtraHTTPHeaders(headers);
            } catch (Exception e) {
                throw new IllegalStateException("Pupper 设置请求头失败", e);
            }
        }

        @Override
        public Map<String, String> cookies() {
            var result = new LinkedHashMap<String, String>();
            try {
                for (Cookie cookie : page.cookies()) {
                    if (cookie != null && cookie.getName() != null) {
                        result.put(cookie.getName(), cookie.getValue() == null ? "" : cookie.getValue());
                    }
                }
            } catch (Exception e) {
                throw new IllegalStateException("Pupper 读取 Cookie 失败", e);
            }
            return result;
        }

        @Override
        public BrowserResponse waitForResponse(String urlPart, long timeoutMs, Runnable trigger) {
            if (urlPart == null || urlPart.isBlank()) {
                throw new IllegalArgumentException("urlPart 不能为空");
            }
            CompletableFuture<Response> future = new CompletableFuture<>();
            Consumer<Response> listener = response -> {
                try {
                    if (response != null && response.url() != null && response.url().contains(urlPart)) {
                        future.complete(response);
                    }
                } catch (Exception e) {
                    future.completeExceptionally(e);
                }
            };
            page.on(PageEvents.Response, listener);
            try {
                if (trigger != null) {
                    trigger.run();
                }
                Response response = future.get(Math.max(timeoutMs, 0L), TimeUnit.MILLISECONDS);
                String body;
                try {
                    body = response.text();
                } catch (Exception e) {
                    body = null;
                }
                return new BrowserResponse(response.url(), response.status(), body);
            } catch (TimeoutException e) {
                throw new IllegalStateException("等待响应超时: " + urlPart, e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("等待响应被中断: " + urlPart, e);
            } catch (ExecutionException e) {
                throw new IllegalStateException("等待响应失败: " + urlPart, e.getCause());
            } finally {
                page.off(PageEvents.Response, listener);
            }
        }

        @Override
        public byte[] screenshot(boolean fullPage) {
            try {
                Path temp = Files.createTempFile("pupper-screenshot", ".png");
                try {
                    String path = temp.toString();
                    if (fullPage) {
                        // Jvppeteer 的真实截图 API 需要显式路径；这里将页面截图写入临时 PNG 后再读回字节。
                        page.screenshot(path);
                    } else {
                        page.screenshot(path);
                    }
                    return Files.readAllBytes(temp);
                } finally {
                    Files.deleteIfExists(temp);
                }
            } catch (Exception e) {
                throw new IllegalStateException("Pupper 截图失败", e);
            }
        }

        @Override
        public int fetchStream(String method, String url, String body, Map<String, String> headers,
                              long timeoutMs, FetchSink sink) {
            throw new UnsupportedOperationException("PupperBrowserEngine.fetchStream 未实现");
        }

        @Override
        public void close() {
            if (page != null) {
                page.close();
            }
        }
    }
}
