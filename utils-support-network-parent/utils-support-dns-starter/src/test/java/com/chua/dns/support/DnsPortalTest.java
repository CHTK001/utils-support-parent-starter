package com.chua.dns.support;

import com.chua.common.support.network.client.Client;
import com.chua.common.support.network.dns.DnsConfig;
import com.chua.common.support.network.dns.DnsRecord;
import com.chua.common.support.network.dns.DnsResolverProvider;
import com.chua.common.support.network.dns.DnsServerProvider;
import com.chua.common.support.network.server.Server;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DNS 门户测试：只经门户入口（Server / DnsServerProvider / DnsResolverProvider）驱动真实 UDP 链路。
 *
 * <p>断言落在业务结论上：记录内容、SRV 三元组、TXT 超长分块回读、NXDOMAIN 空结果，
 * 不 mock 报文与网络。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class DnsPortalTest {

    /**
     * 服务端与客户端各经门户取实例，真实 UDP 往返。
     */
    @Test
    void serverAndClientRoundTrip() throws Exception {
        DnsServerProvider server = DnsServerProvider.create(DnsServerProvider.DNSJAVA);
        assertNotNull(server, "dnsjava 服务端应已登记到 DnsServerProvider 门户");
        ServerSetting setting = ServerSetting.builder()
                .protocol("dns")
                .host("127.0.0.1")
                .port(0)
                .build();
        DnsServer dnsServer = new DnsServer(setting);
        dnsServer.addRecord(DnsRecord.builder()
                .name("app.test.local").type("A").content("127.0.0.1").ttl(30).build());
        dnsServer.addRecord(DnsRecord.builder()
                .name("_scatter-g1._tcp.test.local").type("SRV")
                .content("0 1 19390 app.test.local").ttl(30).build());
        dnsServer.addRecord(DnsRecord.builder()
                .name("app.test.local").type("TXT")
                .content("serverId=node-1;role=api").ttl(30).build());
        String longTxt = "k=" + "x".repeat(400);
        dnsServer.addRecord(DnsRecord.builder()
                .name("long.test.local").type("TXT").content(longTxt).ttl(30).build());
        dnsServer.start();
        try {
            int port = dnsServer.getPort();
            assertTrue(port > 0, "启动后应回写实际绑定端口");

            DnsResolverProvider client = DnsResolverProvider.create(DnsResolverProvider.DNSJAVA);
            assertNotNull(client, "dnsjava 客户端应已登记到 DnsResolverProvider 门户");
            client.config(DnsConfig.builder().baseUrl("127.0.0.1:" + port).timeoutMs(3_000L).build());

            List<DnsRecord> a = client.resolve("app.test.local", "A");
            assertEquals(1, a.size());
            assertEquals("127.0.0.1", a.get(0).getContent());
            assertEquals("A", a.get(0).getType());

            List<DnsRecord> srv = client.resolveSrv("_scatter-g1._tcp.test.local");
            assertEquals(1, srv.size());
            assertEquals("0 1 19390 app.test.local", srv.get(0).getContent());

            List<DnsRecord> txt = client.resolve("app.test.local", "TXT");
            assertEquals(1, txt.size());
            assertEquals("serverId=node-1;role=api", txt.get(0).getContent());

            List<DnsRecord> longRecords = client.resolve("long.test.local", "TXT");
            assertEquals(1, longRecords.size());
            assertEquals(longTxt, longRecords.get(0).getContent());

            assertTrue(client.resolve("missing.test.local", "A").isEmpty(), "不存在的名字应无记录");
        } finally {
            dnsServer.stop();
        }
    }

    /**
     * 门户约定：{@code port(0)} 表示由系统分配，不能被当成默认 53。
     */
    @Test
    void portalPortZeroBindsEphemeral() throws Exception {
        DnsServerProvider server = DnsServerProvider.create(DnsServerProvider.DNSJAVA);
        assertNotNull(server, "dnsjava 服务端应已登记到 DnsServerProvider 门户");
        server.port(0);
        server.bindHost("127.0.0.1");
        server.start();
        try {
            int port = server.getPort();
            assertTrue(port > 0, "port(0) 应交给系统分配");
            assertTrue(port != 53, "port(0) 不能被当成默认 53");
        } finally {
            server.stop();
        }
    }

    /**
     * 服务端同时可被通用服务端框架按协议名装配（Server 门户）。
     */
    @Test
    void serverIsRegisteredInServerFramework() {
        ServerSetting setting = ServerSetting.builder()
                .protocol("dns")
                .host("127.0.0.1")
                .port(0)
                .build();
        Server server = ServiceProvider.of(Server.class).getNewExtension("dns", setting);
        assertNotNull(server, "dns 协议应能在 Server 门户按名解析");
        assertEquals("dns", server.getProtocol());
        assertEquals(0, server.getPort());
    }

    /**
     * 客户端实现 common 的 {@link Client} 契约：close 后必须报告不可用，
     * 再次查询懒重建解析器并恢复可用（不能靠默认值冒充已连接）。
     */
    @Test
    void clientImplementsCommonClientContract() throws Exception {
        DnsServer dnsServer = new DnsServer(ServerSetting.builder()
                .protocol("dns")
                .host("127.0.0.1")
                .port(0)
                .build());
        dnsServer.addRecord(DnsRecord.builder()
                .name("contract.test.local").type("A").content("10.0.0.7").ttl(30).build());
        dnsServer.start();
        try {
            int port = dnsServer.getPort();
            DnsResolverProvider resolver = DnsResolverProvider.create(DnsResolverProvider.DNSJAVA);
            assertTrue(resolver instanceof Client, "dnsjava 客户端应实现 common 的 Client 契约");
            Client client = (Client) resolver;
            resolver.config(DnsConfig.builder().baseUrl("127.0.0.1:" + port).timeoutMs(3_000L).build());
            assertTrue(client.isConnected(), "刚配置完的客户端可继续发起调用");

            assertEquals(1, resolver.resolve("contract.test.local", "A").size());
            client.close();
            assertFalse(client.isConnected(), "close 后必须报告不可用");

            assertEquals(1, resolver.resolve("contract.test.local", "A").size(),
                    "再次查询应懒重建解析器");
            assertTrue(client.isConnected(), "懒重建后恢复可用");
        } finally {
            dnsServer.stop();
        }
    }
}
