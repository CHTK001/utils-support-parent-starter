package com.chua.playwright.support.spider;

import com.chua.common.support.browser.BrowserEngine;
import com.chua.common.support.spi.annotations.ConditionalOnClass;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.crawler.support.BrowserSpiderFetcher;

/**
 * Playwright 浏览器渲染抓取器
 *
 * <p>基于 {@link BrowserEngine} 契约驱动 Playwright，抓取逻辑在
 * {@link BrowserSpiderFetcher}，本类只声明 SPI 名称与默认引擎。</p>
 *
 * <p>SPI 名称：{@code playwright}，配合 {@code PlaywrightParser} 使用。
 * 内部持有浏览器实例，{@link #close()} 可释放资源。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi("playwright")
@ConditionalOnClass("com.microsoft.playwright.Playwright")
public class PlaywrightFetcher extends BrowserSpiderFetcher {

    /**
     * 默认构造器：使用 Playwright 引擎
     */
    public PlaywrightFetcher() {
        super(BrowserEngine.of("playwright"));
    }
}