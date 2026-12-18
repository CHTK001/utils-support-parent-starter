package com.chua.dns.support.scatter;

import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.scatter.Scatter;
import com.chua.dns.support.DnsServer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DNS 发现的两节点真实链路：两个节点共享同一个内嵌 DNS 服务端（一个发布/查询入口），
 * 各自发布 SRV/A/TXT 后经解析器互见。
 *
 * @author CH
 * @since 4.0.0.51
 */
class DnsScatterTwoNodeTest {

    @Test
    void twoNodesShareOneEmbeddedDnsServer() throws Exception {
        ServerSetting dnsSetting = ServerSetting.builder()
                .protocol("dns").host("127.0.0.1").port(0).build();
        DnsServer dns = new DnsServer(dnsSetting);
        dns.start();
        try {
            int dnsPort = dns.getPort();
            Scatter a = node("dns-a", 19971, dns, dnsPort);
            Scatter b = node("dns-b", 19972, dns, dnsPort);
            try {
                a.start();
                b.start();
                boolean converged = await(() -> size(a) >= 2 && size(b) >= 2, 20_000L);
                assertTrue(converged, "两节点共享内嵌 DNS 应互见: A=" + size(a) + " B=" + size(b));
            } finally {
                a.stop();
                b.stop();
            }
        } finally {
            dns.stop();
        }
    }

    private static Scatter node(String id, int port, DnsServer dns, int dnsPort) {
        return DnsScatterBuilder.dnsTcp()
                .nodeId(id + "@127.0.0.1:" + port)
                .groupId("dns-two")
                .host("127.0.0.1")
                .port(port)
                .servicePath("/dns-two")
                .autoDiscovery(false)
                .persistenceEnabled(false)
                .timeoutMillis(3000L)
                .zone("two.local")
                .resolver("dnsjava")
                .option("dns.server-instance", dns)
                .serverAddress("127.0.0.1:" + dnsPort)
                .build();
    }

    private static int size(Scatter scatter) {
        var all = scatter.discovery().getServiceAll("/dns-two");
        return all == null ? 0 : all.size();
    }

    private static boolean await(java.util.function.BooleanSupplier condition, long timeoutMillis)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(200L);
        }
        return condition.getAsBoolean();
    }
}
