package com.chua.common.support.scatter.discovery;

import com.chua.common.support.scatter.ScatterSetting;
import com.chua.common.support.spi.annotations.Spi;

/**
 * tcp 网段 gossip 发现提供者（兜底：其余实现都不命中时使用）。
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("route")
public class RouteDiscoveryProvider implements ScatterDiscoveryProvider {

    @Override
    public boolean supports(ScatterSetting setting) {
        return true;
    }

    @Override
    public AbstractScatterDiscovery create(ScatterSetting setting) {
        return new RouteModeDiscovery(setting);
    }

    @Override
    public int order() {
        return Integer.MAX_VALUE;
    }
}
