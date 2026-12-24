package com.chua.common.support.scatter;

import com.chua.common.support.network.discovery.Discovery;
import com.chua.common.support.scatter.discovery.AbstractScatterDiscovery;
import com.chua.common.support.scatter.node.ScatterNodeHandler;
import com.chua.common.support.scatter.node.ScatterNodeServer;
import com.chua.common.support.scatter.protocol.ScatterFrame;
import com.chua.common.support.scatter.protocol.ScatterProtocol;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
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
            AbstractScatterDiscovery d = (AbstractScatterDiscovery) scatter.discovery();
            long rounds = d.triggerDiscoveryRound();
            assertTrue(rounds >= 1, "预过滤不可用时发现轮仍必须完成并计数，实际轮次 " + rounds);
            Collection<Discovery> services = d.getServiceAll("/pf-portal");
            assertTrue(services.stream().anyMatch(s -> "pf-portal@127.0.0.1:19961".equals(s.getServerId())),
                    "预过滤不可用时仍应保留自身控制面条目，实际 " + services);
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
    void transportsAreSpiImplementations() throws Exception {
        // TCP / UDP 节点服务端与远程客户端经 SPI 构建后走真实帧往返（REQ -> RESP）
        assertTransportRoundTrip(ScatterBuilder.tcp().host("127.0.0.1").port(0).timeoutMillis(1500), "tcp");
        assertTransportRoundTrip(ScatterBuilder.udp().host("127.0.0.1").port(0).timeoutMillis(1500), "udp");
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void unknownProtocolFallsBackToTcpTransport() throws Exception {
        ScatterBuilder builder = new ScatterBuilder("vertx-tcp") {
        };
        builder.host("127.0.0.1");
        builder.port(0);
        builder.timeoutMillis(1500);
        ScatterNodeServer nodeServer = builder.buildNodeServer(respondingHandler());
        ScatterRemoteClient remoteClient = builder.buildRemoteClient();
        try {
            nodeServer.start();
            int port = nodeServer.getPort();
            assertTrue(port > 0, "未知协议应回落 tcp 节点服务端并绑定实际端口，实际 " + port);
            ScatterNode node = new ScatterNode("peer@vertx-tcp", "127.0.0.1", port, "vertx-tcp", "g", "/s");
            ScatterResult<List<Discovery>> result = remoteClient.invoke(
                    new ScatterContext("req-fallback", "/s", 1500), node, 1500);
            assertTrue(result.isSuccess(),
                    "未知协议的远程客户端应回落 tcp 帧传输并收到 RESP，实际 error=" + result.getError());
            assertTrue(result.getData().isEmpty(), "对端返回空服务表，实际 " + result.getData());
        } finally {
            remoteClient.close();
            nodeServer.stop();
        }
    }

    /**
     * 构建节点服务端与远程客户端做一次真实帧往返，对端返回空服务表 RESP。
     *
     * @param builder  协议构建器（tcp / udp）
     * @param protocol 协议名（同时作为 SPI 别名）
     */
    private static void assertTransportRoundTrip(ScatterBuilder<?> builder, String protocol) throws Exception {
        ScatterNodeServer server = builder.buildNodeServer(respondingHandler());
        ScatterRemoteClient client = builder.buildRemoteClient();
        try {
            server.start();
            int port = server.getPort();
            assertTrue(port > 0, protocol + " 节点服务端启动后应回写系统分配端口，实际 " + port);
            ScatterNode node = new ScatterNode("peer@" + protocol, "127.0.0.1", port, protocol, "g", "/s");
            ScatterResult<List<Discovery>> result = client.invoke(
                    new ScatterContext("req-" + protocol, "/s", 1500), node, 1500);
            assertTrue(result.isSuccess(), protocol + " 传输应完成请求-响应，实际 error=" + result.getError());
            assertTrue(result.getData().isEmpty(), protocol + " 对端返回空服务表，实际 " + result.getData());
        } finally {
            client.close();
            server.stop();
        }
    }

    private static ScatterNodeHandler respondingHandler() {
        return frame -> new ScatterFrame(ScatterProtocol.TYPE_RESP, frame.getRequestId(),
                frame.getPath(), "[]".getBytes(StandardCharsets.UTF_8)).encode();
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
