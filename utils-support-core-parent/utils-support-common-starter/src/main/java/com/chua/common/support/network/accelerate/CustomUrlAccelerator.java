package com.chua.common.support.network.accelerate;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;

/**
 * 自定义加速器。
 *
 * <p>节点地址由 {@code plugin.network.accelerate.custom.base} 提供，支持两种形态：</p>
 * <ul>
 *   <li>前缀：{@code https://my-mirror/} → {@code https://my-mirror/<原地址>}</li>
 *   <li>模板：{@code https://my-mirror/fetch?u={url}} → 占位符被原地址原样替换</li>
 * </ul>
 *
 * <p>与前缀型内置加速器不同，自定义加速器接受任意绝对 HTTP(S) 地址（不限于 GitHub），
 * 便于接入自建镜像；未配置节点时一律原样返回。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("custom")
public class CustomUrlAccelerator extends AbstractPrefixAccelerator {

    /**
     * 显式节点地址（构造注入时优先于系统属性）
     */
    private final String explicitBase;

    /**
     * 默认构造：节点地址读系统属性 {@code plugin.network.accelerate.custom.base}。
     */
    public CustomUrlAccelerator() {
        this(null);
    }

    /**
     * 指定节点地址构造。
     *
     * @param base 前缀或含 {@code {url}} 的模板；null 表示读系统属性
     */
    public CustomUrlAccelerator(String base) {
        super("custom", "");
        this.explicitBase = base;
    }

    @Override
    protected String base() {
        return StringUtils.isNotBlank(explicitBase) ? explicitBase : super.base();
    }

    @Override
    public boolean supports(String url) {
        return isAbsolute(url) && !isAccelerated(url);
    }
}
