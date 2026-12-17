package com.chua.common.support.scatter;

import com.chua.common.support.network.discovery.Discovery;
import com.chua.common.support.scatter.node.ScatterNodeServer;
import com.chua.common.support.scatter.node.ScatterNodeServerProvider;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * scatter 门户测试：只经 {@link ScatterBuilder} 公开入口断言业务结论
 * （默认值、种子模式、双节点收敛、选路、离网剔除），不测内部实现类。
 */
class ScatterPortalTest {

    @Test
    void builderDefaults() {
        ScatterSetting setting = new ScatterSetting();
        assertEquals("tcp", setting.getProtocol());
        assertEquals("default", setting.getGroupId());
        assertEquals("/scatter", setting.getServicePath());
        assertEquals(30_000L, setting.getAutoDiscoveryIntervalMillis());
        assertEquals(3, setting.getFailRemoveCount());
        assertFalse(setting.isSeedMode());
        assertNull(setting.getDiscovery());
        assertTrue(setting.getOptions().isEmpty());
        assertTrue(setting.isAutoDiscovery());
        assertEquals("demo@127.0.0.1:19901", ScatterBuilder.tcp()
                .nodeId("demo@127.0.0.1:19901").buildDiscovery().getSetting().getNodeId());
    }

    @Test
    void seedModeDiscoveryPortAndHost() {
        ScatterSetting setting = new ScatterSetting();
        setting.setPort(19901);
        setting.setHost("127.0.0.1");
        setting.setSeeds(java.util.List.of("127.0.0.1:19901"));
        assertTrue(setting.isSeedMode());
        assertEquals(19901, setting.discoveryPort());
        assertEquals("127.0.0.1", setting.effectiveHost());
        setting.setAnnounceHost("10.0.0.10");
        assertEquals("10.0.0.10", setting.effectiveHost());
    }

    @Test
    void transportsAreSpiImplementations() {
        assertNotNull(ServiceProvider.of(ScatterNodeServerProvider.class).getExtension("tcp"),
                "tcp 节点服务端应登记为 SPI");
        assertNotNull(ServiceProvider.of(ScatterNodeServerProvider.class).getExtension("udp"),
                "udp 节点服务端应登记为 SPI");
        assertNotNull(ServiceProvider.of(ScatterRemoteClient.class).getExtension("tcp"),
                "tcp 远程客户端应登记为 SPI");
        assertNotNull(ServiceProvider.of(ScatterRemoteClient.class).getExtension("udp"),
                "udp 远程客户端应登记为 SPI");

        ScatterNodeServer tcp = ScatterBuilder.tcp().port(0)
                .buildNodeServer(frame -> new byte[0]);
        assertNotNull(tcp, "tcp 节点服务端应由 SPI 创建");
        ScatterNodeServer udp = ScatterBuilder.tcp().port(0)
                .nodeServerName("udp")
                .buildNodeServer(frame -> new byte[0]);
        assertNotNull(udp, "nodeServerName=udp 应命中 udp 实现");
        assertNotNull(ScatterBuilder.udp().port(0).buildRemoteClient(), "远程客户端应按 protocol 取 SPI 实现");
    }

    @Test
    void unknownProtocolFallsBackToTcpTransport() {
        ScatterSetting custom = new ScatterSetting();
        custom.setProtocol("vertx-tcp");
        custom.setPort(0);
        ScatterNodeServer nodeServer = new TcpScatterBuilder(custom)
                .buildNodeServer(frame -> new byte[0]);
        assertNotNull(nodeServer, "未知协议应回落 tcp 节点服务端（历史行为）");
        assertNotNull(new TcpScatterBuilder(custom).buildRemoteClient(),
                "未知协议的远程客户端也应回落 tcp 实现");
    }

