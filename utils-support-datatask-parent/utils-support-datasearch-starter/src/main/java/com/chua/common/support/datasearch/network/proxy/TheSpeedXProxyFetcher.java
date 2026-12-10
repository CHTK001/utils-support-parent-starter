package com.chua.common.support.datasearch.network.proxy;

import com.chua.common.support.spi.annotations.Spi;

/**
 * 从 TheSpeedX/PROXY-List（GitHub）获取免费 HTTP 代理。
 *
 * <p>源为每行 {@code host:port} 的纯文本名单，单次可取近两千条
 * （实测 1927 条、抽样可用率约 5%）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("thespeedx")
public class TheSpeedXProxyFetcher extends AbstractPlainTextProxyFetcher {

    /**
     * 源地址。
     */
    private static final String URL =
            "https://raw.githubusercontent.com/TheSpeedX/PROXY-List/master/http.txt";

    @Override
    protected String url() {
        return URL;
    }

    @Override
    public String getSourceName() {
        return "thespeedx";
    }
}
