package com.chua.common.support.scatter.transport;

import com.chua.common.support.spi.annotations.Spi;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.util.Arrays;

/**
 * UDP 帧传输（单数据报：请求即响应，一请求一响应）。
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("udp")
public class UdpScatterFrameTransport implements ScatterFrameTransport {

    @Override
    public byte[] exchange(String host, int port, byte[] request, long timeoutMillis) throws Exception {
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout((int) Math.min(timeoutMillis, Integer.MAX_VALUE));
            socket.send(new DatagramPacket(request, request.length,
                    new InetSocketAddress(host, port)));
            byte[] buffer = new byte[65536];
            DatagramPacket response = new DatagramPacket(buffer, buffer.length);
            socket.receive(response);
            return Arrays.copyOf(response.getData(), response.getLength());
        }
    }
}
