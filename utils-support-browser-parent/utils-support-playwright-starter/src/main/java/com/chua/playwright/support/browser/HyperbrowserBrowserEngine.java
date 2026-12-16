package com.chua.playwright.support.browser;

import com.chua.common.support.browser.BrowserEngine;
import com.chua.common.support.browser.BrowserOptions;
import com.chua.common.support.browser.BrowserPage;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.spi.annotations.ConditionalOnClass;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Hyperbrowser 云端浏览器 SPI 实现。
 *
 * <p>与 {@code cdp} / {@code playwright} / {@code headless} 并列：本地三个实现要么启动本机进程，
 * 要么自己讲 CDP；本实现改为「在云端创建会话，再用 Playwright 通过 CDP 接入」，所以出口 IP、
 * TLS 指纹与浏览器版本都不在本机。</p>
 *
 * <p>生命周期与本地引擎不同，使用时必须注意：</p>
 * <ul>
 *   <li>会话按毫秒计费，{@link #close()} 会先断开 Playwright 再调用
 *       {@code PUT /api/session/{id}/stop}，停止失败也不会打断关闭流程；</li>
 *   <li>创建会话成功但后续连接失败时会立刻停止会话，不留计费孤儿；</li>
 *   <li>会话在关闭最后一个页面后会被服务端回收，下次 {@link #openPage} 自动重建；</li>
 *   <li>云端会话固定无头，{@code headless} / {@code executablePath} / {@code userDataDir} /
 *       {@code userAgent} / {@code locale} / {@code timezoneId} 不再生效；{@code proxy} 是本机
 *       代理地址，云端无法使用，传入会直接报错。</li>
 * </ul>
 *
 * <p>用法：</p>
 * <pre>{@code
 * // 读环境变量 HYPERBROWSER_API_KEY
 * try (BrowserEngine engine = BrowserEngine.of("hyperbrowser");
 *      BrowserPage page = engine.openPage(new BrowserOptions())) {
 *     page.navigate("https://example.com");
 *     System.out.println(page.title());
 * }
 *
 * // 显式配置
 * HyperbrowserSetting setting = HyperbrowserSetting.builder().apiKey("hb_xxx").build();
 * try (BrowserEngine engine = ServiceProvider.of(BrowserEngine.class)
 *         .getNewExtension("hyperbrowser", setting)) {
 *     // ...
 * }
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Spi(HyperbrowserBrowserEngine.NAME)
@ConditionalOnClass("com.microsoft.playwright.Playwright")
@Slf4j
public class HyperbrowserBrowserEngine implements BrowserEngine {

    /**
     * SPI 名称
     */
    public static final String NAME = "hyperbrowser";

    private static final String CREATE_PATH = "/api/session";
    private static final String STOP_PATH = "/api/session/%s/stop";
    private static final String API_KEY_HEADER = "x-api-key";
    private static final int MAX_ERROR_BODY = 500;
    private static final int MAX_TIMEOUT_MINUTES = 1440;

    private final HyperbrowserSetting setting;
    private final HttpClient httpClient;

    private Playwright playwright;
    private Browser browser;
    private String sessionId;
    private String wsEndpoint;
    private String liveUrl;
    private volatile boolean closed;

    /**
     * 按环境变量 / 系统属性创建引擎
     */
    public HyperbrowserBrowserEngine() {
        this(HyperbrowserSetting.defaults());
    }

    /**
     * 按显式配置创建引擎
     *
     * @param setting 会话配置，为空时读取环境配置
     */
    public HyperbrowserBrowserEngine(HyperbrowserSetting setting) {
        this.setting = setting == null ? HyperbrowserSetting.defaults() : setting;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(requestTimeoutSeconds()))
                .build();
    }

    @Override
    public BrowserPage openPage(BrowserOptions options) {
        if (closed) {
            throw new IllegalStateException("Hyperbrowser 浏览器引擎已关闭");
        }
        BrowserOptions actual = options == null ? new BrowserOptions() : options;
        if (StringUtils.isNotBlank(actual.getProxy())) {
            throw new IllegalArgumentException("Hyperbrowser 会话在云端运行，无法使用本机代理 "
                    + actual.getProxy() + "；需要出口代理请配置 HyperbrowserSetting 的 useProxy / proxyCountry");
        }
        ensureConnected(actual);
        BrowserContext context = defaultContext();
        Page page = context.newPage();
        return new PlaywrightPageAdapter(context, page, false);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            if (browser != null) {
                browser.close();
            }
        } catch (Exception e) {
            log.warn("[Hyperbrowser] 断开浏览器连接失败: {}", e.getMessage());
        } finally {
            browser = null;
        }
        try {
            if (playwright != null) {
                playwright.close();
            }
        } catch (Exception e) {
            log.warn("[Hyperbrowser] 关闭 Playwright 失败: {}", e.getMessage());
        } finally {
            playwright = null;
        }
        stopSession();
    }

    /**
     * 当前会话 ID，未创建会话时为 null
     *
     * @return 会话 ID
     */
    public String getSessionId() {
        return sessionId;
    }

    /**
     * 会话的实时画面地址，未创建会话时为 null
     *
     * @return 实时画面地址
     */
    public String getLiveUrl() {
        return liveUrl;
    }

    /**
     * 确保已连接到一个活跃会话，必要时创建新会话
     *
     * @param options 页面参数
     */
    private void ensureConnected(BrowserOptions options) {
        if (browser != null && browser.isConnected()) {
            return;
        }
        // 会话可能已被服务端回收，先释放本地残留再重建
        recycle();
        validateSetting();
        createSession(options);
        try {
            connect(options);
        } catch (RuntimeException e) {
            // 连接失败不能留下计费中的会话
            stopSession();
            throw e;
        }
        log.info("[Hyperbrowser] 已接入云端会话: id={} liveUrl={}", sessionId, liveUrl);
    }

    /**
     * 释放本地连接并停止旧会话
     */
    private void recycle() {
        try {
            if (browser != null) {
                browser.close();
            }
        } catch (Exception e) {
            log.warn("[Hyperbrowser] 释放旧连接失败: {}", e.getMessage());
        } finally {
            browser = null;
        }
        stopSession();
    }

    /**
     * 校验初始化配置
     */
    private void validateSetting() {
        if (StringUtils.isBlank(setting.getApiKey())) {
            throw new IllegalStateException("未配置 Hyperbrowser API Key：请设置系统属性 "
                    + "plugin.browser.hyperbrowser.api-key 或环境变量 HYPERBROWSER_API_KEY");
        }
        if (StringUtils.isBlank(setting.getBaseUrl())) {
            throw new IllegalStateException("Hyperbrowser 服务地址为空，请设置 plugin.browser.hyperbrowser.base-url");
        }
        int minutes = setting.getTimeoutMinutes();
        if (minutes < 1 || minutes > MAX_TIMEOUT_MINUTES) {
            throw new IllegalStateException("Hyperbrowser 会话超时必须在 1~" + MAX_TIMEOUT_MINUTES
                    + " 分钟之间，当前为 " + minutes);
        }
    }

    /**
     * 创建云端会话
     *
     * @param options 页面参数，只取视口尺寸
     */
    private void createSession(BrowserOptions options) {
        Map<String, Object> screen = new LinkedHashMap<>();
        screen.put("width", options.getWidth());
        screen.put("height", options.getHeight());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("screen", screen);
        body.put("timeoutMinutes", setting.getTimeoutMinutes());
        if (setting.isUseStealth()) {
            body.put("useStealth", true);
        }
        if (setting.isSolveCaptchas()) {
            body.put("solveCaptchas", true);
        }
        if (setting.isAcceptCookies()) {
            body.put("acceptCookies", true);
        }
        if (setting.isAdblock()) {
            body.put("adblock", true);
        }
        if (setting.isTrackers()) {
            body.put("trackers", true);
        }
        if (setting.isUseProxy()) {
            body.put("useProxy", true);
            if (StringUtils.isNotBlank(setting.getProxyCountry())) {
                body.put("proxyCountry", setting.getProxyCountry());
            }
        }
        if (StringUtils.isNotBlank(setting.getRegion())) {
            body.put("region", setting.getRegion());
        }
        if (StringUtils.isNotBlank(setting.getBrowserMemorySize())) {
            body.put("browserMemorySize", setting.getBrowserMemorySize());
        }

        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl() + CREATE_PATH))
                .header(API_KEY_HEADER, setting.getApiKey())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .timeout(Duration.ofSeconds(requestTimeoutSeconds()))
                .POST(HttpRequest.BodyPublishers.ofString(Json.toJson(body), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = send(request, "创建会话");
        Map<String, Object> json = sessionPayload(response.body());
        String id = asString(json.get("id"));
        String endpoint = asString(json.get("wsEndpoint"));
        if (StringUtils.isBlank(id) || StringUtils.isBlank(endpoint)) {
            throw new IllegalStateException("创建 Hyperbrowser 会话失败：响应缺少 id 或 wsEndpoint，原始响应="
                    + truncate(response.body()));
        }
        this.sessionId = id;
        this.wsEndpoint = endpoint;
        this.liveUrl = asString(json.get("liveUrl"));
        log.info("[Hyperbrowser] 会话已创建: id={} liveUrl={}", id, liveUrl);
    }

    /**
     * 通过 CDP 接入会话
     *
     * @param options 页面参数，只取连接超时
     */
    private void connect(BrowserOptions options) {
        if (playwright == null) {
            playwright = Playwright.create();
        }
        BrowserType.ConnectOverCDPOptions connectOptions = new BrowserType.ConnectOverCDPOptions();
        Duration timeout = options.getLaunchTimeout();
        if (timeout != null && !timeout.isZero() && !timeout.isNegative()) {
            connectOptions.setTimeout(timeout.toMillis());
        }
        browser = playwright.chromium().connectOverCDP(wsEndpoint, connectOptions);
    }

    /**
     * 取云端默认上下文
     *
     * <p>会话自带的上下文里已经有 profile / 凭据状态，必须复用；CDP 通道下不支持新建上下文，
     * 拿不到上下文只能判为失败。</p>
     *
     * @return 默认上下文
     */
    private BrowserContext defaultContext() {
        List<BrowserContext> contexts = browser.contexts();
        if (contexts == null || contexts.isEmpty()) {
            throw new IllegalStateException("Hyperbrowser 会话未提供浏览器上下文，无法打开页面");
        }
        return contexts.get(0);
    }

    /**
     * 停止云端会话（幂等，失败只告警）
     */
    private void stopSession() {
        String id = sessionId;
        sessionId = null;
        wsEndpoint = null;
        liveUrl = null;
        if (StringUtils.isBlank(id)) {
            return;
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl() + String.format(STOP_PATH, id)))
                .header(API_KEY_HEADER, setting.getApiKey())
                .timeout(Duration.ofSeconds(requestTimeoutSeconds()))
                .PUT(HttpRequest.BodyPublishers.noBody())
                .build();
        try {
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status / 100 != 2 && status != 404) {
                log.warn("[Hyperbrowser] 停止会话返回异常状态: id={} status={} body={}",
                        id, status, truncate(response.body()));
            }
        } catch (IOException e) {
            log.warn("[Hyperbrowser] 停止会话失败（会话会按超时自动关闭）: id={} 原因={}", id, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("[Hyperbrowser] 停止会话被中断（会话会按超时自动关闭）: id={}", id);
        }
    }

    /**
     * 发送管理接口请求并校验状态码
     *
     * @param request 请求
     * @param action  动作名，用于错误文案
     * @return 响应
     */
    private HttpResponse<String> send(HttpRequest request, String action) {
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("Hyperbrowser " + action + "请求失败: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Hyperbrowser " + action + "请求被中断", e);
        }
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("Hyperbrowser " + action + "失败: HTTP " + response.statusCode()
                    + " " + truncate(response.body()));
        }
        return response;
    }

    /**
     * 解析会话响应
     *
     * <p>官方接口直接返回会话对象；兼容被包一层的 {@code data} 形态，两者取到同一个对象。</p>
     *
     * @param body 响应体
     * @return 会话字段，解析失败返回空 Map
     */
    private Map<String, Object> sessionPayload(String body) {
        Map<String, Object> json = Json.fromJson(body);
        if (json == null) {
            return new LinkedHashMap<>();
        }
        if (json.get("id") == null && json.get("data") instanceof Map<?, ?> data) {
            Map<String, Object> nested = new LinkedHashMap<>();
            data.forEach((key, value) -> nested.put(String.valueOf(key), value));
            return nested;
        }
        return json;
    }

    /**
     * 服务地址，去掉结尾斜杠
     *
     * @return 地址
     */
    private String baseUrl() {
        String url = setting.getBaseUrl();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    /**
     * 请求超时秒数，非法值回落 30
     *
     * @return 秒
     */
    private int requestTimeoutSeconds() {
        int seconds = setting.getRequestTimeoutSeconds();
        return seconds <= 0 ? 30 : seconds;
    }

    /**
     * 截断响应体，避免把整页错误信息塞进异常
     *
     * @param body 响应体
     * @return 截断后的文本
     */
    private static String truncate(String body) {
        if (body == null) {
            return "";
        }
        return body.length() <= MAX_ERROR_BODY ? body : body.substring(0, MAX_ERROR_BODY) + "...";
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
}