    @Test
    void zeroConfigStartSelfRegistersControlPlane() throws Exception {
        // 零配置：groupId/host/port/servicePath/autoDiscovery/persistenceEnabled/nodeId 全走缺省，
        // start() 内部 registerSelf() 自注册控制面条目，不由调用方额外登记
        Scatter scatter = ScatterBuilder.tcp().build();
        try {
            scatter.start();
            Collection<Discovery> all = scatter.discovery().getServiceAll("/scatter");
            assertFalse(all.isEmpty(), "零配置启动后应能读回内部自注册的控制面条目");
            assertTrue(scatter.getPort() > 0, "系统分配端口应回写");
            assertTrue(all.stream().anyMatch(d -> "tcp".equalsIgnoreCase(d.getProtocol())),
                    "自注册条目应为 tcp 控制面");
        } finally {
            scatter.discovery().leave();
            scatter.close();
        }
    }

    @Test
    void dualNodeConvergesAndPicksPeer() throws Exception {
        Scatter a = ScatterBuilder.tcp()
                .nodeId("portal-a@127.0.0.1:19911")
                .groupId("portal-group")
                .host("127.0.0.1")
                .port(19911)
                .servicePath("/portal-service")
                .autoDiscovery(false)
                .persistenceEnabled(false)
                .autoDiscoveryInterval(1000)
                .timeoutMillis(5000)
                .build();
        Scatter b = null;
        try {
            a.start();
            b = ScatterBuilder.tcp()
                    .nodeId("portal-b@127.0.0.1:19912")
                    .groupId("portal-group")
                    .host("127.0.0.1")
                    .port(19912)
                    .servicePath("/portal-service")
                    .seeds("127.0.0.1:19911")
                    .persistenceEnabled(false)
                    .autoDiscoveryInterval(1000)
                    .timeoutMillis(5000)
                    .build();
            b.start();

            // 控制面条目由 start() 内部 registerSelf() 自注册；此处只登记业务 HTTP 端点
            a.discovery().registerService("/portal-service", business(
                    "portal-a@127.0.0.1:19911", 18090));
            b.discovery().registerService("/portal-service", business(
                    "portal-b@127.0.0.1:19912", 18091));

            // 种子同步收敛：轮询等两节点互见（回环首轮约数秒，给足 20s）
            boolean converged = false;
            for (int i = 0; i < 20 && !converged; i++) {
                Collection<Discovery> all = a.discovery().getServiceAll("/portal-service");
                converged = all.stream().anyMatch(d -> "portal-b@127.0.0.1:19912:http".equals(d.getServerId()))
                        && all.stream().anyMatch(d -> "portal-b@127.0.0.1:19912".equals(d.getServerId()));
                if (!converged) {
                    Thread.sleep(1000);
                }
            }
            assertTrue(converged, "A 应在超时内见到 B 的 tcp 与 http 条目");

            Discovery picked = a.discovery().getService("/portal-service", "weight", "http");
            assertNotNull(picked);
            assertEquals("http", picked.getProtocol());

            // 优雅离网：B 先 leave 再关，A 应在超时内不再见到 B 条目
            b.discovery().leave();
            b.close();
            b = null;
            boolean removed = false;
            for (int i = 0; i < 15 && !removed; i++) {
                removed = a.discovery().getServiceAll("/portal-service").stream()
                        .noneMatch(d -> d.getServerId() != null && d.getServerId().startsWith("portal-b@"));
                if (!removed) {
                    Thread.sleep(1000);
                }
            }
            assertTrue(removed, "B 离网后 A 应剔除 B 全部条目");
        } finally {
            if (b != null) {
                b.discovery().leave();
                b.close();
            }
            a.discovery().leave();
            a.close();
        }
    }

    private static Discovery business(String nodeId, int businessPort) {
        return Discovery.builder()
                .serverId(nodeId + ":http")
                .scatterId("portal-group")
                .protocol("http")
                .host("127.0.0.1")
                .port(businessPort)
                .uriSpec("/portal-service")
                .weight(1.0)
                .metadata(Map.of(
                        "context-path", "",
                        "node-id", nodeId,
                        "owner-node-id", nodeId))
                .build();
    }
}
