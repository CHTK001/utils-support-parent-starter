package com.chua.common.support.datasearch.network.proxy;

import com.chua.common.support.spi.annotations.Spi;

/**
 * 从 api.openproxylist.xyz 获取免费 HTTP 代理。
 *
 * <p>源为每行 {@code host:port} 的纯文本名单，单次可取五千余条
 * （实测 5548 条、抽样可用率约 5%）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("openproxylist")
public class OpenProxyListFetcher extends AbstractPlainTextProxyFetcher {

    /**
     * 源地址。
     */
    private static final String URL = "https://api.openproxylist.xyz/http.txt";

    @Override
    protected String url() {
        return URL;
    }

    @Override
    public String getSourceName() {
        return "openproxylist";
    }
}
