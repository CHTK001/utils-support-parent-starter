package com.chua.bacnet.support;

import com.chua.datalake.support.model.DataEnvelope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketException;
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
 * BACnet/IP 主动采集器门户测试：真实 UDP 与自建最小 BACnet 设备应答器。
 *
 * <p>应答器只实现 Who-Is→I-Am 与 ReadProperty→ComplexACK 两条交互（analogInput 1 的
 * presentValue 为 42.5）。它验证的是真实报文编解码与 UDP 时序，<b>不能替代真实 BACnet 设备</b>：
 * 设备侧分段/分块传输、COV 订阅、路由与专有属性仍属未实测。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class BacnetActiveCollectorPortalTest {

    private FakeBacnetDevice device;

    private BacnetActiveCollector collector;

    @AfterEach
    void tearDown() {
        if (collector != null) {
            collector.stop();
            collector = null;
        }
        if (device != null) {
            device.close();
            device = null;
        }
    }

    @Test
    void pointsShouldBeReadOverUdp() throws Exception {
        device = new FakeBacnetDevice();
        device.start();
        List<DataEnvelope> events = Collections.synchronizedList(new ArrayList<>());
        Map<String, Object> point = new LinkedHashMap<>();
        point.put("name", "供温");
        point.put("objectType", "analogInput");
        point.put("instance", 1);
        point.put("property", "presentValue");
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("host", "127.0.0.1");
        config.put("port", device.port());
        config.put("timeout", 1_500);
        // 只跑首轮，避免测试期间重复轮询
        config.put("interval", 3_600_000L);
        config.put("source", "bacnet");
        config.put("points", List.of(point));

        collector = new BacnetActiveCollector();
        collector.configure(config);
        collector.setHandler((pipelineId, envelope) -> events.add(envelope));
        collector.registerMapping("bacnet", "pipe-bacnet");
        collector.start(0);

        await(() -> events.size() >= 1, 8_000);
        Map<String, Object> row = events.get(0).getParsed();
        assertEquals("供温", row.get("point"));
        assertEquals("analogInput", row.get("objectType"));
        assertEquals(1, row.get("instance"));
        assertEquals("presentValue", row.get("property"));
        assertEquals(42.5f, row.get("value"), "presentValue 应解码为实数 42.5");
        assertEquals("pipe-bacnet", events.get(0).getPipelineId());

        Map<String, Object> status = collector.getStatus();
        assertEquals("BACNET", status.get("protocol"));
        assertEquals(1, ((Number) status.get("delivered")).intValue());
        assertTrue(device.handled() >= 1, "UDP 应答器应处理过请求");
        collector.stop();
        assertFalse(collector.isRunning());
    }

    @Test
    void whoIsShouldDiscoverDevice() throws Exception {
        device = new FakeBacnetDevice();
        device.start();
        try (BacnetClient client = new BacnetClient(BacnetSetting.of("127.0.0.1")
                .setPort(device.port()).setTimeout(800))) {
            List<Integer> devices = client.whoIs();
            assertTrue(devices.contains(1), "Who-Is 应收到设备实例号 1，实际: " + devices);
        }
    }

    @Test
    void missingPointsShouldFailFast() {
        BacnetActiveCollector empty = new BacnetActiveCollector();
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("host", "127.0.0.1");
        empty.configure(config);
        assertThrows(IllegalStateException.class, () -> empty.start(0), "没有点位时必须在启动期拒绝");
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
     * 最小 BACnet/IP 设备：Who-Is → I-Am；ReadProperty(analogInput 1, presentValue) → 42.5。
     */
    private static final class FakeBacnetDevice implements AutoCloseable {

        private final DatagramSocket socket;

        private volatile boolean running = true;

        private volatile int handled;

        FakeBacnetDevice() throws IOException {
            this.socket = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
            this.socket.setSoTimeout(200);
        }

        int port() {
            return socket.getLocalPort();
        }

        int handled() {
            return handled;
        }

        void start() {
            Thread thread = new Thread(this::loop, "fake-bacnet-device");
            thread.setDaemon(true);
            thread.start();
        }

        private void loop() {
            byte[] buffer = new byte[1500];
            while (running) {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(packet);
                } catch (SocketException e) {
                    return;
                } catch (IOException e) {
                    continue;
                }
                byte[] request = new byte[packet.getLength()];
                System.arraycopy(buffer, 0, request, 0, request.length);
                byte[] response = respond(request);
                if (response != null) {
                    try {
                        socket.send(new DatagramPacket(response, response.length,
                                packet.getAddress(), packet.getPort()));
                        handled++;
                    } catch (IOException ignored) {
                        // 单次发送失败继续服务
                    }
                }
            }
        }

        private byte[] respond(byte[] request) {
            int apdu = apduOffset(request);
            if (apdu < 0 || request.length < apdu + 2) {
                return null;
            }
            int pduType = request[apdu] & 0xFF;
            if (pduType == 0x10 && (request[apdu + 1] & 0xFF) == 0x08) {
                return iAm();
            }
            if (pduType == 0x00 && request.length > apdu + 9 && (request[apdu + 3] & 0xFF) == 0x0C) {
                int invoke = request[apdu + 2] & 0xFF;
                long objectId = ((long) (request[apdu + 5] & 0xFF) << 24)
                        | ((request[apdu + 6] & 0xFF) << 16)
                        | ((request[apdu + 7] & 0xFF) << 8)
                        | (request[apdu + 8] & 0xFF);
                int propertyId = request[apdu + 10] & 0xFF;
                return complexAck(invoke, objectId, propertyId);
            }
            return null;
        }

        private byte[] iAm() {
            byte[] apdu = new byte[11];
            apdu[0] = 0x10;
            apdu[1] = 0x00;
            long objectId = ((long) BacnetClient.OBJECT_DEVICE << 22) | 1L;
            apdu[2] = (byte) ((objectId >> 24) & 0xFF);
            apdu[3] = (byte) ((objectId >> 16) & 0xFF);
            apdu[4] = (byte) ((objectId >> 8) & 0xFF);
            apdu[5] = (byte) (objectId & 0xFF);
            apdu[6] = 0x05;
            apdu[7] = 0x00;
            apdu[8] = 0x00;
            apdu[9] = 0x00;
            apdu[10] = 0x00;
            return frame(apdu);
        }

        private byte[] complexAck(int invoke, long objectId, int propertyId) {
            if (propertyId == BacnetClient.PROP_OBJECT_NAME) {
                // 字符串应用标签：type 7、长度 4（字符集 + 3 字符 "AI1"），字符集 0 = UTF-8
                byte[] withName = new byte[17];
                withName[0] = 0x30;
                withName[1] = (byte) invoke;
                withName[2] = 0x0C;
                withName[3] = 0x0C;
                withName[4] = (byte) ((objectId >> 24) & 0xFF);
                withName[5] = (byte) ((objectId >> 16) & 0xFF);
                withName[6] = (byte) ((objectId >> 8) & 0xFF);
                withName[7] = (byte) (objectId & 0xFF);
                withName[8] = 0x19;
                withName[9] = (byte) propertyId;
                withName[10] = 0x3E;
                withName[11] = 0x74;
                withName[12] = 0x00;
                withName[13] = 0x41;
                withName[14] = 0x49;
                withName[15] = 0x31;
                withName[16] = 0x3F;
                return frame(withName);
            }
            float value = 42.5f;
            int bits = Float.floatToIntBits(value);
            byte[] apdu = new byte[17];
            apdu[0] = 0x30;
            apdu[1] = (byte) invoke;
            apdu[2] = 0x0C;
            apdu[3] = 0x0C;
            apdu[4] = (byte) ((objectId >> 24) & 0xFF);
            apdu[5] = (byte) ((objectId >> 16) & 0xFF);
            apdu[6] = (byte) ((objectId >> 8) & 0xFF);
            apdu[7] = (byte) (objectId & 0xFF);
            apdu[8] = 0x19;
            apdu[9] = (byte) propertyId;
            apdu[10] = 0x3E;
            // 实数应用标签：type 4、长度 4
            apdu[11] = 0x44;
            apdu[12] = (byte) ((bits >> 24) & 0xFF);
            apdu[13] = (byte) ((bits >> 16) & 0xFF);
            apdu[14] = (byte) ((bits >> 8) & 0xFF);
            apdu[15] = (byte) (bits & 0xFF);
            apdu[16] = 0x3F;
            return frame(apdu);
        }

        private static byte[] frame(byte[] apdu) {
            int total = 4 + 2 + apdu.length;
            byte[] frame = new byte[total];
            frame[0] = (byte) 0x81;
            frame[1] = 0x0A;
            frame[2] = (byte) ((total >> 8) & 0xFF);
            frame[3] = (byte) (total & 0xFF);
            frame[4] = 0x01;
            frame[5] = 0x00;
            System.arraycopy(apdu, 0, frame, 6, apdu.length);
            return frame;
        }

        private static int apduOffset(byte[] packet) {
            if (packet.length < 6 || (packet[0] & 0xFF) != 0x81) {
                return -1;
            }
            return 6;
        }

        @Override
        public void close() {
            running = false;
            socket.close();
        }
    }
}
