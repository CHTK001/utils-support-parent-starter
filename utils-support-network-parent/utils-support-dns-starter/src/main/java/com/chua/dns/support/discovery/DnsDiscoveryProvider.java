package com.chua.dns.support.discovery;

import com.chua.common.support.scatter.ScatterSetting;
import com.chua.common.support.scatter.discovery.AbstractScatterDiscovery;
import com.chua.common.support.scatter.discovery.ScatterDiscoveryProvider;
import com.chua.common.support.spi.annotations.Spi;

/**
 * DNS 发现提供者：配置了 {@code options["dns.zone"]} 时接管 scatter 发现。
 *
 * <p>本类是 scatter 的 SPI 实现（别名 {@code dns}），scatter 核心不 import DNS 门户类型；
 * 顺序值 5 位于 seed(0) 之后、udp(10) 之前，与历史优先级一致
 * （seed &gt; dns &gt; udp &gt; route）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("dns")
public class DnsDiscoveryProvider implements ScatterDiscoveryProvider {

    /**
     * DNS zone 参数名
     */
    private static final String OPTION_ZONE = "dns.zone";

    @Override
    public boolean supports(ScatterSetting setting) {
        if (setting == null) {
            return false;
        }
        Object zone = setting.option(OPTION_ZONE);
        return zone != null && !String.valueOf(zone).trim().isEmpty();
    }

    @Override
    public AbstractScatterDiscovery create(ScatterSetting setting) {
        return new DnsScatterDiscovery(setting);
    }

    @Override
    public int order() {
        return 5;
    }
}
