package com.chua.common.support.datasearch.network.proxy;

import com.chua.common.support.spi.annotations.Spi;

/**
 * 从 proxifly/free-proxy-list（GitHub）获取免费 HTTP 代理。
 *
 * <p>源为每行 {@code http://host:port} 的纯文本名单，单次可取数千条
 * （实测 4144 条、抽样可用率约 15%）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("proxifly")
public class ProxiflyProxyFetcher extends AbstractPlainTextProxyFetcher {

    /**
     * 源地址。
     */
    private static final String URL =
            "https://raw.githubusercontent.com/proxifly/free-proxy-list/main/proxies/protocols/http/data.txt";

    @Override
    protected String url() {
        return URL;
    }

    @Override
    public String getSourceName() {
        return "proxifly";
    }
}
