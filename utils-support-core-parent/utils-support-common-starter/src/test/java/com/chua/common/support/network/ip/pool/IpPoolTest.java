package com.chua.common.support.network.ip.pool;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.chua.common.support.network.net.NetUtils;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link IpPool} / {@link IpEntry} 单元测试：池语义（借还、剔除、轮换、刷新）、
 * 自动维护（定时重新查询 + 清扫无用数据）与条目校验。
 *
 * <p>全部为纯 Java 断言，不 mock 池语义本身；轮换与剔除走手工注入构造，
 * SPI 路径用 {@code src/test} 专用采集器验证「仅默认采集器时回落空池」、
 * 「refresh 容错」「自动维护周期任务真实触发」等契约。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class IpPoolTest {

    @BeforeEach
    void resetSupply() {
        TestStaticIpCollector.resetSupply();
    }

    @AfterEach
    void cleanupSupply() {
        TestStaticIpCollector.resetSupply();
    }

    @Test
    void entryRejectsBlankHost() {
        assertThrows(IllegalArgumentException.class, () -> IpEntry.of(" ", 8080));
        assertThrows(IllegalArgumentException.class, () -> new IpEntry(null, 8080, "http", 1, null));
    }

    @Test
    void entryRejectsInvalidPort() {
        assertThrows(IllegalArgumentException.class, () -> IpEntry.of("1.2.3.4", 0));
        assertThrows(IllegalArgumentException.class, () -> IpEntry.of("1.2.3.4", 65536));
        assertThrows(IllegalArgumentException.class, () -> IpEntry.of("1.2.3.4", -1));
    }

    @Test
    void entryNormalizesDefaults() {
        IpEntry e = new IpEntry("1.2.3.4", 8080, null, 0, null);
        assertEquals(IpEntry.PROTOCOL_HTTP, e.protocol());
        assertEquals(1.0d, e.weight());
        assertTrue(e.metadata().isEmpty());
        assertEquals("http://1.2.3.4:8080", e.proxyString());
        assertEquals("http://1.2.3.4:8080", e.key());
        assertFalse(e.isSocks5());
    }

    @Test
    void entryKeepsSocks5CaseInsensitive() {
        IpEntry e = IpEntry.of("1.2.3.4", 1080, "SOCKS5");
        assertTrue(e.isSocks5());
        assertEquals("SOCKS5://1.2.3.4:1080", e.proxyString());
        assertEquals("SOCKS5://1.2.3.4:1080", e.key());
    }

    @Test
    void entryStripsNullMetadataEntries() {
        Map<String, String> meta = new LinkedHashMap<>();
        meta.put("region", "cn");
        meta.put(null, "bad");
        meta.put("bad2", null);
        IpEntry e = new IpEntry("1.2.3.4", 8080, "http", 1, meta);
        assertEquals(1, e.metadata().size());
        assertEquals("cn", e.metadata().get("region"));
    }

    @Test
    void spiPoolWithOnlyDefaultCollectorIsEmpty() {
        // 默认采集器 none=DefaultIpCollector 已注册：create() 恒有采集器，
        // 但默认实现不提供任何条目，池保持空（无真实采集器时按「无可用 IP」处理）。
        try (IpPool pool = IpPool.create()) {
            assertEquals(0, pool.size());
            assertEquals(0, pool.healthySize());
            assertFalse(pool.isAvailable());
            assertNull(pool.borrow());
        }
    }

    @Test
    void spiPoolWithNoneNameFallsBackToDefaultCollector() {
        try (IpPool pool = IpPool.create(IpCollector.NONE, null, 0)) {
            assertEquals(0, pool.size());
            assertNull(pool.borrow());
        }
    }

    @Test
    void roundRobinCyclesThroughHealthyEntries() {
        IpEntry a = IpEntry.of("1.1.1.1", 8080);
        IpEntry b = IpEntry.of("2.2.2.2", 8080);
        IpEntry c = IpEntry.of("3.3.3.3", 8080);
        try (IpPool pool = new IpPool(List.of(a, b, c))) {
            assertEquals(a, pool.borrow());
            assertEquals(b, pool.borrow());
            assertEquals(c, pool.borrow());
            assertEquals(a, pool.borrow());
            assertEquals(3, pool.size());
            assertEquals(3, pool.healthySize());
            assertTrue(pool.isAvailable());
        }
    }

    @Test
    void failedReleaseAccumulatesAndEvictsAtMaxFails() {
        IpEntry a = IpEntry.of("1.1.1.1", 8080);
        try (IpPool pool = new IpPool(List.of(a))) {
            pool.release(a, false);
            assertEquals(1, pool.size());
            assertEquals(0, pool.healthySize());
            assertNull(pool.borrow());
            assertFalse(pool.isAvailable());

            pool.release(a, false);
            assertEquals(1, pool.size());
            assertEquals(0, pool.healthySize());

            pool.release(a, false);
            assertEquals(0, pool.size());
            assertEquals(0, pool.healthySize());
            assertNull(pool.borrow());
        }
    }

    @Test
    void evictedEntryIsNotResurrectedByLaterRelease() {
        IpEntry a = IpEntry.of("1.1.1.1", 8080);
        try (IpPool pool = new IpPool(List.of(a))) {
            for (int i = 0; i < 3; i++) {
                pool.release(a, false);
            }
            assertEquals(0, pool.size());
            pool.release(a, false);
            pool.release(a, true);
            assertEquals(0, pool.size());
            assertNull(pool.borrow());
        }
    }

    @Test
    void healthyReleaseResetsFailCount() {
        IpEntry a = IpEntry.of("1.1.1.1", 8080);
        try (IpPool pool = new IpPool(List.of(a))) {
            pool.release(a, false);
            assertEquals(0, pool.healthySize());
            pool.release(a, true);
            assertEquals(1, pool.healthySize());
            assertEquals(a, pool.borrow());
        }
    }

    @Test
    void releaseIgnoresNullAndUnknownEntries() {
        IpEntry a = IpEntry.of("1.1.1.1", 8080);
        IpEntry unknown = IpEntry.of("9.9.9.9", 8080);
        try (IpPool pool = new IpPool(List.of(a))) {
            pool.release(null, false);
            pool.release(unknown, false);
            assertEquals(1, pool.size());
            assertEquals(1, pool.healthySize());
        }
    }

    @Test
    void weightedStrategyPicksProportionally() {
        IpEntry heavy = new IpEntry("1.1.1.1", 8080, "http", 5, null);
        IpEntry light = IpEntry.of("2.2.2.2", 8080);
        try (IpPool pool = new IpPool(List.of(heavy, light), IpPool.Strategy.WEIGHTED, 0)) {
            int heavyPicks = 0;
            int lightPicks = 0;
            for (int i = 0; i < 12; i++) {
                IpEntry picked = pool.borrow();
                if (picked == heavy) {
                    heavyPicks++;
                } else {
                    assertEquals(light, picked);
                    lightPicks++;
                }
            }
            assertEquals(10, heavyPicks);
            assertEquals(2, lightPicks);
        }
    }

    @Test
    void refreshKeepsHealthyEntriesAndDoesNotResurrectUnhealthy() {
        IpEntry a = IpEntry.of("1.1.1.1", 8080);
        IpEntry c = IpEntry.of("3.3.3.3", 8080);
        TestStaticIpCollector.setSupply(List.of(a, c));
        try (IpPool pool = IpPool.create("static-test", null, 0)) {
            assertEquals(2, pool.size());
            assertEquals(2, pool.healthySize());

            pool.release(a, false);
            assertEquals(1, pool.healthySize());

            pool.refresh();
            assertEquals(2, pool.size());
            assertEquals(1, pool.healthySize());
            assertEquals(c, pool.borrow());

            pool.release(a, true);
            assertEquals(2, pool.healthySize());
        }
    }

    @Test
    void refreshAddsNewEntriesFromCollector() {
        IpEntry a = IpEntry.of("1.1.1.1", 8080);
        IpEntry d = IpEntry.of("4.4.4.4", 8080);
        TestStaticIpCollector.setSupply(List.of(a));
        try (IpPool pool = IpPool.create("static-test", null, 0)) {
            assertEquals(1, pool.size());
            TestStaticIpCollector.setSupply(List.of(a, d));
            pool.refresh();
            assertEquals(2, pool.size());
            assertEquals(2, pool.healthySize());
            assertEquals(a, pool.borrow());
            assertEquals(d, pool.borrow());
        }
    }

    @Test
    void refreshToleratesBrokenCollector() {
        try (IpPool pool = IpPool.create("broken-test", null, 0)) {
            assertEquals(0, pool.size());
            assertNull(pool.borrow());
            pool.refresh();
            assertEquals(0, pool.size());
            assertNull(pool.borrow());
        }
    }

    @Test
    void closeClearsPool() {
        try (IpPool pool = new IpPool(List.of(IpEntry.of("1.1.1.1", 8080)))) {
            assertTrue(pool.isAvailable());
        }
        IpPool manual = new IpPool(List.of(IpEntry.of("1.1.1.1", 8080)));
        manual.close();
        assertEquals(0, manual.size());
        assertNull(manual.borrow());
    }

    @Test
    void defaultMaintenanceSettings() {
        assertEquals(600_000L, IpPool.DEFAULT_MAINTAIN_INTERVAL_MILLIS);
        assertEquals(3, IpPool.DEFAULT_STALE_ROUNDS);
        assertEquals(0L, IpPool.DEFAULT_IDLE_TTL_MILLIS);
    }

    @Test
    void spiPoolAutoMaintainsByDefault() {
        TestStaticIpCollector.setSupply(List.of(IpEntry.of("1.1.1.1", 8080)));
        try (IpPool pool = IpPool.create("static-test", null, 0)) {
            assertTrue(pool.isAutoMaintained());
        }
    }

    @Test
    void manualPoolDoesNotAutoMaintain() {
        IpEntry a = IpEntry.of("1.1.1.1", 8080);
        try (IpPool pool = new IpPool(List.of(a))) {
            assertFalse(pool.isAutoMaintained());
            pool.maintain();
            assertEquals(1, pool.size());
            assertEquals(a, pool.borrow());
        }
    }

    @Test
    void maintainEvictsEntriesMissingFromCollector() {
        IpEntry a = IpEntry.of("1.1.1.1", 8080);
        IpEntry b = IpEntry.of("2.2.2.2", 8080);
        TestStaticIpCollector.setSupply(List.of(a, b));
        try (IpPool pool = IpPool.create("static-test", null, 0, 600_000L, 0L, 2)) {
            assertEquals(2, pool.size());
            TestStaticIpCollector.setSupply(List.of(b));
            pool.maintain();
            assertEquals(2, pool.size());
            pool.maintain();
            assertEquals(1, pool.size());
            assertEquals(b, pool.snapshot().get(0));
        }
    }

    @Test
    void maintainKeepsEntriesWhenCollectorReturnsEmpty() {
        IpEntry a = IpEntry.of("1.1.1.1", 8080);
        TestStaticIpCollector.setSupply(List.of(a));
        try (IpPool pool = IpPool.create("static-test", null, 0, 600_000L, 0L, 2)) {
            assertEquals(1, pool.size());
            TestStaticIpCollector.setSupply(List.of());
            pool.maintain();
            assertEquals(1, pool.size());
            assertTrue(pool.isAvailable());
            assertEquals(a, pool.borrow());
        }
    }

    @Test
    void maintainEvictsIdleEntriesBeyondTtl() throws InterruptedException {
        IpEntry a = IpEntry.of("1.1.1.1", 8080);
        TestStaticIpCollector.setSupply(List.of(a));
        try (IpPool pool = IpPool.create("static-test", null, 0, 600_000L, 50L, 3)) {
            assertEquals(1, pool.size());
            pool.maintain();
            assertEquals(1, pool.size());
            Thread.sleep(80);
            pool.maintain();
            assertEquals(0, pool.size());
            assertFalse(pool.isAvailable());
        }
    }

    @Test
    void autoMaintenanceEvictsStaleEntries() throws InterruptedException {
        IpEntry a = IpEntry.of("1.1.1.1", 8080);
        IpEntry b = IpEntry.of("2.2.2.2", 8080);
        TestStaticIpCollector.setSupply(List.of(a, b));
        try (IpPool pool = IpPool.create("static-test", null, 0, 100L, 0L, 2)) {
            assertEquals(2, pool.size());
            TestStaticIpCollector.setSupply(List.of(b));
            // 真实调度器周期触发 maintain：连续 2 轮未提供的 a 应在数百毫秒内被剔除
            long deadline = System.currentTimeMillis() + 5_000;
            while (pool.size() > 1 && System.currentTimeMillis() < deadline) {
                Thread.sleep(50);
            }
            assertEquals(1, pool.size());
            assertEquals(b, pool.snapshot().get(0));
        }
    }

    @Test
    void autoMaintenanceReQueriesCollector() throws InterruptedException {
        IpEntry a = IpEntry.of("1.1.1.1", 8080);
        IpEntry c = IpEntry.of("3.3.3.3", 8080);
        TestStaticIpCollector.setSupply(List.of(a));
        try (IpPool pool = IpPool.create("static-test", null, 0, 100L, 0L, 3)) {
            assertEquals(1, pool.size());
            TestStaticIpCollector.setSupply(List.of(a, c));
            long deadline = System.currentTimeMillis() + 5_000;
            while (pool.size() < 2 && System.currentTimeMillis() < deadline) {
                Thread.sleep(50);
            }
            assertEquals(2, pool.size());
            assertEquals(2, pool.healthySize());
        }
    }

    @Test
    void closeUnregistersMaintenanceTask() throws Exception {
        TestStaticIpCollector.setSupply(List.of(IpEntry.of("1.1.1.1", 8080)));
        IpPool pool = IpPool.create("static-test", null, 0);
        assertTrue(pool.isAutoMaintained());
        Field tasks = IpPool.class.getDeclaredField("TASKS");
        tasks.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<IpPool, ScheduledFuture<?>> registry = (Map<IpPool, ScheduledFuture<?>>) tasks.get(null);
        assertTrue(registry.containsKey(pool));
        pool.close();
        assertFalse(pool.isAutoMaintained());
        assertFalse(registry.containsKey(pool));
        pool.maintain();
        assertEquals(0, pool.size());
    }

    @Test
    void disableAutoMaintenanceStopsTask() {
        IpEntry a = IpEntry.of("1.1.1.1", 8080);
        TestStaticIpCollector.setSupply(List.of(a));
        try (IpPool pool = IpPool.create("static-test", null, 0)) {
            assertTrue(pool.isAutoMaintained());
            pool.disableAutoMaintenance();
            assertFalse(pool.isAutoMaintained());
            assertEquals(1, pool.size());
            pool.maintain();
            assertEquals(1, pool.size());
            assertEquals(a, pool.borrow());
        }
    }

    @Test
    void closeThenMaintainDoesNotRepopulate() {
        TestStaticIpCollector.setSupply(List.of(IpEntry.of("1.1.1.1", 8080)));
        IpPool pool = IpPool.create("static-test", null, 0);
        pool.close();
        pool.maintain();
        assertEquals(0, pool.size());
    }

    // ------------------------------------------------------------------
    // 门户口径：链式构造、默认校验、报告与结果自检（全部经 IpPool 公共 API 验证）
    // ------------------------------------------------------------------

    /**
     * 链式构造的默认值：默认<b>开启</b>校验，且默认校验地址是 Google 搜索页。
     */
    @Test
    void builderDefaultsEnableVerificationWithGoogleProbe() {
        assertEquals("https://www.google.com/search?q=s", ProxyProber.DEFAULT_PROBE_URL,
                "默认校验地址应为 Google 搜索页（国内直连不通，代理能访问才算正常）");

        try (IpPool pool = IpPool.builder()
                .entries(List.of(IpEntry.of("1.1.1.1", 8080)))
                .prober(stubProber(true))
                .build()) {
            assertTrue(pool.isVerifyEnabled(), "builder 默认应启用校验");
            assertTrue(pool.lastReport().valid(), "默认路径应留下通过自检的报告");
            assertEquals("https://www.google.com/search?q=s", pool.lastReport().probeUrl());
        }
    }

    /**
     * 链式构造：轮换策略与失败阈值生效。
     */
    @Test
    void builderAppliesStrategyAndMaxFails() {
        IpEntry heavy = new IpEntry("1.1.1.1", 8080, "http", 5, null);
        IpEntry light = IpEntry.of("2.2.2.2", 8080);
        try (IpPool pool = IpPool.builder()
                .entries(List.of(heavy, light))
                .strategy(IpPool.Strategy.WEIGHTED)
                .maxFails(1)
                .prober(stubProber(true))
                .build()) {
            int heavyPicks = 0;
            for (int i = 0; i < 12; i++) {
                if (pool.borrow() == heavy) {
                    heavyPicks++;
                }
            }
            assertEquals(10, heavyPicks, "WEIGHTED 下 5:1 权重应约 10:2");

            pool.release(light, false);
            assertEquals(1, pool.size(), "maxFails=1 时一次失败即剔除");
        }
    }

    /**
     * 手工注入的条目同样必须校验：只放行 1 条时，池里就只应有 1 条。
     */
    @Test
    void builderSeededEntriesAreVerified() {
        try (IpPool pool = IpPool.builder()
                .entries(List.of(IpEntry.of("1.1.1.1", 8080), IpEntry.of("2.2.2.2", 8080)))
                .prober(stubProberOnlyFirst())
                .build()) {
            assertEquals(1, pool.size(), "未通过校验的注入条目不得入池");
            assertEquals("1.1.1.1", pool.snapshot().get(0).host());
            assertEquals(1, pool.lastReport().usableCount());
            assertEquals(1, pool.lastReport().failedCount());
        }
    }

    /**
     * 校验全部失败时池必须为空，且再次 refresh 也不得放行未验证条目。
     */
    @Test
    void builderVerificationFailureBlocksAllEntries() {
        TestStaticIpCollector.setSupply(List.of(IpEntry.of("1.1.1.1", 8080),
                IpEntry.of("2.2.2.2", 8080)));
        try (IpPool pool = IpPool.builder()
                .collector("static-test")
                .autoMaintain(false)
                .prober(stubProber(false))
                .build()) {
            assertEquals(0, pool.size(), "校验全失败时不得有未验证条目入池");
            assertFalse(pool.isAvailable());
            assertEquals(2, pool.lastReport().failedCount());

            pool.refresh();
            assertEquals(0, pool.size(), "再次刷新仍不得放行");
        }
    }

    /**
     * {@code noVerify()} 显式关闭校验后信任注入条目。
     */
    @Test
    void builderNoVerifyTrustsEntries() {
        try (IpPool pool = IpPool.builder()
                .entries(List.of(IpEntry.of("1.1.1.1", 8080)))
                .noVerify()
                .build()) {
            assertFalse(pool.isVerifyEnabled(), "noVerify() 应关闭校验");
            assertEquals(1, pool.size(), "关闭校验后信任注入条目");
        }
    }

    /**
     * 门户真实校验：本地起一个只接受 {@code CONNECT} 的假代理，
     * 默认 HTTPS 校验目标应通过它建立隧道，条目随之入池。
     *
     * <p>不依赖外网：既验证了「门户会真实校验」，也验证了
     * 「HTTPS 目标走 CONNECT」这一口径。</p>
     *
     * @throws Exception 本地 socket 异常
     */
    @Test
    void builderVerifiesThroughRealProxyTunnel() throws Exception {
        try (ServerSocket fakeProxy = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                while (!fakeProxy.isClosed()) {
                    try (Socket socket = fakeProxy.accept()) {
                        socket.setSoTimeout(4000);
                        byte[] buf = new byte[512];
                        int n = socket.getInputStream().read(buf);
                        String request = new String(buf, 0, Math.max(n, 0), StandardCharsets.US_ASCII);
                        boolean connect = request.startsWith("CONNECT www.google.com:443");
                        socket.getOutputStream().write((connect
                                ? "HTTP/1.1 200 Connection established\r\n\r\n"
                                : "HTTP/1.1 405 Method Not Allowed\r\n\r\n")
                                .getBytes(StandardCharsets.US_ASCII));
                        socket.getOutputStream().flush();
                    } catch (Exception ignored) {
                        // 关闭时忽略
                    }
                }
            }, "fake-proxy");
            t.setDaemon(true);
            t.start();

            IpEntry local = IpEntry.of("127.0.0.1", fakeProxy.getLocalPort());
            try (IpPool pool = IpPool.builder()
                    .entries(List.of(local))
                    .build()) {
                assertEquals(1, pool.size(), "经代理建立 CONNECT 隧道后条目应入池");
                assertTrue(pool.lastReport().usableCount() == 1);
                assertEquals(local, pool.borrow());
            }
            fakeProxy.close();
        }
    }

    /**
     * 门户真实校验：探测不可达的代理（关闭端口）时，条目不得入池。
     */
    @Test
    void builderRejectsUnreachableProxy() throws Exception {
        int closedPort;
        try (ServerSocket probe = new ServerSocket(0)) {
            closedPort = probe.getLocalPort();
        }
        try (IpPool pool = IpPool.builder()
                .entries(List.of(IpEntry.of("127.0.0.1", closedPort)))
                .build()) {
            assertEquals(0, pool.size(), "不可达代理不得入池");
            assertFalse(pool.isAvailable());
            assertEquals(1, pool.lastReport().failedCount());
            assertTrue(pool.lastReport().valid(), "失败报告同样应通过自检（必带原因）");
        }
    }

    /**
     * 门户手动校验与结果自检：{@code checkEntries} 可复验任意条目，结果对象支持 {@code valid()}。
     */
    @Test
    void checkEntriesReturnsSelfValidatingReport() throws Exception {
        int closedPort;
        try (ServerSocket probe = new ServerSocket(0)) {
            closedPort = probe.getLocalPort();
        }
        try (IpPool pool = IpPool.create()) {
            ProxyCheckReport report = pool.checkEntries(List.of(
                    IpEntry.of("127.0.0.1", closedPort),
                    IpEntry.of("1.2.3.4", 1080, "socks5")));

            assertEquals(2, report.total());
            assertEquals(0, report.usableCount());
            assertTrue(report.valid(), "报告应通过自检");
            assertTrue(report.invalidChecks().isEmpty(), "逐条结果都应带失败原因");
            assertFalse(report.failureReasons().isEmpty(), "应给出失败原因分布");
            assertTrue(report.summary().contains("候选=2"));
        }
    }

    /**
     * 门户校验所依赖的网络判定公共方法：状态行判定、URL 解析与直连探测。
     *
     * <p>代理校验的成败判定全部落在这些方法上，因此随门户一起验证，
     * 不另建内部工具类测试。</p>
     *
     * @throws Exception 本地 socket 异常
     */
    @Test
    void netUtilsDriveProbeJudgement() throws Exception {
        assertTrue(NetUtils.isHttpSuccess("HTTP/1.1 200 OK"));
        assertTrue(NetUtils.isHttpSuccess("HTTP/1.1 302 Found"));
        assertFalse(NetUtils.isHttpSuccess("HTTP/1.1 404 Not Found"));
        assertFalse(NetUtils.isHttpSuccess("HTTP/1.1 503 Busy"));
        assertFalse(NetUtils.isHttpSuccess(""));
        assertFalse(NetUtils.isHttpSuccess(null));

        assertTrue(NetUtils.isHttpOk("HTTP/1.1 200 OK"));
        assertTrue(NetUtils.isHttpOk("HTTP/1.1 200 Connection established"));
        assertFalse(NetUtils.isHttpOk("HTTP/1.1 201 Created"));
        assertFalse(NetUtils.isHttpOk(null));

        assertEquals("HTTP/1.1 200 OK", NetUtils.statusLineOf("HTTP/1.1 200 OK\r\nServer: x"));
        assertEquals("HTTP/1.1 200 OK", NetUtils.statusLineOf("HTTP/1.1 200 OK"));
        assertEquals("", NetUtils.statusLineOf(null));
        assertEquals("", NetUtils.statusLineOf(""));

        assertArrayEquals(new String[]{"a.b.c", "8443"}, NetUtils.resolveHostAndPort("https://a.b.c:8443/x"));
        assertArrayEquals(new String[]{"only.host", "80"}, NetUtils.resolveHostAndPort("http://only.host"));
        assertArrayEquals(new String[]{"only.host", "443"}, NetUtils.resolveHostAndPort("https://only.host/a"));
        assertArrayEquals(new String[]{"1.2.3.4", "99"}, NetUtils.resolveHostAndPort("1.2.3.4:99"));
        assertNull(NetUtils.resolveHostAndPort("   "));
        assertNull(NetUtils.resolveHostAndPort(null));

        try (ServerSocket reachable = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try (Socket socket = reachable.accept()) {
                    socket.getInputStream().read(new byte[256]);
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n"
                            .getBytes(StandardCharsets.US_ASCII));
                    socket.getOutputStream().flush();
                } catch (Exception ignored) {
                    // 关闭时忽略
                }
            }, "netutils-reachable");
            t.setDaemon(true);
            t.start();
            assertTrue(NetUtils.isReachable("http://127.0.0.1:" + reachable.getLocalPort() + "/", 3000));

            int closedPort;
            try (ServerSocket probe = new ServerSocket(0)) {
                closedPort = probe.getLocalPort();
            }
            assertFalse(NetUtils.isReachable("http://127.0.0.1:" + closedPort + "/", 1000));
            assertFalse(NetUtils.isReachable(null, 1000));
        }
    }

    /**
     * 构造「全部放行 / 全部拒绝」的校验桩，避免用例依赖外网。
     *
     * @param allow true 全部放行，false 全部拒绝
     * @return 校验桩
     */
    private static ProxyProber stubProber(boolean allow) {
        return new ProxyProber(ProxyProber.DEFAULT_PROBE_URL, 50, 1) {
            @Override
            public ProxyCheckReport check(List<IpEntry> candidates) {
                List<ProxyCheck> checks = new java.util.ArrayList<>();
                if (candidates != null) {
                    for (IpEntry e : candidates) {
                        checks.add(allow
                                ? ProxyCheck.ok(e, 1L, 2L, "HTTP/1.1 200 Connection established")
                                : ProxyCheck.failed(e, 2L, "读/连超时"));
                    }
                }
                return ProxyCheckReport.of(getProbeUrl(), checks, 2L);
            }
        };
    }

    /**
     * 构造「只放行 1.1.1.1」的校验桩。
     *
     * @return 校验桩
     */
    private static ProxyProber stubProberOnlyFirst() {
        return new ProxyProber(ProxyProber.DEFAULT_PROBE_URL, 50, 1) {
            @Override
            public ProxyCheckReport check(List<IpEntry> candidates) {
                List<ProxyCheck> checks = new java.util.ArrayList<>();
                if (candidates != null) {
                    for (IpEntry e : candidates) {
                        checks.add("1.1.1.1".equals(e.host())
                                ? ProxyCheck.ok(e, 1L, 2L, "HTTP/1.1 200 Connection established")
                                : ProxyCheck.failed(e, 2L, "读/连超时"));
                    }
                }
                return ProxyCheckReport.of(getProbeUrl(), checks, 2L);
            }
        };
    }
}
