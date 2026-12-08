package com.chua.jvppeteer.support.spider;

import com.chua.common.support.browser.BrowserEngine;
import com.chua.common.support.spi.annotations.ConditionalOnClass;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.crawler.support.BrowserSpiderFetcher;

/**
 * Jvppeteer 浏览器渲染抓取器
 *
 * <p>基于 {@link BrowserEngine} 契约驱动 Jvppeteer，抓取逻辑在
 * {@link BrowserSpiderFetcher}，本类只声明 SPI 名称与默认引擎。</p>
 *
 * <p>SPI 名称：{@code jvppeteer}。内部持有浏览器实例，
 * 用完调用 {@link #close()} 释放。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi("jvppeteer")
@ConditionalOnClass("com.ruiyun.jvppeteer.cdp.core.Puppeteer")
public class JvppeteerFetcher extends BrowserSpiderFetcher {

    /**
     * 默认构造器：使用 Jvppeteer 引擎
     */
    public JvppeteerFetcher() {
        super(BrowserEngine.of("jvppeteer"));
    }
}