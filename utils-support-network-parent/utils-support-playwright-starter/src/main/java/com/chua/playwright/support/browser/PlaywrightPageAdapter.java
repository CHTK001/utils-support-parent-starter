package com.chua.playwright.support.browser;

import com.chua.common.support.browser.BrowserPage;
import com.chua.common.support.browser.BrowserResponse;
import com.chua.common.support.lang.json.Json;
import com.google.gson.JsonObject;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.CDPSession;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.Cookie;
import com.microsoft.playwright.options.ScreenshotType;
import com.microsoft.playwright.options.WaitUntilState;

import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Playwright 页面到 {@link BrowserPage} 的适配器。
 *
 * <p>本地启动的浏览器与通过 CDP 连接的云端会话都能复用这一份实现，差别只在
 * {@code ownsContext}：本地引擎自建上下文，关闭页面时一并关闭；云端会话的
 * 上下文由服务端持有，关闭页面时不能动它。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
final class PlaywrightPageAdapter implements BrowserPage {

    /**
     * 页面内流式请求的事件缓冲区属性名
     *
     * <p>不用 {@code exposeBinding} 推送：实测在云端 CDP 会话（Hyperbrowser）里，
     * 绑定回调只有在客户端再次发起协议调用时才会被投递——空闲轮询期间事件一直被滞留，
     * {@code fetchStream} 会一直等到超时。改为页面内把事件写进数组，调用线程用
     * {@code evaluate} 定时取走；每次 {@code evaluate} 本身也会顺带把滞留事件刷出来。</p>
     */
    private static final String STREAM_BUFFER = "__chuaBrowserStreamBuffer";

    /**
     * 轮询间隔，兼顾流式时效与协议往返开销
     */
    private static final long STREAM_POLL_INTERVAL_MS = 40L;

    /**
     * CDP 风格按键名到 Playwright 按键名的映射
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
     * 实时画面推流参数（与 CDP 引擎共用同一组系统属性）
     */
    private static final String SCREENCAST_QUALITY = "chua.browser.screencast.quality";
    private static final String SCREENCAST_MAX_WIDTH = "chua.browser.screencast.max-width";
    private static final String SCREENCAST_MAX_HEIGHT = "chua.browser.screencast.max-height";

    private final BrowserContext context;
    private final Page page;
    private final boolean ownsContext;
    private final Object streamLock = new Object();

    /**
     * 当前已注册的 Playwright 对话框监听器
     *
     * <p>{@code onDialog} 在 Playwright 里是叠加注册而不是替换，换处理器必须先
     * {@code offDialog} 旧监听器，否则同一个对话框会被多个处理器重复处理。</p>
     */
    private Consumer<com.microsoft.playwright.Dialog> registeredDialogListener;

