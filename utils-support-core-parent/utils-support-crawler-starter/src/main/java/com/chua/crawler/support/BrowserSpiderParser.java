package com.chua.crawler.support;

import com.chua.common.support.browser.BrowserEngine;
import com.chua.common.support.browser.BrowserOptions;
import com.chua.common.support.browser.BrowserPage;
import com.chua.common.support.utils.StringUtils;
import com.chua.crawler.support.model.SpiderResponse;
import com.chua.crawler.support.model.SpiderResult;
import com.chua.crawler.support.parser.HtmlParser;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.Objects;

/**
 * 浏览器渲染解析器基类。
 *
 * <p>把「已抓到的 HTML 交给真实浏览器重新渲染、取渲染后的文本」这段逻辑收敛到一处，
 * 具体浏览器由 {@link BrowserEngine} SPI 决定，子类只声明 SPI 名称与默认引擎。</p>
 *
 * <p>解析分两步：</p>
 * <ol>
 *   <li>先用内置 {@link HtmlParser} 做静态提取；正文已有可见文本时直接返回，不启动浏览器。</li>
 *   <li>静态提取拿不到正文（纯 JS 渲染的空壳页）时，用浏览器渲染这份 HTML
 *       （经 {@code data:} 文档，失败回落请求地址），再按同一套口径重新提取。</li>
 * </ol>
 *
 * <p>渲染失败不抛异常：回落实例已经产出的静态结果，与 {@link SpiderParser} 契约一致。</p>
 *
 * <p>内部持有浏览器进程，用完调用 {@link #close()} 释放。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
public class BrowserSpiderParser implements SpiderParser, AutoCloseable {

    /**
     * 支持的内容类型
     */
    private static final String[] SUPPORTED_TYPES = {"text/html", "application/xhtml+xml"};

    /**
     * 浏览器引擎
     */
    private final BrowserEngine engine;

    /**
     * 静态提取实现复用内置 HTML 解析器，避免出现第二套标题/正文口径
     */
    private final HtmlParser delegate = new HtmlParser();

    /**
     * 复用已有浏览器引擎
     *
     * @param engine 浏览器引擎
     */
    protected BrowserSpiderParser(BrowserEngine engine) {
        this.engine = Objects.requireNonNull(engine, "浏览器引擎不能为空");
    }

    @Override
    public SpiderResult parse(SpiderResponse response) {
        if (response == null || !supports(response.getContentType())) {
            return null;
        }
        SpiderResult parsed = delegate.parse(response);
        if (parsed == null || StringUtils.isNotBlank(parsed.getText())) {
            return parsed;
        }
        SpiderResult rendered = render(response);
        return rendered == null ? parsed : rendered;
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
            log.warn("[spider-parser] 释放浏览器失败: {}", e.toString());
        }
    }

    /**
     * 用浏览器重新渲染响应里的 HTML 并重新提取
     *
     * @param response 爬取响应
     * @return 渲染后的解析结果，渲染失败返回 {@code null}
     */
    private SpiderResult render(SpiderResponse response) {
        String html = response.getContent();
        if (StringUtils.isBlank(html)) {
            return null;
        }
        String url = response.getRequest() == null ? null : response.getRequest().getUrl();
        try (BrowserPage page = engine.openPage(new BrowserOptions())) {
            navigate(page, url, html);
            String rendered = page.content();
            if (StringUtils.isBlank(rendered)) {
                return null;
            }
            SpiderResponse renderedResponse = response.toBuilder()
                    .content(rendered)
                    .rawContent(rendered.getBytes(StandardCharsets.UTF_8))
                    .build();
            SpiderResult result = delegate.parse(renderedResponse);
            if (result != null) {
                result.setUrl(url);
            }
            return result;
        } catch (Exception e) {
            log.warn("[spider-parser] 浏览器渲染失败: {} ({})", url, e.toString());
            return null;
        }
    }

    /**
     * 打开待渲染的文档：优先用 {@code data:} 文档承载已抓到的 HTML，
     * 该方式不可用时回落到请求地址重新导航。
     *
     * @param page 页面
     * @param url  原始地址，可为空
     * @param html 已抓到的 HTML
     */
    private void navigate(BrowserPage page, String url, String html) {
        try {
            String base64 = Base64.getEncoder().encodeToString(html.getBytes(StandardCharsets.UTF_8));
            page.navigate("data:text/html;charset=utf-8;base64," + base64);
        } catch (Exception e) {
            if (StringUtils.isBlank(url)) {
                throw e;
            }
            page.navigate(url);
        }
    }

    /**
     * 判断内容类型是否可解析
     *
     * @param contentType 内容类型
     * @return 可解析返回 true
     */
    private boolean supports(String contentType) {
        if (StringUtils.isBlank(contentType)) {
            return false;
        }
        String lowerCase = contentType.toLowerCase(Locale.ROOT);
        for (String supported : SUPPORTED_TYPES) {
            if (lowerCase.startsWith(supported)) {
                return true;
            }
        }
        return false;
    }
}
