package com.chua.dns.support.scatter;

import com.chua.common.support.scatter.discovery.AbstractScatterDiscovery;
import com.chua.dns.support.discovery.DnsScatterDiscovery;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DNS 链式构建器门户测试：类型化方法 + 配置校验，防止把别家参数写到 DNS 上。
 *
 * @author CH
 * @since 4.0.0.51
 */
class DnsScatterBuilderTest {

    @Test
    void typedBuilderSelectsDnsDiscovery() {
        AbstractScatterDiscovery discovery = DnsScatterBuilder.dnsTcp()
                .nodeId("dns-typed@127.0.0.1:19961")
                .groupId("dns-typed-group")
                .host("127.0.0.1")
                .port(19961)
                .zone("typed.local")
                .resolver("dnsjava")
                .server("dnsjava")
                .serverPort(0)
                .ttl(60)
                .buildDiscovery();
        assertInstanceOf(DnsScatterDiscovery.class, discovery, "应构建 DNS 发现实现");
        assertTrue("dns".equalsIgnoreCase(discovery.getSetting().getDiscovery()),
                "应为 DNS 发现提供商: " + discovery.getSetting().getDiscovery());
        assertEquals("typed.local", discovery.getSetting().option("dns.zone"));
    }

    @Test
    void builderValidatesConfiguration() {
        assertThrows(IllegalArgumentException.class,
                () -> DnsScatterBuilder.dnsTcp().option("kcp.mtu", 1200),
                "DNS 构建器必须拒绝 kcp.* 配置项");
        assertThrows(IllegalArgumentException.class,
                () -> DnsScatterBuilder.dnsTcp().zone("  "), "zone 不能为空白");
        assertThrows(IllegalArgumentException.class,
                () -> DnsScatterBuilder.dnsTcp().zone("x.local").serverPort(70000), "端口越界必须拒绝");
        assertThrows(IllegalArgumentException.class,
                () -> DnsScatterBuilder.dnsTcp().zone("x.local").ttl(0), "TTL 必须 >= 1");
        assertThrows(IllegalStateException.class,
                () -> DnsScatterBuilder.dnsTcp().build(), "未设置 zone 时 build 必须失败");
    }
}
