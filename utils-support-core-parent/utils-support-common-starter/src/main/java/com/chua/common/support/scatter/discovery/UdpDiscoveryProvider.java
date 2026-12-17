package com.chua.common.support.scatter.discovery;

import com.chua.common.support.scatter.ScatterSetting;
import com.chua.common.support.spi.annotations.Spi;

/**
 * udp 多播/广播发现提供者（{@code autoDiscovery=true} 且协议为 udp 时命中）。
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("udp")
public class UdpDiscoveryProvider implements ScatterDiscoveryProvider {

    @Override
    public boolean supports(ScatterSetting setting) {
        return setting != null
                && setting.isAutoDiscovery()
                && "udp".equalsIgnoreCase(setting.getProtocol());
    }

    @Override
    public AbstractScatterDiscovery create(ScatterSetting setting) {
        return new UdpBroadcastDiscovery(setting);
    }

    @Override
    public int order() {
        return 10;
    }
}
