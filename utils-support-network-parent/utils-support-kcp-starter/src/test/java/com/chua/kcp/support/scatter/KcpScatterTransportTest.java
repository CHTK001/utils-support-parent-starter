package com.chua.kcp.support.scatter;

import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.scatter.builder.KcpScatterBuilder;
import com.chua.common.support.scatter.node.ScatterNodeHandler;
import com.chua.common.support.scatter.protocol.ScatterFrame;
import com.chua.common.support.scatter.protocol.ScatterProtocol;
import org.junit.jupiter.api.Test;

import java.net.DatagramSocket;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * KCP scatter 传输门户测试：只经公共入口（{@link KcpScatterNodeServer} +
 * {@link KcpScatterFrameTransport} + {@link KcpScatterBuilder}）验证真实 KCP 往返。
 *
 * <p>断言落在业务结论：请求帧经 KCP 送达、响应帧按 requestId/payload 原样返回；
 * 构建器拒绝把别家（dns.*）配置写到 KCP 传输上。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class KcpScatterTransportTest {

    @Test
    void frameRoundTripOverKcp() throws Exception {
        int port = freeUdpPort();
        ServerSetting setting = ServerSetting.builder()
                .protocol("kcp")
                .host("127.0.0.1")
                .port(port)
                .build();
        ScatterNodeHandler handler = frame -> new ScatterFrame(ScatterProtocol.TYPE_RESP,
                frame.getRequestId(), frame.getPath(), frame.getPayload()).encode();
        KcpScatterNodeServer server = new KcpScatterNodeServer(setting, handler);
        server.start();
        try {
            ScatterFrame request = new ScatterFrame(ScatterProtocol.TYPE_REQ, 7,
                    "/kcp", "hello-kcp".getBytes(StandardCharsets.UTF_8));
            byte[] response = new KcpScatterFrameTransport()
                    .exchange("127.0.0.1", port, request.encode(), 5_000L);
            ScatterFrame decoded = ScatterFrame.decode(response);
            assertEquals(ScatterProtocol.TYPE_RESP, decoded.getType(), "响应帧类型应为 RESP");
            assertEquals(7, decoded.getRequestId(), "requestId 必须原样回传");
            assertEquals("/kcp", decoded.getPath(), "path 必须原样回传");
            assertEquals("hello-kcp", new String(decoded.getPayload(), StandardCharsets.UTF_8),
                    "payload 必须逐字节一致");
            // 连续短会话复用：每次 exchange 自建并关闭 KCP 会话，服务端跨包缓冲必须按会话清理
            for (int index = 0; index < 3; index++) {
                String body = "repeat-" + index;
                ScatterFrame repeat = new ScatterFrame(ScatterProtocol.TYPE_REQ, 100 + index,
                        "/kcp", body.getBytes(StandardCharsets.UTF_8));
                ScatterFrame repeatResp = ScatterFrame.decode(new KcpScatterFrameTransport()
                        .exchange("127.0.0.1", port, repeat.encode(), 5_000L));
                assertEquals(body, new String(repeatResp.getPayload(), StandardCharsets.UTF_8),
                        "第 " + index + " 次短会话应答不一致");
            }
        } finally {
            server.stop();
        }
    }

    @Test
    void builderRejectsForeignOptionsAndResolvesKcpTransport() {
        assertThrows(IllegalArgumentException.class,
                () -> KcpScatterBuilder.kcp().option("dns.zone", "scatter.local"),
                "KCP 构建器必须拒绝 dns.* 配置项");
        KcpScatterNodeServer server = (KcpScatterNodeServer) KcpScatterBuilder.kcp()
                .port(0)
                .buildNodeServer(frame -> new byte[0]);
        assertNotNull(server, "protocol=kcp 应命中 KcpNodeServerProvider");
    }

    @Test
    void twoNodesConvergeOverKcp() throws Exception {
        int portA = freeUdpPort();
        int portB = freeUdpPort();
        com.chua.common.support.scatter.Scatter a = node(portA, null);
        com.chua.common.support.scatter.Scatter b = node(portB, "127.0.0.1:" + portA);
        try {
            a.start();
            b.start();
            boolean converged = await(() -> members(a) >= 2 && members(b) >= 2, 25_000L);
            assertTrue(converged, "KCP seed 组网应双向收敛；A=" + members(a) + " B=" + members(b));
        } finally {
            a.stop();
            b.stop();
        }
    }

    private static com.chua.common.support.scatter.Scatter node(int port, String seed) {
        KcpScatterBuilder builder = KcpScatterBuilder.kcp()
                .nodeId("kcp-node@" + port)
                .groupId("kcp-group")
                .host("127.0.0.1")
                .port(port)
                .servicePath("/kcp-svc")
                .autoDiscovery(false)
                .persistenceEnabled(false)
                .timeoutMillis(3000L);
        if (seed != null) {
            builder.seeds(seed);
        }
        return builder.build();
    }

    private static int members(com.chua.common.support.scatter.Scatter scatter) {
        var all = scatter.discovery().getServiceAll("/kcp-svc");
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

    private static int freeUdpPort() throws Exception {
        try (DatagramSocket socket = new DatagramSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
