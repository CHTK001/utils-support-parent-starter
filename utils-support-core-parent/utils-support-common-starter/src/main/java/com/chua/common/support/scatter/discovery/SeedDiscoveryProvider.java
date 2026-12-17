package com.chua.common.support.scatter.discovery;

import com.chua.common.support.scatter.ScatterSetting;
import com.chua.common.support.spi.annotations.Spi;

/**
 * seed 引导发现提供者（{@code seeds} 非空时命中）。
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("seed")
public class SeedDiscoveryProvider implements ScatterDiscoveryProvider {

    @Override
    public boolean supports(ScatterSetting setting) {
        return setting != null && setting.isSeedMode();
    }

    @Override
    public AbstractScatterDiscovery create(ScatterSetting setting) {
        return new SeedModeDiscovery(setting);
    }

    @Override
    public int order() {
        return 0;
    }
}
