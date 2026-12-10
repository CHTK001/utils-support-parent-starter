package com.chua.common.support.network.accelerate;

import com.chua.common.support.spi.annotations.Spi;

/**
 * ghfast.top 加速器。
 *
 * <p>把 GitHub 地址改写为 {@code https://ghfast.top/<原地址>}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("ghfast")
public class GhFastAccelerator extends AbstractPrefixAccelerator {

    /**
     * 节点地址
     */
    public static final String BASE = "https://ghfast.top/";

    /**
     * 默认构造。
     */
    public GhFastAccelerator() {
        super("ghfast", BASE);
    }
}
