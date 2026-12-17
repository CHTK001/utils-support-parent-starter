package com.chua.s7.support;

import com.chua.datalake.support.model.DataEnvelope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S7 主动采集器门户测试：真实 TCP 上与本模块客户端完成 ISO-on-TCP + S7comm 往返。
 *
 * <p>测试里自带一个**最小 S7 应答器**（连接确认 / Setup 协商 / Read Var 应答），
 * 因此验证的是真实报文编解码与真实 socket 时序，不是 mock 客户端。它只实现测试所需的
 * 三条交互，不能替代真实 PLC：真机兼容性（TSAP 变体、PDU 协商差异、权限）仍属未实测。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class S7ActiveCollectorPortalTest {

    private FakeS7Server server;

    private S7ActiveCollector collector;

    @AfterEach
    void tearDown() {
        if (collector != null) {
            collector.stop();
            collector = null;
        }
        if (server != null) {
            server.close();
            server = null;
        }
    }

    @Test
    void pointsShouldBeReadAndDelivered() throws Exception {
        byte[] db1 = new byte[64];
        db1[0] = 0x00;
        db1[1] = 0x2A;
        db1[2] = 0x00;
        db1[3] = 0x00;
        db1[4] = 0x00;
        db1[5] = 0x2A;
        server = new FakeS7Server(db1);
        server.start();

        List<DataEnvelope> events = Collections.synchronizedList(new ArrayList<>());
        Map<String, Object> point1 = new LinkedHashMap<>();
        point1.put("name", "温度");
        point1.put("db", 1);
        point1.put("address", 0);
        point1.put("length", 2);
        point1.put("type", "word");
        Map<String, Object> point2 = new LinkedHashMap<>();
        point2.put("name", "产量");
        point2.put("db", 1);
        point2.put("address", 2);
        point2.put("length", 4);
        point2.put("type", "dint");
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("host", "127.0.0.1");
        config.put("port", server.port());
        config.put("rack", 0);
        config.put("slot", 1);
        // 只跑首轮：间隔足够长，避免测试期间重复轮询
        config.put("interval", 3_600_000L);
        config.put("source", "s7");
        config.put("points", List.of(point1, point2));

        collector = new S7ActiveCollector();
        collector.configure(config);
        collector.setHandler((pipelineId, envelope) -> events.add(envelope));
        collector.registerMapping("s7", "pipe-s7");
        collector.start(0);

        await(() -> events.size() >= 2, 8_000);
        Map<String, Object> first = events.get(0).getParsed();
        assertEquals("温度", first.get("point"));
        assertEquals("DB", first.get("area"));
        assertEquals(1, first.get("db"));
        assertEquals(0, first.get("address"));
        assertEquals(42, first.get("value"));
        assertEquals("002A", first.get("raw"));
        assertEquals("pipe-s7", events.get(0).getPipelineId());

        Map<String, Object> second = events.get(1).getParsed();
        assertEquals("产量", second.get("point"));
        assertEquals(42, second.get("value"));
        assertEquals("0000002A", second.get("raw"));

        Map<String, Object> status = collector.getStatus();
        assertEquals("S7", status.get("protocol"));
        assertEquals(2, ((Number) status.get("delivered")).intValue());
        assertTrue(((Number) status.get("ticks")).intValue() >= 1, "至少跑过一轮");
        assertTrue(server.handled() >= 1, "真实连接已被应答器处理");

        collector.stop();
        assertFalse(collector.isRunning());
    }

    @Test
    void missingPointsShouldFailFast() {
        S7ActiveCollector empty = new S7ActiveCollector();
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("host", "127.0.0.1");
        empty.configure(config);
        assertThrows(IllegalStateException.class, () -> empty.start(0),
                "没有点位时必须在启动期拒绝，而不是空转");
    }

    private static void await(Check check, long timeoutMillis) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (check.ok()) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("等待超时");
    }

    @FunctionalInterface
    private interface Check {
        boolean ok();
    }

    /**
     * 最小 S7 应答器：只实现 COTP CC、Setup Communication 与 Read Var（DB 区）。
     */
    private static final class FakeS7Server implements AutoCloseable {

        private final byte[] db1;

        private final ServerSocket serverSocket;

        private volatile boolean running = true;

        private volatile int handled;

        FakeS7Server(byte[] db1) throws IOException {
            this.db1 = db1;
            this.serverSocket = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        }

        int port() {
            return serverSocket.getLocalPort();
        }

        int handled() {
            return handled;
        }

        void start() {
            Thread thread = new Thread(this::acceptLoop, "fake-s7-server");
            thread.setDaemon(true);
            thread.start();
        }

        private void acceptLoop() {
            while (running) {
                try (Socket socket = serverSocket.accept()) {
                    socket.setSoTimeout(5_000);
                    handle(socket);
                    handled++;
                } catch (IOException e) {
                    if (!running) {
                        return;
                    }
                }
            }
        }

        private void handle(Socket socket) throws IOException {
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            while (running) {
                byte[] frame;
                try {
                    frame = readFrame(in);
                } catch (IOException e) {
                    return;
                }
                byte[] body = new byte[frame.length - 4];
                System.arraycopy(frame, 4, body, 0, body.length);
                if ((body[1] & 0xFF) == 0xE0) {
                    // COTP CR → CC：仅把 PDU 类型换成 0xD0
                    byte[] cc = frame.clone();
                    cc[5] = (byte) 0xD0;
                    out.write(cc);
                    out.flush();
                    continue;
                }
                if (body.length < 14 || (body[3] & 0xFF) != 0x32) {
                    return;
                }
                int func = body[13] & 0xFF;
                if (func == 0xF0) {
                    writeAck(out, body, new byte[0], 8);
                    continue;
                }
                if (func == 0x04) {
                    int length = ((body[19] & 0xFF) << 8) | (body[20] & 0xFF);
                    int bitAddress = ((body[24] & 0xFF) << 16) | ((body[25] & 0xFF) << 8) | (body[26] & 0xFF);
                    int address = bitAddress / 8;
                    byte[] payload = new byte[length];
                    System.arraycopy(db1, address, payload, 0, Math.min(length, db1.length - address));
                    writeAck(out, body, payload, 2);
                    continue;
                }
                return;
            }
        }

        /**
         * 写 Ack_Data：参数区长度 paramLength（setup=8 / read=2），可选数据项 FF 04 lenBits payload。
         */
        private void writeAck(OutputStream out, byte[] requestBody, byte[] payload, int paramLength) throws IOException {
            int dataLength = payload.length == 0 ? 0 : 4 + payload.length;
            byte[] s7 = new byte[12 + paramLength + dataLength];
            s7[0] = 0x32;
            s7[1] = 0x03;
            s7[2] = 0x00;
            s7[3] = 0x00;
            s7[4] = requestBody[7];
            s7[5] = requestBody[8];
            s7[6] = (byte) ((paramLength >> 8) & 0xFF);
            s7[7] = (byte) (paramLength & 0xFF);
            s7[8] = (byte) ((dataLength >> 8) & 0xFF);
            s7[9] = (byte) (dataLength & 0xFF);
            // 12..13 error class/code = 0（已在 new byte[] 中）
            System.arraycopy(requestBody, 13, s7, 12, paramLength);
            if (payload.length > 0) {
                int offset = 12 + paramLength;
                s7[offset] = (byte) 0xFF;
                s7[offset + 1] = 0x04;
                int bits = payload.length * 8;
                s7[offset + 2] = (byte) ((bits >> 8) & 0xFF);
                s7[offset + 3] = (byte) (bits & 0xFF);
                System.arraycopy(payload, 0, s7, offset + 4, payload.length);
            }
            byte[] cotp = new byte[]{0x02, (byte) 0xF0, (byte) 0x80};
            int total = 4 + cotp.length + s7.length;
            byte[] frame = new byte[total];
            frame[0] = 0x03;
            frame[1] = 0x00;
            frame[2] = (byte) ((total >> 8) & 0xFF);
            frame[3] = (byte) (total & 0xFF);
            System.arraycopy(cotp, 0, frame, 4, cotp.length);
            System.arraycopy(s7, 0, frame, 4 + cotp.length, s7.length);
            out.write(frame);
            out.flush();
        }

        private static byte[] readFrame(InputStream in) throws IOException {
            byte[] header = readExactly(in, 4);
            int length = ((header[2] & 0xFF) << 8) | (header[3] & 0xFF);
            if (length < 7 || length > 8 * 1024 * 1024) {
                throw new IOException("TPKT 长度非法: " + length);
            }
            byte[] body = readExactly(in, length - 4);
            byte[] frame = new byte[length];
            System.arraycopy(header, 0, frame, 0, 4);
            System.arraycopy(body, 0, frame, 4, body.length);
            return frame;
        }

        private static byte[] readExactly(InputStream in, int count) throws IOException {
            byte[] buffer = new byte[count];
            int read = 0;
            while (read < count) {
                int n = in.read(buffer, read, count - read);
                if (n < 0) {
                    throw new IOException("响应不完整");
                }
                read += n;
            }
            return buffer;
        }

        @Override
        public void close() {
            running = false;
            try {
                serverSocket.close();
            } catch (IOException ignored) {
                // 关闭失败无补救动作
            }
        }
    }
}
