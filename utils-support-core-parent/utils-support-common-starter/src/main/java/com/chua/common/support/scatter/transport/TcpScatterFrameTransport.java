package com.chua.common.support.scatter.transport;

import com.chua.common.support.network.tcp.JdkTcpClient;
import com.chua.common.support.spi.annotations.Spi;

/**
 * TCP 帧传输（短连接：4 字节长度头 + ScatterFrame，一请求一响应）。
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("tcp")
public class TcpScatterFrameTransport implements ScatterFrameTransport {

    @Override
    public byte[] exchange(String host, int port, byte[] request, long timeoutMillis) throws Exception {
        try (JdkTcpClient client = new JdkTcpClient(1,
                (int) Math.min(timeoutMillis / 3, 5000),
                (int) Math.min(timeoutMillis - timeoutMillis / 3, 8000))) {
            return client.call(host, port, request);
        }
    }
}
