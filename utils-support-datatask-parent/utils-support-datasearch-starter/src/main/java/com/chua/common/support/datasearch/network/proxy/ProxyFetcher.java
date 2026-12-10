package com.chua.common.support.datasearch.network.proxy;

/**
 * 兼容别名：代理获取器 SPI 契约已下沉到
 * {@code com.chua.common.support.network.ip.pool.ProxyFetcher}（与 {@code IpCollector} 同包，
 * 供默认采集器 {@code ProxyFetcherIpCollector} 直接使用，避免 utils 层成环依赖）。
 *
 * <p>datasearch 内的各源实现继续实现本接口即可——它继承自下沉后的
 * {@link com.chua.common.support.network.ip.pool.ProxyFetcher}，因此会被采集器经 SPI 聚合到。
 * 新代码请直接使用下沉后的接口。</p>
 *
 * @author CH
 * @since 4.0.0.42
 * @see com.chua.common.support.network.ip.pool.ProxyFetcher
 */
public interface ProxyFetcher extends com.chua.common.support.network.ip.pool.ProxyFetcher {
}
