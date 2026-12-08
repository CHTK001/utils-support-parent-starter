package com.chua.common.support.network.ip.pool;

import java.util.List;

/**
 * 测试专用故障采集器：collect 恒抛异常（验证 refresh 的容错分支）。
 *
 * <p>仅登记在 {@code src/test} 的 SPI 索引中，生产 jar 不含本类。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class TestBrokenIpCollector implements IpCollector {

    @Override
    public List<IpEntry> collect() {
        throw new IllegalStateException("collector down");
    }
}
