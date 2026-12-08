package com.chua.common.support.network.ip.pool;

import java.util.List;

/**
 * 测试专用静态采集器：返回由测试预置的固定条目（测试夹具，不 mock 池语义）。
 *
 * <p>无参构造（SPI 解析时会急切实例化）；预置条目为静态持有，默认空列表，
 * 测试用 {@link #setSupply(List)} 注入，结束后复位，避免跨用例污染。</p>
 *
 * <p>仅登记在 {@code src/test} 的 SPI 索引中，生产 jar 不含本类。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class TestStaticIpCollector implements IpCollector {

    /**
     * 测试预置条目（volatile 保证跨线程可见）。
     */
    private static volatile List<IpEntry> supply = List.of();

    /**
     * SPI 无参构造。
     */
    public TestStaticIpCollector() {
    }

    /**
     * 预置采集条目。
     *
     * @param entries 固定条目，null 视为采集失败
     */
    public static void setSupply(List<IpEntry> entries) {
        supply = entries;
    }

    /**
     * 复位为空采集。
     */
    public static void resetSupply() {
        supply = List.of();
    }

    @Override
    public List<IpEntry> collect() {
        return supply;
    }
}
