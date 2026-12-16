package com.chua.cdp.support.spider;

import com.chua.common.support.browser.BrowserEngine;
import com.chua.common.support.spi.annotations.ConditionalOnClass;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.crawler.support.BrowserSpiderFetcher;

/**
 * CDP 浏览器渲染抓取器
 *
 * <p>CDP 引擎是 common-starter 自带的轻量实现（JDK ProcessBuilder + WebSocket），
 * 不引入 Playwright / Jvppeteer / Selenium 等任何第三方浏览器依赖。
 * 抓取逻辑在 {@link BrowserSpiderFetcher}，本类只声明 SPI 名称与默认引擎。</p>
 *
 * <p>SPI 名称：{@code cdp}。抓取时复用同一个浏览器进程，只在需要时创建标签页；
 * 用完调用 {@link #close()} 释放浏览器。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi("cdp")
@ConditionalOnClass("com.chua.common.support.browser.BrowserEngine")
public class CdpFetcher extends BrowserSpiderFetcher {

    /**
     * 默认构造器：使用内置轻量 CDP 引擎
     */
    public CdpFetcher() {
        this(BrowserEngine.cdp());
    }

    /**
     * 复用已有浏览器引擎
     *
     * @param engine 浏览器引擎
     */
    public CdpFetcher(BrowserEngine engine) {
        super(engine);
    }
}