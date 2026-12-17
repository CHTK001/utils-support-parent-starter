package com.chua.crawler.support;

import com.chua.common.support.browser.BrowserEngine;
import com.chua.common.support.browser.BrowserOptions;
import com.chua.common.support.browser.BrowserPage;
import com.chua.common.support.utils.StringUtils;
import com.chua.crawler.support.model.SpiderCookie;
import com.chua.crawler.support.model.SpiderProxyConfig;
import com.chua.crawler.support.model.SpiderRequest;
import com.chua.crawler.support.model.SpiderResponse;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 浏览器渲染抓取器基类。
 *
 * <p>把「用真实浏览器打开页面、等文档加载完成、取渲染后的 HTML」这段逻辑收敛到一处，
 * 具体浏览器由 {@link BrowserEngine} SPI 决定（{@code cdp} / {@code playwright} /
 * {@code jvppeteer} 等），子类只声明 SPI 名称与默认引擎。</p>
 *
 * <p>抓取语义：</p>
 * <ul>
 *   <li>只做 {@code GET} 导航；{@link SpiderRequest#getMethod()} 为其它方法时仍按导航处理，
 *       需要 POST / 自定义请求体的场景由 {@code http} 抓取器负责。</li>
 *   <li>请求头经 {@link BrowserPage#setExtraHeaders(Map)} 透传，Cookie 经
 *       {@link BrowserPage#setCookies(Map, String)} 写入目标域。</li>
 *   <li>失败不抛异常：返回带 {@link SpiderResponse#getError()} 的响应，
 *       与 {@link SpiderFetcher} 契约一致。</li>
 * </ul>
 *
 * <p>内部持有浏览器进程，用完调用 {@link #close()} 释放。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
public class BrowserSpiderFetcher implements SpiderFetcher, AutoCloseable {

    /**
     * 支持的内容类型
     */
    private static final String[] SUPPORTED_TYPES = {"text/html", "application/xhtml+xml"};

    /**
     * 抓取结果的默认内容类型
     */
    private static final String CONTENT_TYPE = "text/html";

    /**
     * 浏览器引擎
     */
    private final BrowserEngine engine;

    /**
     * 复用已有浏览器引擎
     *
     * @param engine 浏览器引擎
     */
    protected BrowserSpiderFetcher(BrowserEngine engine) {
        this.engine = Objects.requireNonNull(engine, "浏览器引擎不能为空");
    }

    @Override
    public SpiderResponse fetch(SpiderRequest request) {
        long startedAt = System.currentTimeMillis();
        String url = request == null ? null : request.getUrl();
        if (StringUtils.isBlank(url)) {
            return failure(request, "抓取地址不能为空", startedAt);
        }
        try (BrowserPage page = engine.openPage(options(request))) {
            Map<String, String> headers = request.getHeaders();
            if (headers != null && !headers.isEmpty()) {
                page.setExtraHeaders(headers);
            }
            Map<String, String> cookies = cookies(request);
            if (!cookies.isEmpty()) {
                page.setCookies(cookies, hostOf(url));
            }
            page.navigate(url);
            String content = page.content();
            byte[] rawContent = content == null ? new byte[0] : content.getBytes(StandardCharsets.UTF_8);
            return SpiderResponse.builder()
                    .request(request)
                    .statusCode(200)
                    .headers(Map.of("Content-Type", CONTENT_TYPE + "; charset=utf-8"))
                    .contentType(CONTENT_TYPE)
                    .charset(StandardCharsets.UTF_8.name())
                    .content(content)
                    .rawContent(rawContent)
                    .contentLength(rawContent.length)
                    .fetchTimeMs(System.currentTimeMillis() - startedAt)
                    .build();
        } catch (Exception e) {
            log.warn("[spider-fetcher] 浏览器抓取失败: {} ({})", url, e.toString());
            return failure(request, "浏览器抓取失败: " + e.getMessage(), startedAt);
        }
    }

    @Override
    public String[] supportedContentTypes() {
        return SUPPORTED_TYPES.clone();
    }

    @Override
    public void close() {
        try {
            engine.close();
        } catch (Exception e) {
            log.warn("[spider-fetcher] 释放浏览器失败: {}", e.toString());
        }
    }

    /**
     * 按请求构造浏览器启动参数
     *
     * @param request 抓取请求
     * @return 启动参数
     */
    private BrowserOptions options(SpiderRequest request) {
        BrowserOptions options = new BrowserOptions();
        String proxy = proxyUrl(request.getProxy());
        if (StringUtils.isNotBlank(proxy)) {
            options.setProxy(proxy);
        }
        return options;
    }

    /**
     * 代理配置转浏览器要求的地址
     *
     * @param proxy 代理配置
     * @return 代理地址，未配置返回 {@code null}
     */
    private String proxyUrl(SpiderProxyConfig proxy) {
        if (proxy == null || StringUtils.isBlank(proxy.getProxyHost())) {
            return null;
        }
        String protocol = StringUtils.isBlank(proxy.getProxyProtocol())
                ? "http" : proxy.getProxyProtocol().toLowerCase();
        String host = proxy.getProxyHost().trim() + ":"
                + (proxy.getProxyPort() == null ? 80 : proxy.getProxyPort());
        if (StringUtils.isBlank(proxy.getProxyUsername())) {
            return protocol + "://" + host;
        }
        String credential = proxy.getProxyUsername() + ":"
                + (proxy.getProxyPassword() == null ? "" : proxy.getProxyPassword());
        return protocol + "://" + credential + "@" + host;
    }

    /**
     * 收集请求里的 Cookie
     *
     * @param request 抓取请求
     * @return 名称到值的映射
     */
    private Map<String, String> cookies(SpiderRequest request) {
        Map<String, String> cookies = new LinkedHashMap<>();
        String header = request.getCookies();
        if (StringUtils.isNotBlank(header)) {
            for (String item : header.split(";")) {
                String pair = item.trim();
                int index = pair.indexOf('=');
                if (index > 0) {
                    cookies.put(pair.substring(0, index).trim(), pair.substring(index + 1).trim());
                }
            }
        }
        List<SpiderCookie> cookieList = request.getCookieList();
        if (cookieList != null) {
            for (SpiderCookie cookie : cookieList) {
                if (cookie != null && StringUtils.isNotBlank(cookie.getName())) {
                    cookies.putIfAbsent(cookie.getName(), cookie.getValue());
                }
            }
        }
        return cookies;
    }

    /**
     * 取地址的主机部分作为 Cookie 域
     *
     * @param url 地址
     * @return 主机名，解析失败返回 {@code null}
     */
    private String hostOf(String url) {
        try {
            String host = URI.create(url).getHost();
            return StringUtils.isBlank(host) ? null : host;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 构造失败响应
     *
     * @param request   抓取请求
     * @param message   失败原因
     * @param startedAt 开始时间戳
     * @return 响应
     */
    private SpiderResponse failure(SpiderRequest request, String message, long startedAt) {
        return SpiderResponse.builder()
                .request(request)
                .statusCode(0)
                .error(message)
                .fetchTimeMs(System.currentTimeMillis() - startedAt)
                .build();
    }
}
