package com.chua.common.support.datasearch.network.proxy;

import com.chua.common.support.spi.annotations.Spi;

/**
 * 从 monosans/proxy-list（GitHub）获取免费 HTTP 代理。
 *
 * <p>源为每行 {@code host:port} 的纯文本名单，维护方定期剔除失效条目，
 * 是免费源中实测可用率较高的一档（抽样约 20%）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("monosans")
public class MonosansProxyFetcher extends AbstractPlainTextProxyFetcher {

    /**
     * 源地址。
     */
    private static final String URL =
            "https://raw.githubusercontent.com/monosans/proxy-list/main/proxies/http.txt";

    @Override
    protected String url() {
        return URL;
    }

    @Override
    public String getSourceName() {
        return "monosans";
    }
}
