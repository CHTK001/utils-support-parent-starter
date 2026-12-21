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
    void scanPrefilterDefaultsToNoneAndNormalizes() {
        ScatterSetting setting = new ScatterSetting();
        // 默认不预过滤：行为必须与历史一致，ARP 是可选加速
        assertEquals("none", setting.getScanPrefilter());
        assertEquals("none", setting.effectiveScanPrefilter());
        assertTrue(setting.scanPrefilterSameBroadcastOnly(), "默认只对同广播域候选启用");
        assertEquals(0L, setting.effectiveScanPrefilterTimeoutMillis());

        setting.setScanPrefilter("  ARP ");
        assertEquals("arp", setting.effectiveScanPrefilter(), "实现名应去空白并小写");
        setting.setScanPrefilter("");
        assertEquals("none", setting.effectiveScanPrefilter(), "空值按 none 处理");
        setting.setScanPrefilter(null);
        assertEquals("none", setting.effectiveScanPrefilter(), "null 按 none 处理");
    }

    @Test
    void routeScanFallsBackWhenPrefilterUnavailable() throws Exception {
        // 预过滤不可用（如 Windows 的 arp 实现）时必须保留原候选集继续探测，
        // 不能让「可选加速」变成可用性依赖。
        Scatter scatter = ScatterBuilder.tcp()
                .nodeId("pf-portal@127.0.0.1:19961")
                .groupId("pf-portal")
                .host("127.0.0.1")
                .port(19961)
                .servicePath("/pf-portal")
                .subnet("10.99.99.0/30")
                .scanPrefilter("arp")
                .persistenceEnabled(false)
                .timeoutMillis(500)
                .build();
        try {
            scatter.start();
            com.chua.common.support.scatter.discovery.AbstractScatterDiscovery d =
                    (com.chua.common.support.scatter.discovery.AbstractScatterDiscovery)
                            scatter.discovery();
            // 只要能正常跑完一轮（内部会尝试 arp 预过滤并失败回退），不抛异常即通过
            d.triggerDiscoveryRound();
            assertNotNull(d.getServiceAll("/pf-portal"), "预过滤失败后仍应能读到服务表");
        } finally {
            scatter.discovery().leave();
            scatter.close();
        }
    }

    @Test
    void announceDefaultsKeepUdpPayloadSmall() {
        ScatterSetting setting = new ScatterSetting();
        // 默认只宣告自身：UDP 单数据报不应携带全量服务表（成员多时必超 MTU）
        assertEquals("self", setting.getAnnounceMode());
        assertTrue(setting.isSelfOnlyAnnounce(), "默认应为 self 模式");
        assertEquals(1, setting.getAnnounceBurst());
        assertEquals(300L, setting.getAnnounceBurstIntervalMillis());
        assertEquals(1, setting.getMulticastTtl());
        assertTrue(setting.isMulticastPerInterface(), "默认按网卡逐个收发多播");

        // 只有显式 table 才回退到历史全表行为（大小写不敏感）
        setting.setAnnounceMode("table");
        assertFalse(setting.isSelfOnlyAnnounce());
        setting.setAnnounceMode("TABLE");
        assertFalse(setting.isSelfOnlyAnnounce());
        setting.setAnnounceMode("  ");
        assertTrue(setting.isSelfOnlyAnnounce(), "空值应按默认 self 处理");
    }

    @Test
    void announcePayloadCarriesOnlySelfWhenTableGrows() throws Exception {
        Scatter scatter = ScatterBuilder.tcp()
                .nodeId("portal-ann@127.0.0.1:19921")
                .groupId("portal-ann")
                .host("127.0.0.1")
                .port(19921)
                .servicePath("/portal-ann")
                .autoDiscovery(false)
                .persistenceEnabled(false)
                .build();
        try {
            scatter.start();
            java.lang.reflect.Method payload =
                    com.chua.common.support.scatter.discovery.AbstractScatterDiscovery.class
                            .getDeclaredMethod("announcePayloadBytes");
            payload.setAccessible(true);
            int before = ((byte[]) payload.invoke(scatter.discovery())).length;

            // 往表里灌 200 个业务端点，全表 JSON 会远超 UDP 单包余量
            for (int i = 0; i < 200; i++) {
                scatter.discovery().registerService("/portal-ann", Discovery.builder()
                        .serverId("portal-ann@127.0.0.1:19921:filler" + i)
                        .scatterId("portal-ann")
                        .protocol("http")
                        .host("127.0.0.1")
                        .port(20000 + i)
                        .uriSpec("/portal-ann")
                        .weight(1.0)
                        .build());
            }
            int after = ((byte[]) payload.invoke(scatter.discovery())).length;

            assertTrue(before < 600, "自身条目宣告应只有几百字节，实测 " + before);
            assertEquals(before, after,
                    "成员从 1 涨到 201 后，宣告载荷不应随之增长（仍只带自身），before=" + before + " after=" + after);
        } finally {
            scatter.discovery().leave();
            scatter.close();
        }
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
