package com.chua.common.support.network.ip;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.spi.annotations.SpiDefault;

/**
 * IP 地理位置查询的空实现（默认实现）。
 *
 * <p>宿主未装配任何真实 IP 归属地数据源（ip2region / geoip2 / qqwry）时，
 * {@code ServiceProvider.of(IpPosition.class)} 一律回落到本实现：</p>
 * <ul>
 *   <li>{@link #query(String)} 恒返回 {@code null}；</li>
 *   <li>{@link #getCity(String)} 继承默认实现，因此恒返回 {@link GeoCity#EMPTY}；</li>
 *   <li>{@link #reverseGeocode(double, double)} 恒返回 {@link GeoCity#EMPTY}。</li>
 * </ul>
 *
 * <p>本类刻意做成「零依赖、零 I/O、构造无副作用」：SPI 的默认实现会在
 * {@code ServiceProvider} 构造期被急切实例化（{@code registerDefault}），
 * 一旦构造器抛异常，默认实现会被静默吞成 {@code null} 并污染默认缓存，
 * 后续所有回落路径都会失败。真实数据源实现必须各自用独立 SPI 名注册，
 * 不得占用 {@link IpPosition#NONE}。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@SpiDefault
@Spi(IpPosition.NONE)
public class NoneIpPosition implements IpPosition {

    /**
     * 查询指定 IP 的地理位置。
     *
     * <p>空实现永远返回 {@code null}，由 {@link #getCity(String)} 的默认实现
     * 转成 {@link GeoCity#EMPTY}，调用方无需判空。</p>
     *
     * @param ip IP 地址
     * @return 恒为 {@code null}
     */
    @Override
    public IpLocation query(String ip) {
        return null;
    }

    /**
     * 获取实现类型标识。
     *
     * @return 恒为 {@link IpPosition#NONE}
     */
    @Override
    public String getType() {
        return IpPosition.NONE;
    }
}