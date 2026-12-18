package com.chua.dns.support.scatter;

import com.chua.common.support.scatter.builder.DnsScatterBuilder;
import com.chua.common.support.scatter.discovery.AbstractScatterDiscovery;
import com.chua.dns.support.discovery.DnsScatterDiscovery;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DNS 链式构建器在 dns 模块内的落地测试：common 定义配置入口，本模块提供 SPI 实现。
 *
 * <p>构建器的参数校验在 common 的 {@code ScatterBuilderTypedTest} 覆盖，这里只断言
 * 「dns 实现真的被选中」这个需要本模块在类路径上才成立的行为。</p>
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
}
