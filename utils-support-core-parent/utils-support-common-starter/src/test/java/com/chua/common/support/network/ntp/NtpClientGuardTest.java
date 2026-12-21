package com.chua.common.support.network.ntp;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * NtpClient 偏移阈值守卫门户测试。
 *
 * <p>被测门户 = {@link NtpClient}（同步入口 {@link #sync(String, int)} 及其等价物）。
 * 时间源用本机真实 UDP 回环上的替身 NTP 服务（可控时钟偏移），
 * 不依赖外网、不 mock 产品逻辑——替身只替换「外部不可控的服务器时间」这一外部依赖。</p>
 */
class NtpClientGuardTest {

    /** 可拒绝的绝对偏移上限；回环网络抖动远小于该值 */
    private static final long OFFSET_TOLERANCE_MS = 200L;

    /**
     * 本机回环上的替身 NTP 服务：把响应时间戳统一置于 {@code 客户端当前时刻 + deltaMillis}，
     * 使客户端按 RFC 2030 算出的偏移≈delta。delta 为正 = 服务端时钟领先（本机落后）。
     */
    static final class FakeNtpServer implements AutoCloseable {

        final DatagramSocket socket;
        final Thread thread;
        final long deltaMillis;
        volatile boolean running = true;

        FakeNtpServer(long deltaMillis) throws IOException {
            this.deltaMillis = deltaMillis;
            this.socket = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0));
            this.thread = new Thread(this::loop, "ntp-fake-server");
            this.thread.setDaemon(true);
            this.thread.start();
        }

        int port() {
            return socket.getLocalPort();
        }

        void loop() {
            byte[] buf = new byte[NtpMessage.LENGTH];
            while (running) {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(pkt);
                } catch (SocketException e) {
                    break;
                } catch (Exception e) {
                    continue;
                }
                try {
                    NtpMessage req = NtpMessage.decode(pkt.getData());
                    long serverNow = System.currentTimeMillis() + deltaMillis;
                    NtpMessage resp = new NtpMessage();
                    resp.setLeapIndicator(0);
                    resp.setVersion(4);
                    resp.setMode(NtpMessage.MODE_SERVER);
                    resp.setStratum(1);
                    resp.setPoll(4);
                    resp.setPrecision(-20);
                    resp.setRootDelay(0L);
                    resp.setRootDispersion(0L);
                    resp.setReferenceId(0x4C4F434CL); // "LOCL"
                    resp.setReferenceTimestamp(NtpMessage.toNtpTimestamp(serverNow));
                    resp.setOriginateTimestamp(req.getTransmitTimestamp());
                    resp.setReceiveTimestamp(NtpMessage.toNtpTimestamp(serverNow));
                    resp.setTransmitTimestamp(NtpMessage.toNtpTimestamp(serverNow));
                    byte[] data = resp.encode();
                    socket.send(new DatagramPacket(data, data.length, pkt.getSocketAddress()));
                } catch (Exception ignored) {
                    // 单包处理失败不影响后续请求
                }
            }
        }

        @Override
        public void close() {
            running = false;
            socket.close();
            thread.interrupt();
        }
    }

    private FakeNtpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.close();
        }
    }

    private FakeNtpServer startServer(long deltaMillis) throws IOException {
        server = new FakeNtpServer(deltaMillis);
        return server;
    }

    private static long near(long offset, long expected) {
        return Math.abs(offset - expected);
    }

    @Test
    void defaultConfigCarriesExpectedThreshold() {
        NtpConfig config = NtpConfig.builder().build();
        assertEquals(1_000L, config.getMaxOffsetMillis(), "默认偏移阈值应显式断言（防静默改回）");
        assertTrue(config.isOffsetAcceptable(500L));
        assertFalse(config.isOffsetAcceptable(1_001L));
        assertTrue(config.isOffsetAcceptable(1_000L), "恰好等于阈值视为可接受");
    }

    @Test
    void offsetWithinThresholdIsAllowed() throws IOException {
        FakeNtpServer s = startServer(200L);
        NtpConfig config = NtpConfig.builder().maxOffsetMillis(1_000L).build();
        try (NtpClient client = new NtpClient(config)) {
            NtpClient.NtpResult result = client.sync("127.0.0.1", s.port());
            assertTrue(near(result.getOffsetMillis(), 200L) <= OFFSET_TOLERANCE_MS,
                    "回环偏移应≈200ms，实际 " + result.getOffsetMillis());
            assertEquals(NtpVerdict.OK, result.getVerdict());
            assertTrue(result.isSyncAllowed(), "阈值内应允许校准");
            assertFalse(result.isRefused());
            assertEquals("", result.getReason());
        }
    }

    @Test
    void offsetBeyondThresholdIsRefusedWithReason() throws IOException {
        FakeNtpServer s = startServer(3_000L);
        NtpConfig config = NtpConfig.builder().maxOffsetMillis(1_000L).build();
        try (NtpClient client = new NtpClient(config)) {
            NtpClient.NtpResult result = client.sync("127.0.0.1", s.port());
            assertTrue(near(result.getOffsetMillis(), 3_000L) <= OFFSET_TOLERANCE_MS,
                    "回环偏移应≈3000ms，实际 " + result.getOffsetMillis());
            assertEquals(NtpVerdict.OFFSET_EXCEEDED, result.getVerdict());
            assertTrue(result.isRefused(), "超阈值应拒绝校准");
            assertFalse(result.isSyncAllowed());
            assertTrue(result.getReason().contains("超过校准阈值 1000ms"), "原因应含阈值，实际: " + result.getReason());
            assertTrue(result.getReason().contains("拒绝校准"), "原因应含拒绝语义");
            // 实际偏移仍随结果返回，供诊断
            assertTrue(result.getReason().contains(String.valueOf(result.getOffsetMillis())));
        }
    }

    @Test
    void negativeOffsetBeyondThresholdAlsoRefused() throws IOException {
        FakeNtpServer s = startServer(-2_000L);
        NtpConfig config = NtpConfig.builder().maxOffsetMillis(1_000L).build();
        try (NtpClient client = new NtpClient(config)) {
            NtpClient.NtpResult result = client.query("127.0.0.1", s.port());
            assertTrue(near(result.getOffsetMillis(), -2_000L) <= OFFSET_TOLERANCE_MS,
                    "回环偏移应≈-2000ms，实际 " + result.getOffsetMillis());
            assertTrue(result.isRefused(), "偏移绝对值为 2000ms 超阈也应拒绝（按绝对值判定）");
        }
    }

    @Test
    void disabledThresholdAllowsAnyOffset() throws IOException {
        FakeNtpServer s = startServer(3_000L);
        NtpConfig config = NtpConfig.builder().maxOffsetMillis(0L).build();
        try (NtpClient client = new NtpClient(config)) {
            NtpClient.NtpResult result = client.sync("127.0.0.1", s.port());
            assertEquals(NtpVerdict.OK, result.getVerdict(), "阈值<=0 表示不限制");
            assertFalse(result.isRefused());
            assertEquals("", result.getReason());
        }
    }

    @Test
    void rawOffsetStillAvailableWhenRefused() throws IOException {
        FakeNtpServer s = startServer(3_000L);
        NtpConfig config = NtpConfig.builder().maxOffsetMillis(1_000L).build();
        try (NtpClient client = new NtpClient(config)) {
            long offset = client.query("127.0.0.1", s.port()).getOffsetMillis();
            assertTrue(near(offset, 3_000L) <= OFFSET_TOLERANCE_MS);
            assertFalse(client.isSyncAllowed("127.0.0.1", s.port()));
        }
    }

    @Test
    void syncEntryAndQueryShareGuard() throws IOException {
        FakeNtpServer s = startServer(5_000L);
        NtpConfig config = NtpConfig.builder().maxOffsetMillis(1_000L).build();
        try (NtpClient client = new NtpClient(config)) {
            assertTrue(client.sync("127.0.0.1", s.port()).isRefused());
            assertFalse(client.isSyncAllowed("127.0.0.1", s.port()));
        }
    }

    @Test
    void legacyFourArgResultDefaultsToAllowed() {
        NtpClient.NtpResult result = new NtpClient.NtpResult(300L, 10L, 123456L, null);
        assertNotNull(result.getVerdict(), "旧构造器也应给出确定的判定");
        assertFalse(result.isRefused());
        assertTrue(result.isSyncAllowed());
        assertEquals("", result.getReason());
    }
}
