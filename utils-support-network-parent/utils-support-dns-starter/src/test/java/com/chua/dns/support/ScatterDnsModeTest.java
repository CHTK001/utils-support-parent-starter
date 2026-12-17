package com.chua.dns.support;

import com.chua.common.support.network.discovery.Discovery;
import com.chua.common.support.scatter.ScatterBuilder;
import com.chua.common.support.scatter.discovery.AbstractScatterDiscovery;
import com.chua.common.support.scatter.discovery.ScatterDiscoveryProvider;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.dns.support.discovery.DnsScatterDiscovery;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * scatter 的 DNS 发现是 SPI 实现：核心只认 {@code ScatterDiscoveryProvider} 名与参数，
 * DNS 门户三种提供商（解析器 / 内嵌服务端 / 云记录管理器）由本模块实现。
 *
 * <p>断言落在业务结论：按 {@code discovery=dns} 选中本实现、按名自建 dnsjava 服务端、
 * 发布 SRV/A/TXT 记录后由解析器读回自身条目。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ScatterDnsModeTest {

    @Test
    void scatterDiscoversItselfThroughDnsPortal() throws Exception {
        ScatterDiscoveryProvider provider =
                ServiceProvider.of(ScatterDiscoveryProvider.class).getExtension("dns");
        assertNotNull(provider, "dns 应登记到 ScatterDiscoveryProvider SPI");

        AbstractScatterDiscovery discovery = ScatterBuilder.tcp()
                .nodeId("node-1")
                .groupId("g1")
                .port(19447)
                .autoDiscovery(false)
                .discovery("dns")
                .option("dns.zone", "test.local")
                .option("dns.resolver", "dnsjava")
                .option("dns.server", "dnsjava")
                .option("dns.server-port", 0)
                .buildDiscovery();
        assertNotNull(discovery, "dns.zone 非空时应选中 dns 发现实现");
        assertTrue(discovery instanceof DnsScatterDiscovery, "应创建 DnsScatterDiscovery");
        discovery.start();
        try {
            Set<Discovery> members = awaitMembers(discovery, 5_000L);
            assertEquals(1, members.size(), "自建 DNS 服务端 + 自解析应发现自身 1 个成员");
            Discovery self = members.iterator().next();
            assertEquals("node-1", self.getServerId());
            assertEquals(19447, self.getPort());
            assertTrue(self.getHost() != null && !self.getHost().isEmpty(), "A 记录应解析出主机地址");
        } finally {
            discovery.close();
        }
    }

    private static Set<Discovery> awaitMembers(AbstractScatterDiscovery discovery, long timeoutMillis)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        Set<Discovery> members = null;
        while (System.currentTimeMillis() < deadline) {
            members = discovery.getServiceAll(discovery.getSetting().getServicePath());
            if (members != null && !members.isEmpty()) {
                return members;
            }
            Thread.sleep(100L);
        }
        return members;
    }
}