    PlaywrightPageAdapter(BrowserContext context, Page page, boolean ownsContext) {
        this.context = context;
        this.page = page;
        this.ownsContext = ownsContext;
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
    public void addInitScript(String script) {
        if (script == null || script.isBlank()) {
            return;
        }
        page.addInitScript(script);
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
        page.keyboard().press(mapped);
    }

    @Override
    public void insertText(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        page.keyboard().insertText(text);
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
        page.mouse().wheel(deltaX, deltaY);
    }

    @Override
    public void onDialog(Consumer<BrowserPage.Dialog> handler) {
        if (registeredDialogListener != null) {
            try {
                page.offDialog(registeredDialogListener);
            } catch (RuntimeException ignored) {
                // 页面已关闭时忽略
            }
            registeredDialogListener = null;
        }
        if (handler == null) {
            // 恢复 Playwright 默认：自动关闭对话框，避免页面脚本被阻塞
            return;
        }
        Consumer<com.microsoft.playwright.Dialog> listener = dialog -> handler.accept(new PlaywrightDialogAdapter(dialog));
        page.onDialog(listener);
        registeredDialogListener = listener;
    }

    @Override
    public void clearCookies() {
        context.clearCookies();
    }

    @Override
    public void reload() {
        page.reload();
    }

    @Override
    public void goBack() {
        page.goBack();
    }

    @Override
    public void goForward() {
        page.goForward();
    }

    @Override
    public void navigateEarly(String url) {
        page.navigate(url, new Page.NavigateOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
    }

    @Override
    public void warmFrame() {
        try {
            CDPSession session = context.newCDPSession(page);
            try {
                JsonObject params = new JsonObject();
                params.addProperty("format", "jpeg");
                params.addProperty("quality", 30);
                params.addProperty("captureBeyondViewport", false);
                session.send("Page.captureScreenshot", params);
            } finally {
                session.detach();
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
        CDPSession session = context.newCDPSession(page);
        Consumer<JsonObject> onFrame = params -> {
            if (params == null) {
                return;
            }
            try {
                if (params.has("sessionId")) {
                    JsonObject ack = new JsonObject();
                    ack.addProperty("sessionId", params.get("sessionId").getAsInt());
                    session.send("Page.screencastFrameAck", ack);
                }
            } catch (RuntimeException ignored) {
                // 应答失败只影响该帧节流，不中断推流
            }
            if (!params.has("data")) {
                return;
            }
            String data = params.get("data").getAsString();
            if (data == null || data.isEmpty()) {
                return;
            }
            try {
                frameListener.accept(Base64.getDecoder().decode(data));
            } catch (RuntimeException ignored) {
                // 单帧解码失败跳过
            }
        };
        session.on("Page.screencastFrame", onFrame);
        JsonObject params = new JsonObject();
        params.addProperty("format", "jpeg");
        params.addProperty("quality", screencastOption(SCREENCAST_QUALITY, 90));
        int maxWidth = screencastOption(SCREENCAST_MAX_WIDTH, 0);
        int maxHeight = screencastOption(SCREENCAST_MAX_HEIGHT, 0);
        if (maxWidth > 0) {
            params.addProperty("maxWidth", maxWidth);
        }
        if (maxHeight > 0) {
            params.addProperty("maxHeight", maxHeight);
        }
        session.send("Page.startScreencast", params);
        return () -> {
            try {
                session.off("Page.screencastFrame", onFrame);
            } catch (RuntimeException ignored) {
                // 会话已断开时忽略
            }
            try {
                session.send("Page.stopScreencast", new JsonObject());
            } catch (RuntimeException ignored) {
                // 忽略
            }
            try {
                session.detach();
            } catch (RuntimeException ignored) {
                // 忽略
            }
        };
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
        Map<String, String> result = new LinkedHashMap<>();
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
                .setType(ScreenshotType.PNG));
    }

    @Override
    public int fetchStream(String method, String url, String body, Map<String, String> headers,
                           long timeoutMs, FetchSink sink) {
        synchronized (streamLock) {
            // 页面内把事件写进缓冲数组；外层箭头函数立即返回，请求在页面里异步跑
            page.evaluate(streamScript(method, url, body, headers));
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
                    pending = page.evaluate(pollExpression());
                } catch (RuntimeException e) {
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
        if (ownsContext && context != null) {
            context.close();
        }
    }

    /**
     * 取走页面内已产生事件的表达式
     *
     * <p>页面被导航销毁缓冲时返回空数组，调用方继续等待或超时。</p>
     *
     * @return JavaScript 表达式
     */
    private String pollExpression() {
        return "((window[" + Json.toJson(STREAM_BUFFER) + "] || []).splice(0))";
    }

    /**
     * 构建页面内的流式请求脚本
     *
     * <p>事件协议与 {@code com.chua.common.support.browser.cdp.CdpPage} 保持一致：
     * {@code {k:'status'|'chunk'|'error'|'end', v:...}}；本实现把事件写进页面内缓冲数组，
     * 由调用线程用 {@link #pollExpression()} 定时取走，不依赖绑定回调的推送时机。</p>
     *
     * @param method  HTTP 方法
     * @param url     请求地址
     * @param body    请求体，可为空
     * @param headers 请求头
     * @return JavaScript 表达式
     */
    private String streamScript(String method, String url, String body, Map<String, String> headers) {
        String methodLiteral = Json.toJson(method == null ? "GET" : method);
        String urlLiteral = Json.toJson(url == null ? "" : url);
        String headersLiteral = Json.toJson(headers == null ? new LinkedHashMap<>() : headers);
        String bufferLiteral = Json.toJson(STREAM_BUFFER);
        StringBuilder script = new StringBuilder();
        script.append("(() => {")
                .append("const buf=").append(bufferLiteral).append(";")
                .append("window[buf]=[];")
                .append("const send=(o)=>{window[buf].push(o);};")
                .append("(async()=>{")
                .append("try{")
                .append("const res=await fetch(").append(urlLiteral)
                .append(",{method:").append(methodLiteral)
                .append(",credentials:'include',headers:").append(headersLiteral);
        if (body != null) {
            script.append(",body:").append(Json.toJson(body));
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
     * 取字符串值
     *
     * @param value 原始值
     * @return 字符串，null 原样返回
     */
    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /**
     * Playwright 对话框到 {@link BrowserPage.Dialog} 的适配
     */
    private static final class PlaywrightDialogAdapter implements BrowserPage.Dialog {

        private final com.microsoft.playwright.Dialog dialog;

        private PlaywrightDialogAdapter(com.microsoft.playwright.Dialog dialog) {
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
