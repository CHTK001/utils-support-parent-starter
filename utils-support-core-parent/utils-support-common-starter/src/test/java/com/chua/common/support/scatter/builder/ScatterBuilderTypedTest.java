package com.chua.common.support.scatter.builder;

import com.chua.common.support.scatter.TcpScatterBuilder;
import com.chua.common.support.scatter.UdpScatterBuilder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 类型化链式构建器门户测试：配置入口统一在 common，且各提供者只接受本家参数。
 *
 * @author CH
 * @since 4.0.0.51
 */
class ScatterBuilderTypedTest {

    @Test
    void typedBuildersRejectForeignOptions() {
        assertThrows(IllegalArgumentException.class,
                () -> DnsScatterBuilder.dnsTcp().option("kcp.mtu", 1200),
                "DNS 构建器必须拒绝 kcp.* 配置项");
        assertThrows(IllegalArgumentException.class,
                () -> KcpScatterBuilder.kcp().option("dns.zone", "scatter.local"),
                "KCP 构建器必须拒绝 dns.* 配置项");
    }

    @Test
    void dnsBuilderValidatesRangeAndRequiredZone() {
        assertThrows(IllegalArgumentException.class,
                () -> DnsScatterBuilder.dnsTcp().zone("  "), "zone 不能为空白");
        assertThrows(IllegalArgumentException.class,
                () -> DnsScatterBuilder.dnsTcp().zone("x.local").serverPort(70000), "端口越界必须拒绝");
        assertThrows(IllegalArgumentException.class,
                () -> DnsScatterBuilder.dnsTcp().zone("x.local").ttl(0), "TTL 必须 >= 1");
        assertThrows(IllegalStateException.class,
                () -> DnsScatterBuilder.dnsTcp().build(), "未设置 zone 时 build 必须失败");
    }

    @Test
    void tcpAndUdpBuildersKeepTheirOwnOptions() {
        assertThrows(UnsupportedOperationException.class,
                () -> new UdpScatterBuilder().seeds("127.0.0.1:19901"),
                "UDP 是广播发现，不支持 seeds");
        assertThrows(UnsupportedOperationException.class,
                () -> new UdpScatterBuilder().subnet("192.168.1.0/24"),
                "UDP 不做网段扫描，不支持 subnet");
        assertThrows(UnsupportedOperationException.class,
                () -> new TcpScatterBuilder().multicastGroup("239.255.0.1"),
                "TCP 不支持 multicastGroup");
    }

    @Test
    void typedBuildersSelectTheirProviders() {
        // buildDiscovery 需要 SPI 实现：common 只有 seed/udp/route，dns/kcp 在各自模块；
        // 这里只断言构建器正确设置 discovery 名与协议，不依赖实现模块是否在类路径。
        var dns = DnsScatterBuilder.dnsUdp().zone("typed.local").buildDiscovery();
        org.junit.jupiter.api.Assertions.assertEquals("dns", dns.getSetting().getDiscovery());
        var kcp = KcpScatterBuilder.kcp().port(0).buildDiscovery();
        org.junit.jupiter.api.Assertions.assertEquals("kcp", kcp.getSetting().getProtocol());
    }
}
