package com.chua.jvppeteer.support.browser;

import com.chua.common.support.browser.BrowserEngine;
import com.chua.common.support.browser.BrowserOptions;
import com.chua.common.support.browser.BrowserPage;
import com.chua.common.support.browser.BrowserResponse;
import com.chua.common.support.spi.annotations.ConditionalOnClass;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.jvppeteer.support.JvppeteerSupport;
import com.ruiyun.jvppeteer.api.core.Browser;
import com.ruiyun.jvppeteer.api.core.CDPSession;
import com.ruiyun.jvppeteer.api.core.Page;
import com.ruiyun.jvppeteer.api.core.Response;
import com.ruiyun.jvppeteer.api.events.ConnectionEvents;
import com.ruiyun.jvppeteer.api.events.PageEvents;
import com.ruiyun.jvppeteer.cdp.entities.Cookie;
import com.ruiyun.jvppeteer.cdp.entities.CookieParam;
import com.ruiyun.jvppeteer.cdp.entities.CookieSameSite;
import com.ruiyun.jvppeteer.cdp.entities.EvaluateType;
import com.ruiyun.jvppeteer.cdp.entities.GoToOptions;
import com.ruiyun.jvppeteer.cdp.entities.ImageType;
import com.ruiyun.jvppeteer.cdp.entities.MouseWheelOptions;
import com.ruiyun.jvppeteer.cdp.entities.ScreenshotOptions;
import com.ruiyun.jvppeteer.cdp.events.ScreencastFrameEvent;
import com.ruiyun.jvppeteer.common.PuppeteerLifeCycle;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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

        /**
         * CDP 风格按键名到 Jvppeteer 按键名的映射
         */
        private static final Map<String, String> KEY_NAMES = Map.ofEntries(
                Map.entry("enter", "Enter"),
                Map.entry("backspace", "Backspace"),
                Map.entry("delete", "Delete"),
                Map.entry("tab", "Tab"),
                Map.entry("escape", "Escape"),
                Map.entry("space", "Space"),
                Map.entry("arrowup", "ArrowUp"),
                Map.entry("arrowdown", "ArrowDown"),
                Map.entry("arrowleft", "ArrowLeft"),
                Map.entry("arrowright", "ArrowRight"),
                Map.entry("home", "Home"),
                Map.entry("end", "End"),
                Map.entry("pageup", "PageUp"),
                Map.entry("pagedown", "PageDown"));

        /**
         * 页面内流式请求的事件缓冲区属性名
         */
        private static final String STREAM_BUFFER = "__chuaBrowserStreamBuffer";

        private static final long STREAM_POLL_INTERVAL_MS = 40L;

        private static final String SCREENCAST_QUALITY = "chua.browser.screencast.quality";
        private static final String SCREENCAST_MAX_WIDTH = "chua.browser.screencast.max-width";
        private static final String SCREENCAST_MAX_HEIGHT = "chua.browser.screencast.max-height";

        private final Page page;
        private final Object streamLock = new Object();
        private Consumer<Object> dialogListener;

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
            IllegalStateException last = null;
            for (int attempt = 0; attempt < 3; attempt++) {
                try {
                    page.goTo(url);
                    return;
                } catch (Exception e) {
                    last = new IllegalStateException("Pupper 导航失败: " + url, e);
                    try {
                        Thread.sleep(1_000);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw last;
                    }
                }
            }
            throw last;
        }

        @Override
        public String evaluate(String expression, boolean awaitPromise) {
            try {
                Object value = evaluateInternal(expression, null);
                return value == null ? null : String.valueOf(value);
            } catch (Exception e) {
                throw new IllegalStateException("Pupper 执行脚本失败: " + expression, e);
            }
        }

        @Override
        public Object evaluateJson(String expression, boolean awaitPromise) {
            try {
                return evaluateInternal(expression, null);
            } catch (Exception e) {
                throw new IllegalStateException("Pupper 执行脚本失败: " + expression, e);
            }
        }

        @Override
        public Object evaluateJson(String expression, Object arg, boolean awaitPromise) {
            try {
                return evaluateInternal(expression, new Object[]{arg});
            } catch (Exception e) {
                throw new IllegalStateException("Pupper 执行脚本失败: " + expression, e);
            }
        }

        /**
         * 执行页面脚本
         *
         * <p>Jvppeteer 的 {@code Page.evaluate} 用 {@code Helper.isFunction()} 猜传入字符串
         * 是函数还是表达式——含 {@code =>} 的脚本（事件回调、IIFE）会被当成函数声明，
         * 多语句/表达式脚本直接报 {@code Given expression does not evaluate to a function}
         * 或 {@code SyntaxError: Unexpected token ';'}。这里改走 {@code Frame.evaluate}
         * 并显式指定 {@link EvaluateType#STRING}，绕过猜测，与 CDP 引擎语义一致。</p>
         *
         * @param expression 表达式或脚本
         * @param args       参数，null 表示无参
         * @return 执行结果
         * @throws Exception 执行失败
         */
        private Object evaluateInternal(String expression, Object[] args) throws Exception {
            List<Object> arguments = args == null ? null : List.of(args);
            return page.mainFrame().evaluate(expression, EvaluateType.STRING, arguments);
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
        public void addInitScript(String script) {
            if (script == null || script.isBlank()) {
                return;
            }
            // Jvppeteer 的 evaluateOnNewDocument 接收函数源码，把脚本包进箭头函数再注入
            try {
                page.evaluateOnNewDocument("() => {\n" + script + "\n}");
            } catch (Exception e) {
                throw new IllegalStateException("Pupper 注入初始化脚本失败", e);
            }
        }

        @Override
        public void bringToFront() {
            page.bringToFront();
        }

        @Override
        public void click(int x, int y) {
            page.mouse().click(x, y);
        }

        @Override
        public void type(String text) {
            if (text == null || text.isEmpty()) {
                return;
            }
            typeText(text);
        }

        @Override
        public void pressKey(String key) {
            if (key == null || key.isBlank()) {
                return;
            }
            String normalized = key.trim();
            String mapped = KEY_NAMES.get(normalized.toLowerCase(Locale.ROOT));
            if (mapped == null) {
                typeText(normalized);
                return;
            }
            try {
                page.keyboard().press(mapped);
            } catch (RuntimeException e) {
                // 按键名在该版本无定义时按普通文本输入兜底，与 CDP 实现一致
                typeText(normalized);
            }
        }

        @Override
        public void insertText(String text) {
            if (text == null || text.isEmpty()) {
                return;
            }
            try {
                page.keyboard().sendCharacter(text);
            } catch (Exception e) {
                throw new IllegalStateException("Pupper 提交文本失败", e);
            }
        }

        @Override
        public void mouseMove(int x, int y) {
            page.mouse().move(x, y);
        }

        @Override
        public void mouseDown(int x, int y) {
            page.mouse().move(x, y);
            page.mouse().down();
        }

        @Override
        public void mouseUp(int x, int y) {
            page.mouse().move(x, y);
            page.mouse().up();
        }

        @Override
        public void mouseWheel(int x, int y, double deltaX, double deltaY) {
            page.mouse().move(x, y);
            MouseWheelOptions options = new MouseWheelOptions();
            options.setDeltaX(deltaX);
            options.setDeltaY(deltaY);
            page.mouse().wheel(options);
        }

        @Override
        public void onDialog(Consumer<BrowserPage.Dialog> handler) {
            if (dialogListener != null) {
                try {
                    page.off(PageEvents.Dialog, dialogListener);
                } catch (RuntimeException ignored) {
                    // 页面已关闭时忽略
                }
                dialogListener = null;
            }
            if (handler == null) {
                // 恢复 Jvppeteer 默认：自动关闭对话框
                return;
            }
            Consumer<Object> listener = event -> {
                if (event instanceof com.ruiyun.jvppeteer.api.core.Dialog dialog) {
                    handler.accept(new JvppeteerDialogAdapter(dialog));
                }
            };
            page.on(PageEvents.Dialog, listener);
            dialogListener = listener;
        }

        @Override
        public void clearCookies() {
            CDPSession session = page.createCDPSession();
            try {
                session.send("Network.clearBrowserCookies");
            } finally {
                detachQuietly(session);
            }
        }

        @Override
        public void reload() {
            page.reload();
        }

        @Override
        public void goBack() {
            try {
                page.goBack();
            } catch (Exception e) {
                throw new IllegalStateException("Pupper 后退失败", e);
            }
        }

        @Override
        public void goForward() {
            try {
                page.goForward();
            } catch (Exception e) {
                throw new IllegalStateException("Pupper 前进失败", e);
            }
        }

        @Override
        public void navigateEarly(String url) {
            GoToOptions options = new GoToOptions();
            options.setWaitUntil(List.of(PuppeteerLifeCycle.domcontentloaded));
            try {
                page.goTo(url, options);
            } catch (Exception e) {
                throw new IllegalStateException("Pupper 页面导航失败: " + url, e);
            }
        }

        @Override
        public void warmFrame() {
            try {
                CDPSession session = page.createCDPSession();
                try {
                    Map<String, Object> params = new LinkedHashMap<>();
                    params.put("format", "jpeg");
                    params.put("quality", 30);
                    params.put("captureBeyondViewport", false);
                    session.send("Page.captureScreenshot", params);
                } finally {
                    detachQuietly(session);
                }
            } catch (RuntimeException ignored) {
                // 预热失败不影响主流程
            }
        }

        @Override
        public AutoCloseable startScreencast(Consumer<byte[]> frameListener) {
            if (frameListener == null) {
                throw new IllegalArgumentException("frameListener 不能为空");
            }
            CDPSession session = page.createCDPSession();
            Consumer<Object> onFrame = event -> {
                if (!(event instanceof ScreencastFrameEvent frame)) {
                    return;
                }
                try {
                    session.send("Page.screencastFrameAck", Map.of("sessionId", frame.getSessionId()));
                } catch (RuntimeException ignored) {
                    // 应答失败只影响该帧节流
                }
                String data = frame.getData();
                if (data == null || data.isEmpty()) {
                    return;
                }
                try {
                    frameListener.accept(Base64.getDecoder().decode(data));
                } catch (RuntimeException ignored) {
                    // 单帧解码失败跳过
                }
            };
            session.on(ConnectionEvents.Page_screencastFrame, onFrame);
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("format", "jpeg");
            params.put("quality", screencastOption(SCREENCAST_QUALITY, 90));
            int maxWidth = screencastOption(SCREENCAST_MAX_WIDTH, 0);
            int maxHeight = screencastOption(SCREENCAST_MAX_HEIGHT, 0);
            if (maxWidth > 0) {
                params.put("maxWidth", maxWidth);
            }
            if (maxHeight > 0) {
                params.put("maxHeight", maxHeight);
            }
            session.send("Page.startScreencast", params);
            return () -> {
                try {
                    session.off(ConnectionEvents.Page_screencastFrame, onFrame);
                } catch (RuntimeException ignored) {
                    // 会话已断开时忽略
                }
                try {
                    session.send("Page.stopScreencast");
                } catch (RuntimeException ignored) {
                    // 忽略
                }
                detachQuietly(session);
            };
        }

        @Override
        public void setCookies(Map<String, String> cookies, String domain) {
            if (cookies == null || cookies.isEmpty()) {
                return;
            }
            List<CookieParam> params = new ArrayList<>(cookies.size());
            cookies.forEach((name, value) -> params.add(cookieParam(name, value, domain, null)));
            page.setCookie(params.toArray(new CookieParam[0]));
        }

        @Override
        public void setCookiesForUrl(Map<String, String> cookies, String url) {
            if (cookies == null || cookies.isEmpty()) {
                return;
            }
            List<CookieParam> params = new ArrayList<>(cookies.size());
            cookies.forEach((name, value) -> params.add(cookieParam(name, value, null, url)));
            page.setCookie(params.toArray(new CookieParam[0]));
        }

        /**
         * 构造 Cookie 参数
         *
         * <p>Jvppeteer 对 {@code sameSite == null} 会抛 NPE（内部直接 {@code ordinal()}），
         * 必须给默认值。</p>
         *
         * @param name   名称
         * @param value  值
         * @param domain 域名（与 url 二选一）
         * @param url    地址（与 domain 二选一）
         * @return Cookie 参数
         */
        private static CookieParam cookieParam(String name, String value, String domain, String url) {
            CookieParam param = new CookieParam();
            param.setName(name);
            param.setValue(value);
            if (domain != null) {
                param.setDomain(domain);
                param.setPath("/");
            }
            if (url != null) {
                param.setUrl(url);
            }
            param.setSameSite(CookieSameSite.Lax);
            return param;        }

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
                    ScreenshotOptions options = new ScreenshotOptions();
                    options.setType(ImageType.PNG);
                    options.setFullPage(fullPage);
                    options.setPath(temp.toString());
                    page.screenshot(options);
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
            synchronized (streamLock) {
                try {
                    evaluateInternal(streamScript(method, url, body, headers), null);
                } catch (Exception e) {
                    throw new IllegalStateException("发起浏览器内请求失败: " + e.getMessage(), e);
                }
                long budget = timeoutMs <= 0 ? 60_000L : timeoutMs;
                int status = -1;
                long deadline = System.currentTimeMillis() + budget;
                while (true) {
                    long remain = deadline - System.currentTimeMillis();
                    if (remain <= 0) {
                        throw new IllegalStateException("等待浏览器内请求响应超时（" + budget + "ms）");
                    }
                    Object pending;
                    try {
                        pending = evaluateInternal(pollExpression(), null);
                    } catch (Exception e) {
                        throw new IllegalStateException("读取浏览器内请求事件失败: " + e.getMessage(), e);
                    }
                    if (pending instanceof List<?> events) {
                        for (Object item : events) {
                            if (!(item instanceof Map<?, ?> message)) {
                                continue;
                            }
                            String kind = asString(message.get("k"));
                            if ("status".equals(kind)) {
                                Object value = message.get("v");
                                status = value instanceof Number number ? number.intValue() : -1;
                                if (sink != null) {
                                    sink.onStatus(status);
                                }
                            } else if ("chunk".equals(kind)) {
                                String chunk = asString(message.get("v"));
                                if (sink != null && chunk != null) {
                                    sink.onChunk(chunk);
                                }
                            } else if ("error".equals(kind)) {
                                throw new IllegalStateException("浏览器内请求失败: " + asString(message.get("v")));
                            } else if ("end".equals(kind)) {
                                return status;
                            }
                        }
                    }
                    try {
                        Thread.sleep(Math.min(remain, STREAM_POLL_INTERVAL_MS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("等待浏览器内请求被中断", e);
                    }
                }
            }
        }

        @Override
        public void close() {
            if (page != null) {
                page.close();
            }
        }

        /**
         * 逐字输入；换行按 Enter 键派发，与 CDP 实现保持同一语义
         *
         * @param text 文本
         */
        private void typeText(String text) {
            int start = 0;
            for (int i = 0; i < text.length(); i++) {
                char ch = text.charAt(i);
                if (ch == '\n' || ch == '\r') {
                    if (i > start) {
                        page.keyboard().type(text.substring(start, i));
                    }
                    page.keyboard().press("Enter");
                    if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                        i++;
                    }
                    start = i + 1;
                }
            }
            if (start < text.length()) {
                page.keyboard().type(text.substring(start));
            }
        }

        /**
         * 读取实时画面整型参数，未配置或负数时用默认值
         *
         * @param key      系统属性名
         * @param fallback 默认值
         * @return 参数值
         */
        private static int screencastOption(String key, int fallback) {
            Integer value = Integer.getInteger(key);
            return value == null || value < 0 ? fallback : value;
        }

        /**
         * 安静地断开 CDP 会话
         *
         * @param session 会话
         */
        private static void detachQuietly(CDPSession session) {
            try {
                session.detach();
            } catch (RuntimeException ignored) {
                // 忽略
            }
        }

        /**
         * 取走页面内已产生事件的表达式
         *
         * @return JavaScript 表达式
         */
        private static String pollExpression() {
            return "((window['" + STREAM_BUFFER + "'] || []).splice(0))";
        }

        /**
         * 构建页面内的流式请求脚本
         *
         * <p>事件协议与 {@code com.chua.common.support.browser.cdp.CdpPage} 一致：
         * {@code {k:'status'|'chunk'|'error'|'end', v:...}}；事件写进页面内缓冲数组，
         * 由调用线程用 {@link #pollExpression()} 定时取走。</p>
         *
         * @param method  HTTP 方法
         * @param url     请求地址
         * @param body    请求体，可为空
         * @param headers 请求头
         * @return JavaScript 表达式
         */
        private static String streamScript(String method, String url, String body, Map<String, String> headers) {
            String methodLiteral = com.chua.common.support.lang.json.Json.toJson(method == null ? "GET" : method);
            String urlLiteral = com.chua.common.support.lang.json.Json.toJson(url == null ? "" : url);
            String headersLiteral = com.chua.common.support.lang.json.Json.toJson(
                    headers == null ? new LinkedHashMap<>() : headers);
            StringBuilder script = new StringBuilder();
            script.append("(() => {")
                    .append("const buf=").append(com.chua.common.support.lang.json.Json.toJson(STREAM_BUFFER)).append(";")
                    .append("window[buf]=[];")
                    .append("const send=(o)=>{window[buf].push(o);};")
                    .append("(async()=>{")
                    .append("try{")
                    .append("const res=await fetch(").append(urlLiteral)
                    .append(",{method:").append(methodLiteral)
                    .append(",credentials:'include',headers:").append(headersLiteral);
            if (body != null) {
                script.append(",body:").append(com.chua.common.support.lang.json.Json.toJson(body));
            }
            script.append("});")
                    .append("send({k:'status',v:res.status});")
                    .append("if(!res.body){send({k:'chunk',v:await res.text()});send({k:'end'});return;}")
                    .append("const reader=res.body.getReader();")
                    .append("const decoder=new TextDecoder('utf-8');")
                    .append("for(;;){const s=await reader.read();if(s.done)break;")
                    .append("send({k:'chunk',v:decoder.decode(s.value,{stream:true})});}")
                    .append("send({k:'end'});")
                    .append("}catch(e){send({k:'error',v:String(e&&e.message?e.message:e)});}")
                    .append("})();")
                    .append("})()");
            return script.toString();
        }

        /**
         * 取字符串值
         *
         * @param value 原始值
         * @return 字符串，null 原样返回
         */
        private static String asString(Object value) {
            return value == null ? null : String.valueOf(value);
        }

        /**
         * Jvppeteer 对话框到 {@link BrowserPage.Dialog} 的适配
         */
        private static final class JvppeteerDialogAdapter implements BrowserPage.Dialog {

            private final com.ruiyun.jvppeteer.api.core.Dialog dialog;

            private JvppeteerDialogAdapter(com.ruiyun.jvppeteer.api.core.Dialog dialog) {
                this.dialog = dialog;
            }

            @Override
            public String type() {
                return dialog.type();
            }

            @Override
            public String message() {
                return dialog.message();
            }

            @Override
            public String defaultValue() {
                return dialog.defaultValue();
            }

            @Override
            public void accept(String promptText) {
                dialog.accept(promptText);
            }

            @Override
            public void dismiss() {
                dialog.dismiss();
            }
        }
    }
}
