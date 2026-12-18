package com.chua.kcp.support.scatter;

import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.scatter.node.ScatterNodeHandler;
import com.chua.common.support.scatter.protocol.ScatterFrame;
import com.chua.common.support.scatter.protocol.ScatterProtocol;
import org.junit.jupiter.api.Test;

import java.net.DatagramSocket;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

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

    private static int freeUdpPort() throws Exception {
        try (DatagramSocket socket = new DatagramSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
