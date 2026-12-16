package com.chua.cdp.support.spider;

import com.chua.common.support.browser.BrowserEngine;
import com.chua.common.support.spi.annotations.ConditionalOnClass;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.crawler.support.BrowserSpiderParser;

/**
 * CDP 浏览器渲染解析器
 *
 * <p>把已抓到的 HTML 交给真实浏览器重新渲染，提取执行 JavaScript 之后的标题与纯文本。
 * 解析逻辑在 {@link BrowserSpiderParser}，本类只声明 SPI 名称与默认引擎。</p>
 *
 * <p>SPI 名称：{@code cdp}。用完调用 {@link #close()} 释放浏览器。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi("cdp")
@ConditionalOnClass("com.chua.common.support.browser.BrowserEngine")
public class CdpParser extends BrowserSpiderParser {

    /**
     * 默认构造器：使用内置轻量 CDP 引擎
     */
    public CdpParser() {
        this(BrowserEngine.cdp());
    }

    /**
     * 复用已有浏览器引擎
     *
     * @param engine 浏览器引擎
     */
    public CdpParser(BrowserEngine engine) {
        super(engine);
    }
}