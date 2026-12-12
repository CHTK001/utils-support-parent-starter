package com.chua.common.support.network.ip.pool;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link IpCollector} 门户测试：默认空采集器的契约面。
 *
 * <p>门户入口 = {@code ServiceProvider.of(IpCollector.class)}（经 {@link IpPool} 聚合）；
 * 本类路径上真实采集器只有默认 {@code none}（{@code proxy-fetcher} 需外部代理源，
 * 只验已注册）。断言落在「注册表含 NONE/PROXY-FETCHER、未知类型回落默认空实现、
 * collect 恒为空列表不抛错、getType 为实现类名」上。</p>
 */
class IpCollectorTest {

    @Test
    void noneAndProxyFetcherAreRegistered() {
        Set<String> names = ServiceProvider.of(IpCollector.class).getExtensions();
        assertTrue(names.contains("NONE"), "注册表必须含 NONE，实际 " + names);
        assertTrue(names.contains("PROXY-FETCHER"), "注册表必须含 PROXY-FETCHER，实际 " + names);
        assertEquals("none", IpCollector.NONE);
    }

    @Test
    void defaultCollectorAlwaysReturnsEmpty() {
        IpCollector none = ServiceProvider.of(IpCollector.class).getExtension(IpCollector.NONE);
        assertNotNull(none);
        assertEquals(DefaultIpCollector.class, none.getClass());
        assertEquals(List.of(), none.collect(), "默认采集器必须恒返回空列表");
        assertEquals(List.of(), none.collect(), "重复采集仍为空（幂等无副作用）");
        assertEquals("DefaultIpCollector", none.getType(),
                "getType 默认取实现类简单名");
    }

    @Test
    void unknownCollectorFallsBackToDefaultEmpty() {
        IpCollector fallback = ServiceProvider.of(IpCollector.class).getExtension("no-such-collector");
        assertNotNull(fallback, "@SpiDefault 必须兜底，未知类型不得返回 null");
        assertEquals(DefaultIpCollector.class, fallback.getClass());
        assertEquals(List.of(), fallback.collect());
    }
}
