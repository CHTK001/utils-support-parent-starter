package com.chua.rfid.support.collector;

import com.chua.datalake.support.model.DataEnvelope;
import com.chua.rfid.support.RfidReader;
import com.chua.rfid.support.RfidSetting;
import com.chua.rfid.support.model.RfidTag;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * {@link RfidActiveCollector} 门户测试。
 *
 * <p>真实回环：起一个假 TCP 读写器（按行协议回盘存行），
 * 采集器经 {@link RfidReader} 门面 TCP 通道盘存并投递到 handler，
 * 断言业务行内容（epc/rssi/天线），不 mock 门面与编解码。</p>
 *
 * @author CH
 */
class RfidActiveCollectorPortalTest {

    /**
     * TCP 盘存投递：两条标签各产出一行，字段与读写器回包一致。
     */
    @Test
    void inventoriesOverTcpAndDeliversRows() throws Exception {
        try (FakeReaderServer server = new FakeReaderServer()) {
            List<DataEnvelope> delivered = new CopyOnWriteArrayList<>();
            RfidActiveCollector collector = new RfidActiveCollector();
            try {
                collector.configure(Map.of(
                        "transport", "tcp",
                        "host", "127.0.0.1",
                        "port", server.port(),
                        "band", "UHF_EPC_GEN2",
                        "includeTid", true,
                        "interval", 200));
                collector.registerMapping("rfid-src", "p-rfid");
                collector.setHandler((pipelineId, envelope) -> delivered.add(envelope));
                collector.start(0);
                awaitDelivered(delivered, 2, 15_000);
            } finally {
                collector.stop();
            }
            assertEquals(2, delivered.size(), "两条标签应各投递一行，实际: " + delivered.size());
            DataEnvelope first = delivered.get(0);
            assertEquals("E28011052000600E12345678", first.getParsed().get("_rfid_epc"));
            assertEquals(-52, first.getParsed().get("rssi_dbm"));
            assertEquals(1, first.getParsed().get("antId"));
            assertEquals("E20034120000000000001111", delivered.get(1).getParsed().get("_rfid_epc"));
            Map<String, Object> status = collector.getStatus();
            assertEquals(2L, ((Number) status.get("delivered")).longValue());
        }
    }

    /**
     * 门面直连：盘存与读用户区各走通一轮。
     */
    @Test
    void facadeInventoryAndReadOverTcp() throws Exception {
        try (FakeReaderServer server = new FakeReaderServer()) {
            RfidSetting setting = RfidSetting.of("127.0.0.1", server.port())
                    .setBandName("UHF_EPC_GEN2");
            try (RfidReader reader = RfidReader.create(setting)) {
                reader.connect();
                List<RfidTag> tags = reader.inventory(
                        com.chua.rfid.support.model.RfidReadRequest.inventoryOnly(null, true));
                assertEquals(2, tags.size());
                assertEquals(-52, tags.get(0).rssiDbm().intValue());
                assertEquals("E28011052000600E12345678", tags.get(0).epc());

                com.chua.rfid.support.model.RfidReadRequest read = new com.chua.rfid.support.model.RfidReadRequest(
                        com.chua.rfid.support.RfidBand.UHF_EPC_GEN2,
                        "E28011052000600E12345678", 1, true, 3, 0, 4, null);
                RfidTag one = reader.readTag(read);
                assertEquals("0011223344556677", one.userData());
            }
        }
    }

    /**
     * 串口缺 portName：启动应明确失败，不静默空跑。
     */
    @Test
    void serialWithoutPortNameFailsFast() {
        RfidActiveCollector collector = new RfidActiveCollector();
        collector.configure(Map.of("transport", "serial", "band", "UHF_EPC_GEN2"));
        try {
            collector.start(0);
            fail("串口缺 portName 时启动必须失败");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("portName"), expected.getMessage());
        }
    }

    private static void awaitDelivered(List<DataEnvelope> delivered, int expected, long timeoutMillis)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (delivered.size() >= expected) {
                return;
            }
            Thread.sleep(100);
        }
    }

    /**
     * 假 TCP 读写器：按行协议回应盘存/读命令。
     */
    private static final class FakeReaderServer implements AutoCloseable {

        private final ServerSocket serverSocket;

        private final Thread thread;

        private volatile boolean running = true;

        private FakeReaderServer() throws Exception {
            serverSocket = new ServerSocket(0);
            thread = new Thread(this::serve, "rfid-fake-reader");
            thread.setDaemon(true);
            thread.start();
        }

        private int port() {
            return serverSocket.getLocalPort();
        }

        private void serve() {
            try (Socket socket = serverSocket.accept()) {
                BufferedReader in = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                OutputStream out = socket.getOutputStream();
                String line;
                while (running && (line = in.readLine()) != null) {
                    String response = respond(line.trim());
                    out.write(response.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
            } catch (Exception ignored) {
                // 测试收尾关闭时静默退出
            }
        }

        private String respond(String line) {
            if (line.startsWith("INV")) {
                return "OK,epc=E28011052000600E12345678,tid=E28011052000600000000001,rssi=-52,phase=1.2,ant=1,count=3,freq=920625\n"
                        + "OK,epc=E20034120000000000001111,rssi=-61,ant=2,count=1,freq=920625\n"
                        + "END\n";
            }
            if (line.startsWith("READ")) {
                return "OK,epc=E28011052000600E12345678,tid=E28011052000600000000001,rssi=-52,ant=1,count=1,user=0011223344556677\n"
                        + "END\n";
            }
            if (line.startsWith("WR") || line.startsWith("LOCK")) {
                return "OK\nEND\n";
            }
            return "ERR,1,unknown command\nEND\n";
        }

        @Override
        public void close() throws Exception {
            running = false;
            serverSocket.close();
            thread.join(2_000);
        }
    }
}
