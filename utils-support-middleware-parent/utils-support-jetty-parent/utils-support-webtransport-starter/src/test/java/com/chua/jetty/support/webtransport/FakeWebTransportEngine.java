package com.chua.jetty.support.webtransport;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * 测试用 HTTP/3 引擎替身：只实现「引擎侧」的桥行协议与 READY 握手。
 *
 * <p>它不是产品实现，仅用于在没有真实 QUIC/HTTP/3 引擎的环境里验证
 * {@link WebTransportSidecar} 的进程监管与 {@link WebTransportBridge} 的行协议。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class FakeWebTransportEngine {

    /**
     * 私有构造，禁止实例化
     */
    private FakeWebTransportEngine() {
    }

    /**
     * 进程入口。
     *
     * @param args 未使用
     * @throws Exception 连接/读写失败
     */
    public static void main(String[] args) throws Exception {
        String bridgePort = System.getenv("WT_BRIDGE_PORT");
        String listenPort = System.getenv("WT_LISTEN_PORT");
        if (bridgePort == null || listenPort == null) {
            System.err.println("missing WT_BRIDGE_PORT / WT_LISTEN_PORT");
            System.exit(2);
            return;
        }
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), Integer.parseInt(bridgePort))) {
            OutputStream out = socket.getOutputStream();
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            System.out.println("READY " + listenPort);
            System.out.flush();
            write(out, "OPEN s1 " + encode("203.0.113.9:4444") + " " + encode("https://example.test"));
            write(out, "MSG s1 " + encode("hello-engine"));
            String line;
            while ((line = in.readLine()) != null) {
                if (line.startsWith("SEND s1 ")) {
                    write(out, "MSG s1 " + line.substring("SEND s1 ".length()));
                } else if (line.startsWith("CLOSE s1 ")) {
                    write(out, "CLOSE s1 1000 " + encode("engine-closed"));
                }
            }
        }
    }

    /**
     * 写一行并刷新。
     *
     * @param out  输出流
     * @param line 行内容
     * @throws Exception 写失败
     */
    private static void write(OutputStream out, String line) throws Exception {
        out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    /**
     * Base64 编码字段。
     *
     * @param value 原始值
     * @return 编码结果
     */
    private static String encode(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
}
