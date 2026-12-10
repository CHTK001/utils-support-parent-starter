package com.chua.common.support.network.ip.pool;

import java.util.List;

/**
 * 代理获取器 SPI 契约：从一个代理源拉取一批代理地址。
 *
 * <p>产出复用极简约定：每项为 {@code host:port}，可选带 {@code protocol://} 前缀
 * （{@code http://} / {@code socks5://}），由 {@link ProxyFetcherIpCollector}
 * 统一解析为 {@link IpEntry}。实现类只负责「取到文本」，不解析、不入池。</p>
 *
 * <p>实现类用 {@code @Spi} 标注并写入 SPI 索引
 * {@code META-INF/extensions/com.chua.common.support.network.ip.pool.ProxyFetcher}，
 * 由 {@link ProxyFetcherIpCollector} 经 {@code ServiceProvider} 聚合。</p>
 *
 * <p><b>契约要求：</b></p>
 * <ul>
 *   <li>构造器无副作用、不阻塞（SPI 解析时会实例化）；</li>
 *   <li>{@link #fetchProxies()} 允许失败：抛异常或返回 null/空列表时，采集器跳过该源；</li>
 *   <li>单次调用应有超时，不得无限阻塞采集线程。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.42
 * @see ProxyFetcherIpCollector
 * @see IpCollector
 */
public interface ProxyFetcher {

    /**
     * 获取代理列表。
     *
     * @return 代理地址列表，格式为 {@code host:port} 或 {@code protocol://host:port}
     */
    List<String> fetchProxies();

    /**
     * 获取代理源名称。
     *
     * @return 代理源名称
     */
    String getSourceName();
}
