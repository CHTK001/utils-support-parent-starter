package com.chua.shield.support.spi.file;

import com.chua.common.support.spi.annotations.Spi;

import java.util.Set;

/**
 * 静态页面处理器：{@code .html}/{@code .htm}/{@code .css}/{@code .js} 整份加密。
 */
@Spi(value = "html", order = 90)
public final class HtmlFileProcessor extends AbstractSuffixFileProcessor {

    public HtmlFileProcessor() {
        super("html", Set.of(".html", ".htm", ".css", ".js"));
    }
}
