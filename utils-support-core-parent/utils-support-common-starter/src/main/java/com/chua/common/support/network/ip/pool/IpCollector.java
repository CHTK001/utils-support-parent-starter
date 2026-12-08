package com.chua.common.support.network.ip.pool;

import java.util.List;

/**
 * IP 采集器 SPI 契约：从外部来源（代理服务商 API、静态配置、隧道服务等）采集一批可用的出口 IP。
 *
 * <p>实现类用 {@code @Spi} 标注并写入 SPI 索引
 * {@code META-INF/extensions/com.chua.common.support.network.ip.pool.IpCollector}，
 * 由 {@link IpPool} 经 {@code ServiceProvider.of(IpCollector.class)} 聚合后组成可用 IP 池。</p>
 *
 * <p><b>契约要求：</b></p>
 * <ul>
 *   <li>实现类构造器必须无副作用、不阻塞（SPI 解析时会急切实例化默认实现）；</li>
 *   <li>{@link #collect()} 允许失败：抛异常或返回空列表时，{@link IpPool} 会跳过该采集器并保留池中既有条目；</li>
 *   <li>同一出口 IP（协议 + host + port）不得重复产出，重复由 {@link IpPool} 去重。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 * @see IpPool
 * @see IpEntry
 */
public interface IpCollector {

    /**
     * 默认空采集器的 SPI 名。
     *
     * <p>宿主未装配任何真实采集器（代理 API / 静态名单 / 隧道服务）时，
     * SPI 取用一律回落到该实现：不抛异常、返回空列表，{@link IpPool} 保持空池
     * 并按「无可用 IP」处理。真实采集器实现必须各自用独立 SPI 名注册、
     * 不得抢占本默认名。</p>
     */
    String NONE = "none";

    /**
     * 采集一批可用出口 IP。
     *
     * <p>每次调用应返回当前时刻的可用条目；采集失败（网络错误、鉴权失败等）
     * 由实现自行处理——抛异常时 {@link IpPool#refresh()} 跳过该采集器。</p>
     *
     * @return 可用 IP 条目列表，允许为空；返回 null 视为采集失败
     */
    List<IpEntry> collect();

    /**
     * 获取实现类型标识。
     *
     * @return 类型标识（如 {@code "static"}、{@code "proxy-api"}）
     */
    default String getType() {
        return getClass().getSimpleName();
    }
}
