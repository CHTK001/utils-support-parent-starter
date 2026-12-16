package com.chua.common.support.nativeapi;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
    void portProtocolCoversEveryTableEntry() {
        int[] ports = {21, 22, 23, 25, 53, 80, 110, 143, 443, 445, 993, 995,
                1433, 3306, 3389, 5432, 6379, 8080, 8443};
        PortProtocol[] expected = {
                PortProtocol.FTP, PortProtocol.SSH, PortProtocol.TELNET, PortProtocol.SMTP,
                PortProtocol.DNS, PortProtocol.HTTP, PortProtocol.POP3, PortProtocol.IMAP,
                PortProtocol.HTTPS, PortProtocol.SMB, PortProtocol.IMAPS, PortProtocol.POP3S,
                PortProtocol.MSSQL, PortProtocol.MYSQL, PortProtocol.RDP,
                PortProtocol.POSTGRESQL, PortProtocol.REDIS, PortProtocol.HTTP_PROXY,
                PortProtocol.HTTPS_ALT};
        for (int i = 0; i < ports.length; i++) {
            assertEquals(expected[i], PortProtocol.forPort(ports[i]), "端口 " + ports[i] + " 映射不符");
        }
        assertEquals(ports.length, expected.length, "端口与期望表长度必须一致");
    }

    @Test
    void smbEntryIsConsistent() {
        assertEquals(PortProtocol.SMB, PortProtocol.forPort(445), "445 惯例为 SMB");
        assertEquals("smb", PortProtocol.SMB.wireName());
        assertEquals(PortProtocol.SMB, PortProtocol.fromWireName("smb"));
        assertEquals(PortProtocol.SMB, PortProtocol.fromWireName("SMB"));

        NmapScanner.PortInfo info = new NmapScanner.PortInfo();
        info.setPort(445);
        info.setProtocol("TCP");
        assertEquals(PortProtocol.SMB, info.getServiceProtocol(), "PortInfo(445) 应推断为 SMB 而非 HTTPS");
    }

    @Test
    void everyWireNameRoundTrips() {
        for (PortProtocol value : PortProtocol.values()) {
            assertEquals(value, PortProtocol.fromWireName(value.wireName()),
                    "wireName 必须能回解: " + value.wireName());
            assertEquals(value, PortProtocol.fromWireName(value.wireName().toUpperCase()),
                    "wireName 解析必须大小写不敏感: " + value.wireName());
        }
    }

    @Test
    void serviceInfoInfersSmbFromPort445() {
        NmapScanner.ServiceInfo info = new NmapScanner.ServiceInfo();
        info.setPort(445);
        assertEquals(PortProtocol.SMB, info.getServiceProtocol(), "ServiceInfo(445) 应推断为 SMB");
        info.setPort(443);
        assertEquals(PortProtocol.HTTPS, info.getServiceProtocol(), "ServiceInfo(443) 应推断为 HTTPS");
    }

    @Test
    void serviceProtocolDistinguishesSmbFromHttpsByPort() {
        NmapScanner.PortInfo smb = new NmapScanner.PortInfo();
        smb.setPort(445);
        NmapScanner.PortInfo https = new NmapScanner.PortInfo();
        https.setPort(443);
        assertEquals(PortProtocol.SMB, smb.getServiceProtocol());
        assertEquals(PortProtocol.HTTPS, https.getServiceProtocol());
        assertNotEquals(smb.getServiceProtocol(), https.getServiceProtocol(), "445 与 443 不得同值");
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
