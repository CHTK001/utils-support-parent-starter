package com.chua.common.support.network.accelerate;

/**
 * 请求地址加速器契约。
 *
 * <p>把原始请求地址改写为经加速节点转发的地址（如 GitHub 的
 * {@code https://gh-proxy.com/https://github.com/...}）。实现通过
 * {@code ServiceProvider.of(UrlAccelerator.class)} 按 {@link #name()} 取用，
 * 调用方统一走 {@link AcceleratePortal}，不要直接 new 实现。</p>
 *
 * <p>实现必须同时满足：{@code @Spi} 注解注册扩展名，并登记
 * {@code META-INF/extensions/com.chua.common.support.network.accelerate.UrlAccelerator} 索引，
 * 缺一即不可能被 {@link com.chua.common.support.spi.ServiceProvider} 发现。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface UrlAccelerator {

    /**
     * 加速器名称（对应 SPI 扩展名）。
     *
     * @return 名称
     */
    String name();

    /**
     * 加速节点基础地址或模板。
     *
     * <p>前缀型（如 {@code https://gh-proxy.com/}）直接拼在原地址前；
     * 模板型含 {@code {url}} 占位符时替换原地址。未配置返回空串。</p>
     *
     * @return 基础地址或模板
     */
    String prefix();

    /**
     * 该加速器是否处理此地址。
     *
     * @param url 原始请求地址
     * @return true 表示可以由本加速器改写
     */
    boolean supports(String url);

    /**
     * 改写请求地址。
     *
     * <p>不支持、未配置节点或已经是加速地址时原样返回，保证可重复调用。</p>
     *
     * @param url 原始请求地址
     * @return 加速后的地址
     */
    String accelerate(String url);
}
