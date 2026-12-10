package com.chua.common.support.network.accelerate;

import com.chua.common.support.spi.annotations.Spi;

/**
 * gh-proxy.com 加速器。
 *
 * <p>把 GitHub 地址改写为 {@code https://gh-proxy.com/<原地址>}，例如
 * {@code https://gh-proxy.com/https://github.com/o/r/releases/download/v1/a.zip}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("gh-proxy")
public class GhProxyComAccelerator extends AbstractPrefixAccelerator {

    /**
     * 节点地址
     */
    public static final String BASE = "https://gh-proxy.com/";

    /**
     * 默认构造。
     */
    public GhProxyComAccelerator() {
        super("gh-proxy", BASE);
    }
}
