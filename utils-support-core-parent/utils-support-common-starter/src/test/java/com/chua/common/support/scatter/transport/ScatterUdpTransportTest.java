package com.chua.common.support.scatter.transport;

import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * UDP 帧传输门户测试：真实回环 UDP 数据报往返（不依赖广播/多播环境）。
 *
 * <p>UDP 的节点发现走广播/多播，本机环境不保证可达，因此这里只锁定传输层契约：
 * 发一帧、收到同一帧。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ScatterUdpTransportTest {

    @Test
    void udpFrameTransportEchoesDatagram() throws Exception {
        byte[] payload = "hello-udp-frame".getBytes(StandardCharsets.UTF_8);
        try (DatagramSocket echo = new DatagramSocket(0)) {
            int port = echo.getLocalPort();
            Thread server = new Thread(() -> {
                try {
                    byte[] buffer = new byte[65535];
                    DatagramPacket request = new DatagramPacket(buffer, buffer.length);
                    echo.receive(request);
                    echo.send(new DatagramPacket(request.getData(), request.getLength(),
                            request.getSocketAddress()));
                } catch (Exception ignored) {
                    // 测试线程：异常由主线程超时体现
                }
            }, "udp-scatter-echo");
            server.setDaemon(true);
            server.start();

            byte[] response = new UdpScatterFrameTransport()
                    .exchange("127.0.0.1", port, payload, 3_000L);
            assertEquals("hello-udp-frame", new String(response, StandardCharsets.UTF_8),
                    "UDP 传输必须原样回传数据报");
        }
    }
}
