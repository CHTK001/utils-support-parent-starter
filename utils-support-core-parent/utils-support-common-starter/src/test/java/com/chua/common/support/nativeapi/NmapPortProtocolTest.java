package com.chua.common.support.nativeapi;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Nmap 端口对应协议门户测试。
 *
 * <p>门户是 {@link NmapScanner.PortInfo} / {@link NmapScanner.ServiceInfo}，
 * 断言落在调用方真正读到的结论：传输层 {@code protocol} 不变、
 * 应用层 {@code serviceProtocol} 按端口推断且可被实测覆盖。</p>
 */
class NmapPortProtocolTest {

    @Test
    void portProtocolMapsWellKnownPorts() {
        assertEquals(PortProtocol.FTP, PortProtocol.forPort(21));
        assertEquals(PortProtocol.SSH, PortProtocol.forPort(22));
        assertEquals(PortProtocol.HTTP, PortProtocol.forPort(80));
        assertEquals(PortProtocol.HTTPS, PortProtocol.forPort(443));
        assertEquals(PortProtocol.MYSQL, PortProtocol.forPort(3306));
        assertEquals(PortProtocol.POSTGRESQL, PortProtocol.forPort(5432));
        assertEquals(PortProtocol.REDIS, PortProtocol.forPort(6379));
        assertEquals(PortProtocol.HTTP_PROXY, PortProtocol.forPort(8080));
        assertEquals(PortProtocol.UNKNOWN, PortProtocol.forPort(9999));
        assertEquals(PortProtocol.UNKNOWN, PortProtocol.forPort(0));
    }

    @Test
    void wireNameRoundTrips() {
        assertEquals("http-proxy", PortProtocol.HTTP_PROXY.wireName());
        assertEquals(PortProtocol.HTTP_PROXY, PortProtocol.fromWireName("http-proxy"));
        assertEquals(PortProtocol.MYSQL, PortProtocol.fromWireName("MySQL"));
        assertEquals(PortProtocol.UNKNOWN, PortProtocol.fromWireName(null));
        assertEquals(PortProtocol.UNKNOWN, PortProtocol.fromWireName("nope"));
    }

    @Test
    void portInfoDerivesServiceProtocolFromPort() {
        NmapScanner.PortInfo info = new NmapScanner.PortInfo();
        info.setPort(3306);
        info.setProtocol("TCP");
        assertEquals("TCP", info.getProtocol(), "传输层字段不得被应用层改写");
        assertEquals(PortProtocol.MYSQL, info.getServiceProtocol());
        assertNotNull(info.getServiceProtocol());
    }

    @Test
    void portInfoExplicitServiceProtocolWins() {
        NmapScanner.PortInfo info = new NmapScanner.PortInfo();
        info.setPort(8080);
        info.setServiceProtocol(PortProtocol.HTTP);
        assertEquals(PortProtocol.HTTP, info.getServiceProtocol(),
                "显式设置的实测协议优先于端口惯例");
    }

    @Test
    void serviceInfoDerivesServiceProtocolFromPort() {
        NmapScanner.ServiceInfo info = new NmapScanner.ServiceInfo();
        info.setPort(6379);
        assertEquals(PortProtocol.REDIS, info.getServiceProtocol());
        info.setServiceProtocol(PortProtocol.HTTP);
        assertEquals(PortProtocol.HTTP, info.getServiceProtocol());
    }
}
