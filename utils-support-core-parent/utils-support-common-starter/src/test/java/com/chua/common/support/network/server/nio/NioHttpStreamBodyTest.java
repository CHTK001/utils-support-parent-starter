package com.chua.common.support.network.server.nio;

import com.chua.common.support.network.http.HttpMethod;
import com.chua.common.support.network.server.ServerSetting;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link NioHttpServer} 流式请求体门户测试。
 *
 * <p>门户入口 = {@link NioHttpServer#registerMapping(String, HttpMethod, Object)} +
 * {@link ServerSetting#setStreamBody(boolean)}；客户端全部走本地回环真实 socket，
 * 不 mock 产品逻辑。</p>
 *
 * <p>断言落在四个业务结论上：① 流式模式边收边处理的字节数与摘要一致，且体读完后
 * 同一连接可继续复用；② handler 只读一部分就返回时，响应必须声明
 * {@code Connection: close} 并真的关闭连接；③ 流式模式下 {@code getBody()} 必须拒绝；
 * ④ 未达阈值时走原路径（非流式），{@code getBody()} 正常返回且 {@code isBodyStreamed()}
 * 为 false。</p>
 */
class NioHttpStreamBodyTest {

    private static final int KIB = 1024;

    @Test
    void streamedBodyIsReadIncrementallyAndKeepsConnectionReusable() throws Exception {
        AtomicLong serverBytes = new AtomicLong(-1);
        AtomicReference<String> serverDigest = new AtomicReference<>();
        AtomicReference<byte[]> firstRead = new AtomicReference<>();
        AtomicReference<Boolean> streamedFlag = new AtomicReference<>();

        ServerSetting setting = newSetting(true);
        NioHttpServer server = new NioHttpServer(setting);
        server.registerMapping("/upload", HttpMethod.POST, (req, resp) -> {
            try {
                streamedFlag.set(req.isBodyStreamed());
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                long total = 0;
                try (InputStream in = req.getBodyStream()) {
                    byte[] buf = new byte[8 * KIB];
                    int n;
                    boolean first = true;
                    while ((n = in.read(buf)) >= 0) {
                        if (first) {
                            firstRead.set(java.util.Arrays.copyOf(buf, n));
                            first = false;
                        }
                        md.update(buf, 0, n);
                        total += n;
                    }
                }
                serverBytes.set(total);
                serverDigest.set(hex(md.digest()));
                resp.end(("read=" + total).getBytes(StandardCharsets.US_ASCII));
            } catch (Exception e) {
                resp.sendError(500, "handler: " + e.getClass().getSimpleName());
            }
        });
        server.registerMapping("/ping", HttpMethod.GET, (req, resp) -> resp.end("pong".getBytes()));
        server.start();
        try (Socket socket = connect(setting.getPort())) {
            int bodyLen = 256 * KIB;
            String[] sent = sendUpload(socket, "/upload", bodyLen, "keep-alive");
            String first = readResponse(socket);
            assertEquals(bodyLen, Long.parseLong(sent[0]), "客户端应发完全部字节");
            assertEquals(bodyLen, serverBytes.get(), "服务端流式读到完整字节数");
            assertEquals(sent[1], serverDigest.get(), "两端摘要一致");
            assertTrue(first.startsWith("HTTP/1.1 200"), "首个响应应为 200");
            assertTrue(first.contains("read=" + bodyLen), "响应应回显读取字节数");
            assertTrue(first.toLowerCase(Locale.ROOT).contains("connection: keep-alive"),
                    "体已读完必须保持连接可复用");
            Boolean streamed = streamedFlag.get();
            assertTrue(Boolean.TRUE.equals(streamed), "超过阈值的请求体应走流式");
            byte[] head = firstRead.get();
            assertNotNull(head, "流应至少读到一段");
            assertTrue(head.length <= 8 * KIB, "单次读取不应超过调用方缓冲");

            // 同一连接继续复用：读完体之后不得被当成下一条请求
            String second = requestThenRead(socket, "GET /ping");
            assertTrue(second.startsWith("HTTP/1.1 200"), "同连接第二个请求应为 200");
            assertTrue(second.endsWith("pong"), "同连接第二个请求应拿到 pong");
        } finally {
            server.stop();
        }
    }

    @Test
    void unconsumedStreamedBodyClosesConnection() throws Exception {
        AtomicReference<Long> readBytes = new AtomicReference<>(-1L);
        ServerSetting setting = newSetting(true);
        NioHttpServer server = new NioHttpServer(setting);
        server.registerMapping("/half", HttpMethod.POST, (req, resp) -> {
            try (InputStream in = req.getBodyStream()) {
                byte[] buf = new byte[8 * KIB];
                int n = in.read(buf);
                readBytes.set((long) Math.max(n, 0));
                resp.end("half".getBytes(StandardCharsets.US_ASCII));
            }
        });
        server.start();
        try (Socket socket = connect(setting.getPort())) {
            boolean closedWhileUploading = false;
            try {
                sendUpload(socket, "/half", 512 * KIB, "keep-alive");
            } catch (IOException e) {
                // 服务端读满一段就回响应并关闭连接，客户端可能还在写体：Broken pipe / Connection reset
                // 正是「体未读完即关闭」的预期表现，不是缺陷。状态行与响应头已先写出，仍可读出断言。
                closedWhileUploading = true;
            }
            String resp;
            try {
                resp = readResponse(socket);
            } catch (IOException e) {
                // Windows 在服务端关闭仍有未读请求体的连接时可能直接返回
                // WSAECONNABORTED/connection reset，响应字节不会交给客户端。
                // 只要上传期间已被关闭且 handler 已消费首段，连接关闭结论已经成立。
                assertTrue(closedWhileUploading, "连接读取异常时必须已在上传阶段收到关闭信号");
                assertTrue(readBytes.get() > 0, "连接读取异常时 handler 必须至少消费一段请求体");
                return;
            }
            assertTrue(closedWhileUploading || readBytes.get() > 0,
                    "上传要么完整发完，要么在写入期间被对端关闭，两者都证明连接被关闭");
            assertTrue(resp.startsWith("HTTP/1.1 200"), "handler 正常返回 200");
            assertTrue(resp.toLowerCase(Locale.ROOT).contains("connection: close"),
                    "体未读完时响应必须声明 Connection: close");
            assertTrue(readBytes.get() > 0, "handler 至少读到一段");
            assertTrue(readBytes.get() <= 8 * KIB, "handler 只读了第一段");
            assertEquals(-1, drainToEof(socket), "连接必须被关闭（读到 EOF）");
        } finally {
            server.stop();
        }
    }

    @Test
    void getBodyIsRejectedWhenBodyIsStreamed() throws Exception {
        AtomicReference<String> outcome = new AtomicReference<>("none");
        ServerSetting setting = newSetting(true);
        NioHttpServer server = new NioHttpServer(setting);
        server.registerMapping("/reject", HttpMethod.POST, (req, resp) -> {
            try {
                req.getBody();
                outcome.set("returned");
            } catch (IllegalStateException expected) {
                outcome.set("rejected");
            }
            try (InputStream in = req.getBodyStream()) {
                while (in.read() >= 0) {
                    // 丢弃剩余体，保证连接可正常收尾
                }
            } catch (IOException ignored) {
                // 连接已关时忽略
            }
            resp.end("done".getBytes(StandardCharsets.US_ASCII));
        });
        server.start();
        try (Socket socket = connect(setting.getPort())) {
            sendUpload(socket, "/reject", 128 * KIB, "close");
            String resp = readResponse(socket);
            assertEquals("rejected", outcome.get(), "流式模式下 getBody() 必须抛 IllegalStateException");
            assertTrue(resp.startsWith("HTTP/1.1 200"), "拒绝物化不应影响响应");
        } finally {
            server.stop();
        }
    }

    @Test
    void peerResetFailsBodyStreamInsteadOfHanging() throws Exception {
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch finished = new java.util.concurrent.CountDownLatch(1);
        AtomicReference<Throwable> streamError = new AtomicReference<>();

        ServerSetting setting = newSetting(true);
        NioHttpServer server = new NioHttpServer(setting);
        server.registerMapping("/rst", HttpMethod.POST, (req, resp) -> {
            started.countDown();
            try (InputStream in = req.getBodyStream()) {
                byte[] buf = new byte[8 * KIB];
                while (in.read(buf) >= 0) {
                    // 一直读到对端 RST：必须抛 IOException 而不是永久阻塞
                }
                resp.end("completed".getBytes(StandardCharsets.US_ASCII));
            } catch (IOException e) {
                streamError.set(e);
            } finally {
                finished.countDown();
            }
        });
        server.start();
        try {
            Socket socket = connect(setting.getPort());
            try {
                sendUploadHead(socket, "/rst", 1024 * KIB, "close");
                // 先确认 handler 真的开始读了，否则 RST 可能早于请求解析到达，
                // 那时没有 handler 可通知（属正常时序，不是缺陷）
                assertTrue(started.await(10, java.util.concurrent.TimeUnit.SECONDS),
                        "头解析完成即应派发 handler");
                sendBody(socket, 128 * KIB);
                Thread.sleep(200);
                socket.setSoLinger(true, 0); // 立刻 RST，不进入 TIME_WAIT 正常关闭
            } finally {
                socket.close();
            }
            assertTrue(finished.await(15, java.util.concurrent.TimeUnit.SECONDS),
                    "对端 RST 后 handler 必须结束（永久 park 即阻塞泄漏）");
            assertTrue(streamError.get() instanceof IOException,
                    "流式读必须抛 IOException，实际=" + streamError.get());
        } finally {
            server.stop();
        }
    }

    @Test
    void smallBodyStaysBufferedAndReadable() throws Exception {        AtomicReference<String> outcome = new AtomicReference<>("none");
        AtomicReference<Integer> length = new AtomicReference<>(-1);
        ServerSetting setting = newSetting(true);
        NioHttpServer server = new NioHttpServer(setting);
        server.registerMapping("/small", HttpMethod.POST, (req, resp) -> {
            outcome.set(String.valueOf(req.isBodyStreamed()));
            length.set(req.getBody().length);
            resp.end(("len=" + length.get()).getBytes(StandardCharsets.US_ASCII));
        });
        server.start();
        try (Socket socket = connect(setting.getPort())) {
            sendUpload(socket, "/small", 4 * KIB, "close");
            String resp = readResponse(socket);
            assertEquals("false", outcome.get(), "低于阈值的体不应走流式");
            assertEquals(4 * KIB, length.get(), "getBody() 应返回完整体");
            assertTrue(resp.startsWith("HTTP/1.1 200"));
            assertFalse(resp.contains("Connection: close\n"), "小体正常响应");
        } finally {
            server.stop();
        }
    }

    private static ServerSetting newSetting(boolean streamBody) {
        ServerSetting setting = ServerSetting.defaults();
        setting.setAuto(false);
        setting.setHost("127.0.0.1");
        setting.setPort(0);
        setting.setStreamBody(streamBody);
        setting.setStreamBodyThreshold(64L * KIB);
        setting.setMaxRequestSize(16L * KIB * KIB);
        return setting;
    }

    private static Socket connect(int port) throws IOException {
        Socket socket = new Socket();
        socket.setTcpNoDelay(true);
        socket.connect(new InetSocketAddress("127.0.0.1", port), 5000);
        socket.setSoTimeout(30000);
        return socket;
    }

    /** 只发请求头（用于「先确认 handler 启动再发体」的场景）。 */
    private static void sendUploadHead(Socket socket, String path, int bytes, String connection) throws IOException {
        String head = "POST " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                + "Content-Type: application/octet-stream\r\n"
                + "Content-Length: " + bytes + "\r\nConnection: " + connection + "\r\n\r\n";
        socket.getOutputStream().write(head.getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().flush();
    }

    /** 只发请求体（配合 {@link #sendUploadHead}）。 */
    private static void sendBody(Socket socket, int bytes) throws IOException {
        OutputStream out = socket.getOutputStream();
        byte[] buf = new byte[16 * KIB];
        long seq = 0;
        int remaining = bytes;
        while (remaining > 0) {
            int n = Math.min(buf.length, remaining);
            for (int i = 0; i < n; i++) {
                buf[i] = (byte) ((seq + i) * 31 + 7);
            }
            out.write(buf, 0, n);
            seq += n;
            remaining -= n;
        }
        out.flush();
    }

    /** 发一条 POST，返回 {字节数, 摘要}。 */
    private static String[] sendUpload(Socket socket, String path, int bytes, String connection) throws Exception {
        String head = "POST " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                + "Content-Type: application/octet-stream\r\n"
                + "Content-Length: " + bytes + "\r\nConnection: " + connection + "\r\n\r\n";
        OutputStream out = socket.getOutputStream();
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[16 * KIB];
        long seq = 0;
        int remaining = bytes;
        while (remaining > 0) {
            int n = Math.min(buf.length, remaining);
            for (int i = 0; i < n; i++) {
                buf[i] = (byte) ((seq + i) * 31 + 7);
            }
            out.write(buf, 0, n);
            md.update(buf, 0, n);
            seq += n;
            remaining -= n;
        }
        out.flush();
        return new String[]{String.valueOf(bytes), hex(md.digest())};
    }

    private static String requestThenRead(Socket socket, String requestLine) throws IOException {
        String head = requestLine + " HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: keep-alive\r\n\r\n";
        socket.getOutputStream().write(head.getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().flush();
        return readResponse(socket);
    }

    /** 读一条响应（头 + 定长体）。 */
    private static String readResponse(Socket socket) throws IOException {
        InputStream in = socket.getInputStream();
        StringBuilder head = new StringBuilder();
        int state = 0;
        while (state < 4) {
            int b = in.read();
            if (b < 0) {
                return "";
            }
            head.append((char) b);
            state = switch (state) {
                case 0 -> b == '\r' ? 1 : 0;
                case 1 -> b == '\n' ? 2 : 0;
                case 2 -> b == '\r' ? 3 : 0;
                default -> b == '\n' ? 4 : 0;
            };
        }
        String headText = head.toString();
        int len = 0;
        for (String line : headText.split("\r\n")) {
            if (line.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                len = Integer.parseInt(line.substring(15).trim());
            }
        }
        byte[] body = new byte[Math.max(len, 0)];
        int read = 0;
        while (read < len) {
            int n = in.read(body, read, len - read);
            if (n < 0) {
                break;
            }
            read += n;
        }
        return headText + new String(body, 0, read, StandardCharsets.UTF_8);
    }

    /** 读到 EOF 返回 -1，超时/异常返回 -2。 */
    private static int drainToEof(Socket socket) {
        try {
            socket.setSoTimeout(5000);
            return socket.getInputStream().read();
        } catch (IOException e) {
            return -2;
        }
    }

    private static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
