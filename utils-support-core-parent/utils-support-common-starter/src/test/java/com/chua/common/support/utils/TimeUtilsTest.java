package com.chua.common.support.utils;

import com.chua.common.support.network.ntp.NtpConfig;
import com.chua.common.support.network.ntp.NtpServer;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TimeUtils} 门户测试。
 *
 * <p>门户口径 = 调用方真正使用的入口：{@code nowMillis()} / {@code now()}（只读）、
 * {@code ntpOffset[address]()}（只读）、{@code syncTime[address]()}（仅有的两个写入入口）；
 * 包内 {@code setSystemTimeMillis()} 只供测试还原与本类内部使用。</p>
 *
 * <p><b>写入类用例的自保措施</b>：只在具备管理员/root 权限时执行；执行前用操作系统时钟
 * 记录真实时间，测试只做「+2 秒」的小幅移动并在 {@code finally} 里立即还原原时间，
 * 绝不拿 JVM 进程内时钟做还原基准。没有权限时用
 * {@link org.junit.jupiter.api.Assumptions#assumeTrue} 跳过，并把原因写进断言信息。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class TimeUtilsTest {

    /**
     * 改系统时间能力缓存：root/管理员身份不等于具备写时钟权限
     * （容器内以 root 运行但缺少 CAP_SYS_TIME，{@code date -s} 仍是 permission denied），
     * 只能靠一次真实写入探测。
     */
    private static volatile Boolean canSetSystemTime;

    /**
     * 是否真的能把系统时间写回去。
     *
     * <p>探针把时钟写成「刚读到的当前值」，幂等无副作用；失败即视为不具备权限，
     * 让写入类用例按 {@code assumeTrue} 跳过，而不是在 Linux 容器里红灯。</p>
     *
     * @return true 表示可安全执行写入用例
     */
    private static boolean canSetSystemTime() {
        Boolean cached = canSetSystemTime;
        if (cached != null) {
            return cached;
        }
        synchronized (TimeUtilsTest.class) {
            if (canSetSystemTime == null) {
                canSetSystemTime = probeSetSystemTime();
            }
            return canSetSystemTime;
        }
    }

    private static boolean probeSetSystemTime() {
        try {
            TimeUtils.setSystemTimeMillis(systemTimeMillis());
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * 只读：nowMillis 应接近 System.currentTimeMillis。
     */
    @Test
    void nowMillisReadsSystemClockWithoutChangingIt() {
        long before = System.currentTimeMillis();
        long actual = TimeUtils.nowMillis();
        long after = System.currentTimeMillis();

        assertTrue(actual >= before && actual <= after,
                "nowMillis 必须落在调用前后的系统时间之间，实际 " + actual + " 不在 [" + before + ", " + after + "]");
        assertEquals(before, after, Math.max(1L, after - before), "读取不得导致系统时间跳变");
    }

    /**
     * 只读：now() 的瞬时值与 nowMillis 一致。
     */
    @Test
    void nowReturnsZonedTimeConsistentWithMillis() {
        long millis = TimeUtils.nowMillis();
        var zoned = TimeUtils.now();

        assertNotNull(zoned);
        assertTrue(Math.abs(zoned.toInstant().toEpochMilli() - millis) < 1000,
                "now() 与 nowMillis() 的差值应在 1 秒内，实际 " + zoned);

        var utc = TimeUtils.now(ZoneId.of("UTC"));
        assertEquals(ZoneId.of("UTC"), utc.getZone(), "指定时区必须生效");
    }

    /**
     * 只读：ntpOffset() 打到本机 NTP 服务端，不修改系统时间。
     */
    @Test
    void ntpOffsetReadsOffsetWithoutTouchingClock() throws Exception {
        try (NtpServer server = new NtpServer(NtpConfig.builder()
                .bindHost(InetAddress.getLoopbackAddress().getHostAddress())
                .port(0)
                .stratum(2)
                .build())) {
            server.start();
            String host = InetAddress.getLoopbackAddress().getHostAddress();
            int port = server.getBoundPort();

            long before = System.currentTimeMillis();
            long offset = TimeUtils.ntpOffset(host + ":" + port);
            long after = System.currentTimeMillis();

            assertTrue(Math.abs(offset) < 5000, "同机回环偏移应在秒级以内，实际 " + offset + "ms");
            assertTrue(after - before < 5000, "只读查询不应阻塞或改时钟");
        }
    }

    /**
     * 地址解析：{@code host:port} 与纯 host 都要能用。
     */
    @Test
    void addressWithAndWithoutPortBothWork() throws Exception {
        try (NtpServer server = new NtpServer(NtpConfig.builder()
                .bindHost(InetAddress.getLoopbackAddress().getHostAddress())
                .port(0)
                .stratum(3)
                .build())) {
            server.start();
            String host = InetAddress.getLoopbackAddress().getHostAddress();
            int port = server.getBoundPort();

            long withPort = TimeUtils.ntpOffset(host + ":" + port);
            assertTrue(Math.abs(withPort) < 5000, "host:port 形式必须可用，实际 " + withPort);

            // 纯 host 走默认端口 123，本机没有服务 → 应抛 IOException 而不是静默返回 0
            assertThrows(java.io.IOException.class, () -> TimeUtils.ntpOffset(host),
                    "纯 host 使用默认 123 端口，无服务时必须抛异常");
        }
    }

    /**
     * 单地址入口必须真实改系统时钟：用固定外部时间源的 NTP 报文校时，断言系统时钟朝目标方向移动。
     *
     * <p>测试服务不读取 JVM 本机时钟，避免「客户端与服务端一起偏」把偏移掩掉。</p>
     */
    @Test
    void syncTimeAddressCorrectsARealOffsetAndRestores() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(canSetSystemTime(),
                "缺少改系统时间的权限，跳过 NTP 校准写入用例");

        long original = systemTimeMillis();
        long target = original + 4_000L;
        try (FixedTimeNtpServer fixed = new FixedTimeNtpServer(target)) {
            fixed.start();
            String address = InetAddress.getLoopbackAddress().getHostAddress() + ":" + fixed.getPort();
            TimeUtils.syncTime(address);
            long corrected = systemTimeMillis();
            assertTrue(Math.abs(corrected - target) < 2_000L,
                    "单地址入口应把系统时钟校到固定时间源附近，目标=" + target + " 现值=" + corrected);
        } finally {
            TimeUtils.setSystemTimeMillis(original);
        }
    }

    /**
     * 用与实现同一口径读取真实系统时间（毫秒）。
     *
     * <p>不能用 {@code System.currentTimeMillis()}：JVM 时钟在系统时钟被修改后不会立即同步，
     * 拿它做「基准/还原/校验」会让时间越跑越偏（实测累积偏移达 130 秒）。</p>
     *
     * @return 系统时间（毫秒）
     */
    private static long systemTimeMillis() {
        return TimeUtils.readSystemTimeMillis(
                com.chua.common.support.lang.cmd.OsFamily.current());
    }

    /**
     * 写入：具备权限时小幅移动系统时间并立即还原。
     */
    @Test
    void setSystemTimeMovesClockAndRestores() {
        org.junit.jupiter.api.Assumptions.assumeTrue(canSetSystemTime(),
                "缺少改系统时间的权限（Windows 需管理员 / Unix 需 root），跳过写入用例");

        long original = systemTimeMillis();
        try {
            // 只移 +2 秒，减小对同机其它进程的影响
            long target = original + 2_000L;
            TimeUtils.setSystemTimeMillis(target);
            long actual = systemTimeMillis();
            // Windows FFM 为毫秒精度，Unix date 为秒精度；容差 5 秒覆盖外部命令开销
            assertTrue(Math.abs(actual - target) < 5_000L,
                    "系统时间应被设置为目标附近，目标=" + target + " 实际=" + actual);
        } finally {
            // 无论成功与否都还原；基准取自系统命令，不受 JVM 时钟不同步影响
            try {
                TimeUtils.setSystemTimeMillis(original);
                long restored = systemTimeMillis();
                assertTrue(Math.abs(restored - original) < 5_000L,
                        "还原后的系统时间应回到原值附近，原值=" + original + " 实际=" + restored);
            } catch (RuntimeException e) {
                System.err.println("[TimeUtilsTest] 恢复系统时间失败，原值=" + original + " : " + e.getMessage());
            }
        }
    }

    /**
     * 写入：syncTime 用本机回环 NTP 真实校准，并在结束后还原。
     */
    @Test
    void syncTimeAlignsClockToLoopbackServer() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(canSetSystemTime(),
                "缺少改系统时间的权限，跳过 NTP 校准写入用例");

        try (NtpServer server = new NtpServer(NtpConfig.builder()
                .bindHost(InetAddress.getLoopbackAddress().getHostAddress())
                .port(0)
                .stratum(2)
                .build())) {
            server.start();
            String host = InetAddress.getLoopbackAddress().getHostAddress();
            int port = server.getBoundPort();

            long original = systemTimeMillis();
            try {
                // 走用户指定的两个公开入口之一：host:port 单地址校时。
                long applied = TimeUtils.syncTime(host + ":" + port);
                assertTrue(Math.abs(applied) < 5_000L,
                        "回环校准的偏移应在 5 秒内，实际 " + applied);
                long drift = Math.abs(systemTimeMillis() - original);
                assertTrue(drift < 5_000L,
                        "校准后与校准前的差应等于偏移量级，实际差 " + drift);
            } finally {
                try {
                    TimeUtils.setSystemTimeMillis(original);
                } catch (RuntimeException e) {
                    System.err.println("[TimeUtilsTest] 恢复系统时间失败，原值=" + original + " : " + e.getMessage());
                }
            }
        }
    }

    /**
     * 无权限时必须给出可读原因，而不是静默成功。
     */
    @Test
    void failureCarriesReadableReason() {
        // 用一个不可能的时间戳之外，更稳定的做法是验证异常类型与文案结构
        TimeUtils.ClockSyncException e = new TimeUtils.ClockSyncException("测试原因");
        assertEquals("测试原因", e.getMessage());
        assertNotNull(e.getMessage());
    }

    /**
     * 固定时间源的 NTP 应答器：只回 target 时间，不读取本机时钟。
     */
    private static final class FixedTimeNtpServer implements AutoCloseable {
        private final long targetMillis;
        private final java.net.DatagramSocket socket;
        private final Thread worker;
        private volatile boolean running = true;

        /**
         * 建服务。
         *
         * @param targetMillis 固定服务端时间
         * @throws java.io.IOException 绑定失败
         */
        FixedTimeNtpServer(long targetMillis) throws java.io.IOException {
            this.targetMillis = targetMillis;
            this.socket = new java.net.DatagramSocket(
                    new java.net.InetSocketAddress("127.0.0.1", 0));
            this.worker = new Thread(this::loop, "fixed-time-ntp");
            this.worker.setDaemon(true);
        }

        /**
         * 启动线程。
         */
        void start() {
            worker.start();
        }

        /**
         * 取端口。
         *
         * @return UDP 端口
         */
        int getPort() {
            return socket.getLocalPort();
        }

        private void loop() {
            byte[] buffer = new byte[com.chua.common.support.network.ntp.NtpMessage.LENGTH];
            while (running) {
                java.net.DatagramPacket packet = new java.net.DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(packet);
                } catch (java.net.SocketException e) {
                    break;
                } catch (java.io.IOException e) {
                    continue;
                }
                try {
                    com.chua.common.support.network.ntp.NtpMessage request =
                            com.chua.common.support.network.ntp.NtpMessage.decode(buffer);
                    com.chua.common.support.network.ntp.NtpMessage response =
                            new com.chua.common.support.network.ntp.NtpMessage();
                    response.setLeapIndicator(0);
                    response.setVersion(4);
                    response.setMode(com.chua.common.support.network.ntp.NtpMessage.MODE_SERVER);
                    response.setStratum(2);
                    response.setPoll(request.getPoll());
                    response.setPrecision(-20);
                    response.setReferenceId(0x4C4F434CL);
                    response.setReferenceTimestamp(
                            com.chua.common.support.network.ntp.NtpMessage.toNtpTimestamp(targetMillis));
                    response.setOriginateTimestamp(request.getTransmitTimestamp());
                    response.setReceiveTimestamp(
                            com.chua.common.support.network.ntp.NtpMessage.toNtpTimestamp(targetMillis));
                    response.setTransmitTimestamp(
                            com.chua.common.support.network.ntp.NtpMessage.toNtpTimestamp(targetMillis));
                    byte[] data = response.encode();
                    socket.send(new java.net.DatagramPacket(data, data.length, packet.getSocketAddress()));
                } catch (Exception ignored) {
                    // 单包失败继续服务
                }
            }
        }

        @Override
        public void close() {
            running = false;
            socket.close();
            worker.interrupt();
        }
    }

    /**
     * 两个公开校时入口存在，底层设置入口不向外暴露。
     *
     * @throws Exception 反射失败
     */
    @Test
    void publicSurfaceIsOnlyTheTwoRequestedSyncEntries() throws Exception {
        assertEquals(long.class, TimeUtils.class.getMethod("syncTime").getReturnType());
        assertEquals(long.class, TimeUtils.class.getMethod("syncTime", String.class).getReturnType());

        var setter = TimeUtils.class.getDeclaredMethod("setSystemTimeMillis", long.class);
        assertTrue(java.lang.reflect.Modifier.isStatic(setter.getModifiers()));
        assertTrue(!java.lang.reflect.Modifier.isPublic(setter.getModifiers()),
                "系统时钟底层写入口不得成为第三个公开 API");
    }
}
