package com.chua.common.support.network.accelerate;

import com.chua.common.support.spi.annotations.Spi;

/**
 * gh-proxy.org 加速器。
 *
 * <p>把 GitHub 地址改写为 {@code https://gh-proxy.org/<原地址>}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("gh-proxy-org")
public class GhProxyOrgAccelerator extends AbstractPrefixAccelerator {

    /**
     * 节点地址
     */
    public static final String BASE = "https://gh-proxy.org/";

    /**
     * 默认构造。
     */
    public GhProxyOrgAccelerator() {
        super("gh-proxy-org", BASE);
    }
}
