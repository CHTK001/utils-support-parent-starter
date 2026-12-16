package com.chua.playwright.support.spider;

import com.chua.common.support.browser.BrowserEngine;
import com.chua.common.support.spi.annotations.ConditionalOnClass;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.crawler.support.BrowserSpiderParser;

/**
 * Playwright 浏览器渲染解析器
 *
 * <p>基于 {@link BrowserEngine} 契约驱动 Playwright，把已抓到的 HTML 交给真实浏览器
 * 重新渲染；解析逻辑在 {@link BrowserSpiderParser}，本类只声明 SPI 名称与默认引擎。</p>
 *
 * <p>SPI 名称：{@code playwright}，配合 {@code PlaywrightFetcher} 使用。
 * 内部持有浏览器实例，{@link #close()} 可释放资源。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi("playwright")
@ConditionalOnClass("com.microsoft.playwright.Playwright")
public class PlaywrightParser extends BrowserSpiderParser {

    /**
     * 默认构造器：使用 Playwright 引擎
     */
    public PlaywrightParser() {
        super(BrowserEngine.of("playwright"));
    }
}