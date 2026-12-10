package com.chua.common.support.network.ip.pool;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.chua.common.support.config.loader.ConfigSaveOrLoader;
import com.chua.common.support.config.loader.ConfigSaveResult;
import com.chua.common.support.network.client.ClientRequest;
import com.chua.common.support.network.client.ClientResponse;
import com.chua.common.support.network.client.HttpInterceptor;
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
import java.util.Optional;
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

    // ------------------------------------------------------------------
    // 其余能力：校验结果/报告语义、真实探测器、默认采集器、HTTP 轮换拦截器
    // ------------------------------------------------------------------

    /**
     * 逐条校验结果的自检语义：可用必须有状态行、不可用必须给原因、条目与耗时必须合法。
     */
    @Test
    void proxyCheckSelfValidation() {
        IpEntry http = IpEntry.of("1.2.3.4", 8080);
        ProxyCheck ok = ProxyCheck.ok(http, 5L, 20L, "HTTP/1.1 200 OK");
        assertTrue(ok.usable());
        assertTrue(ok.valid());
        assertTrue(ok.isValid());
        assertEquals("HTTP/1.1 200 OK", ok.statusLine());
        assertEquals("", ok.reason());
        assertFalse(ok.socks5());

        IpEntry socks = IpEntry.of("1.2.3.4", 1080, "socks5");
        assertTrue(ProxyCheck.ok(socks, 1L, 2L, "HTTP/1.1 200 OK").socks5());

        ProxyCheck failed = ProxyCheck.failed(http, 30L, "读/连超时");
        assertFalse(failed.usable());
        assertTrue(failed.valid(), "失败结果只要带原因就应是有效结果");
        assertEquals("", failed.statusLine());

        assertFalse(new ProxyCheck(http, false, 0L, 10L, "", "").valid(), "失败结果必须带原因");
        assertFalse(new ProxyCheck(http, true, 0L, 10L, "", "").valid(), "可用结果必须有状态行");
        assertFalse(new ProxyCheck(null, true, 0L, 10L, "HTTP/1.1 200 OK", "").valid(),
                "条目缺失的结果不得判有效");
        assertFalse(new ProxyCheck(http, true, -1L, 10L, "HTTP/1.1 200 OK", "").valid(),
                "耗时不得为负");
    }

    /**
     * 报告聚合：计数、可用率、可用条目顺序、失败原因分布与汇总文案。
     */
    @Test
    void proxyCheckReportAggregatesResults() {
        IpEntry a = IpEntry.of("1.1.1.1", 8080);
        IpEntry b = IpEntry.of("2.2.2.2", 8080);
        IpEntry c = IpEntry.of("3.3.3.3", 8080);

        ProxyCheckReport empty = ProxyCheckReport.of("https://probe", List.of(), 0L);
        assertEquals(0, empty.total());
        assertEquals(0, empty.usableCount());
        assertEquals(0, empty.failedCount());
        assertEquals(0.0d, empty.usableRate(), 1e-9);
        assertTrue(empty.valid());

        ProxyCheckReport report = ProxyCheckReport.of("https://probe", List.of(
                ProxyCheck.ok(a, 1L, 2L, "HTTP/1.1 200 OK"),
                ProxyCheck.failed(b, 3L, "读/连超时"),
                ProxyCheck.ok(c, 1L, 2L, "HTTP/1.1 302 Found"),
                ProxyCheck.failed(c, 4L, "代理返回失败状态: HTTP/1.1 403 Forbidden")), 9L);

        assertEquals(4, report.total());
        assertEquals(2, report.usableCount());
        assertEquals(2, report.failedCount());
        assertEquals(0.5d, report.usableRate(), 1e-9);
        assertEquals(List.of(a, c), report.usableEntries(), "可用条目应保持候选顺序");
        assertEquals(1L, report.failureReasons().get("读/连超时"));
        assertEquals(2, report.failureReasons().size(), "两种失败原因应分别计数");
        assertTrue(report.valid());
        assertTrue(report.invalidChecks().isEmpty());
        assertTrue(report.summary().contains("候选=4"));
        assertTrue(report.summary().contains("可用=2"));
        assertTrue(report.summary().contains("淘汰=2"));

        ProxyCheckReport polluted = ProxyCheckReport.of("", List.of(
                ProxyCheck.ok(a, 1L, 2L, "HTTP/1.1 200 OK"),
                new ProxyCheck(b, true, 0L, 1L, "", "")), 5L);
        assertFalse(polluted.valid(), "校验地址为空或存在自检失败条目时报告无效");
        assertEquals(1, polluted.invalidChecks().size());
    }

    /**
     * 探测器默认值与校验地址切换：空地址回落默认、显式地址去空白。
     */
    @Test
    void proxyProberDefaultsAndProbeUrlSwitching() {
        assertEquals("https://www.google.com/search?q=s", ProxyProber.DEFAULT_PROBE_URL);

        ProxyProber prober = new ProxyProber(null, 0, 0);
        assertEquals(ProxyProber.DEFAULT_PROBE_URL, prober.getProbeUrl());
        assertEquals(ProxyProber.DEFAULT_TIMEOUT_MILLIS, prober.getTimeoutMillis());
        assertEquals(ProxyProber.DEFAULT_CONCURRENCY, prober.getConcurrency());

        prober.setProbeUrl("  http://example.com/generate_204  ");
        assertEquals("http://example.com/generate_204", prober.getProbeUrl());
        prober.setProbeUrl("   ");
        assertEquals(ProxyProber.DEFAULT_PROBE_URL, prober.getProbeUrl(), "空地址应回落默认校验地址");
    }

    /**
     * HTTP 目标按代理返回的状态码判定：2xx/3xx 可用，4xx 淘汰，不可达代理带原因淘汰。
     *
     * @throws Exception 本地 socket 异常
     */
    @Test
    void proxyProberJudgesHttpProxyByStatus() throws Exception {
        ProxyProber prober = new ProxyProber("http://probe.local/ping", 2000, 4);

        try (ServerSocket okServer = startResponder("HTTP/1.1 200 OK", null)) {
            IpEntry okEntry = IpEntry.of("127.0.0.1", okServer.getLocalPort());
            assertTrue(prober.probe(okEntry), "返回 200 的代理应判可用");
            ProxyCheck check = prober.checkOne(okEntry);
            assertTrue(check.usable());
            assertTrue(check.valid());
            assertTrue(check.statusLine().contains("200"));

            try (ServerSocket forbidden = startResponder("HTTP/1.1 403 Forbidden", null)) {
                IpEntry badEntry = IpEntry.of("127.0.0.1", forbidden.getLocalPort());
                ProxyCheck failed = prober.checkOne(badEntry);
                assertFalse(failed.usable());
                assertTrue(failed.valid());
                assertTrue(failed.reason().contains("403"), "失败原因应带上对端状态行");

                int closedPort;
                try (ServerSocket probe = new ServerSocket(0)) {
                    closedPort = probe.getLocalPort();
                }
                IpEntry unreachable = IpEntry.of("127.0.0.1", closedPort);

                assertEquals(List.of(okEntry), prober.filter(List.of(okEntry, badEntry, unreachable)));
                ProxyCheckReport report = prober.check(List.of(okEntry, badEntry, unreachable));
                assertEquals(3, report.total());
                assertEquals(1, report.usableCount());
                assertEquals(2, report.failedCount());
                assertTrue(report.valid());
                assertTrue(report.invalidChecks().isEmpty());
                assertFalse(report.failureReasons().isEmpty());
            }
        }
    }

    /**
     * HTTPS 目标走 CONNECT 隧道：只有 200 才算代理可用，其它 2xx 也须淘汰。
     *
     * @throws Exception 本地 socket 异常
     */
    @Test
    void proxyProberRequiresTunnelForHttps() throws Exception {
        ProxyProber prober = new ProxyProber("https://probe.local/search?q=s", 2000, 2);

        List<String> captured = new java.util.concurrent.CopyOnWriteArrayList<>();
        try (ServerSocket tunnel = startResponder("HTTP/1.1 200 Connection established", captured)) {
            ProxyCheck ok = prober.checkOne(IpEntry.of("127.0.0.1", tunnel.getLocalPort()));
            assertTrue(ok.usable(), "CONNECT 返回 200 应判可用");
            assertTrue(ok.valid());
            assertTrue(captured.stream().anyMatch(line -> line.startsWith("CONNECT probe.local:443")),
                    "HTTPS 目标应以 CONNECT 建隧道");
        }

        try (ServerSocket created = startResponder("HTTP/1.1 201 Created", null)) {
            ProxyCheck notTunnel = prober.checkOne(IpEntry.of("127.0.0.1", created.getLocalPort()));
            assertFalse(notTunnel.usable(), "HTTPS 目标只认 200，其它 2xx 不算建立了隧道");
            assertTrue(notTunnel.reason().contains("隧道未建立"));
        }
    }

    /**
     * SOCKS5 条目与空候选：SOCKS5 直接判不可用（带原因），空候选返回空且有效的报告。
     */
    @Test
    void proxyProberRejectsSocks5AndEmptyCandidates() {
        ProxyProber prober = new ProxyProber(null, 200, 1);

        ProxyCheck socks = prober.checkOne(IpEntry.of("1.2.3.4", 1080, "socks5"));
        assertFalse(socks.usable());
        assertTrue(socks.valid(), "不支持的协议同样要给出可排查的原因");
        assertTrue(socks.reason().contains("SOCKS5"));
        assertFalse(prober.probe(IpEntry.of("1.2.3.4", 1080, "socks5")));

        ProxyCheckReport empty = prober.check(List.of());
        assertEquals(0, empty.total());
        assertTrue(empty.valid());
        assertEquals(0, prober.check(null).total());
    }

    /**
     * 采集器解析规则：裸 host:port 视为 http，显式协议保留，注释/空行/非法行跳过。
     */
    @Test
    void proxyFetcherCollectorParsesRawLines() {
        List<IpEntry> entries = ProxyFetcherIpCollector.parse(List.of(
                "1.2.3.4:8080",
                "http://5.6.7.8:3128",
                "socks5://9.9.9.9:1080",
                " 8.8.8.8:88 ",
                "# comment line",
                "",
                "   ",
                "no-port",
                "1.2.3.4:0",
                "1.2.3.4:70000",
                "ftp://1.2.3.4:21"));

        assertEquals(4, entries.size(), "仅合法条目保留");
        assertEquals("http://1.2.3.4:8080", entries.get(0).proxyString(), "裸 host:port 视为 http");
        assertEquals("http://5.6.7.8:3128", entries.get(1).proxyString());
        assertTrue(entries.get(2).isSocks5(), "显式 socks5 协议应保留");
        assertEquals("8.8.8.8", entries.get(3).host(), "行首尾空白应被去掉");
        assertEquals(0, ProxyFetcherIpCollector.parse(null).size());
    }

    /**
     * 手动校验：抓源 → 解析 → 校验 → 写缓存，报告与缓存都可从公共 API 观测。
     */
    @Test
    void proxyFetcherCollectorManualCheckCachesUsableEntries() {
        MemoryLoader loader = new MemoryLoader();
        StubFetcher fetcher = new StubFetcher("stub", List.of("1.1.1.1:8080", "socks5://2.2.2.2:1080"));
        ProxyFetcherIpCollector collector = new ProxyFetcherIpCollector(
                "test-cache", 3_600_000L, List.of(fetcher), loader, stubProber(true));

        assertEquals(ProxyFetcherIpCollector.SPI_NAME, collector.getType());
        assertEquals(ProxyProber.DEFAULT_PROBE_URL, collector.getProbeUrl());
        assertEquals(0, collector.lastReport().total(), "尚未校验时应为空报告");

        ProxyCheckReport report = collector.checkNow();
        assertEquals(2, report.total());
        assertEquals(2, report.usableCount());
        assertTrue(report.valid());
        assertEquals(2, collector.lastReport().usableCount());

        assertEquals(2, collector.collect().size(), "校验通过后缓存应可被池读到");
        assertEquals(1, loader.writeCount);
        assertEquals(2, loader.savedLines());
        collector.shutdown();
    }

    /**
     * 一轮全部校验失败时保留既有缓存，绝不清空旧数据。
     */
    @Test
    void proxyFetcherCollectorKeepsCacheWhenAllFail() {
        MemoryLoader loader = new MemoryLoader();
        SwitchableProber prober = new SwitchableProber(true);
        ProxyFetcherIpCollector collector = new ProxyFetcherIpCollector(
                "test-cache", 3_600_000L,
                List.of(new StubFetcher("stub", List.of("1.1.1.1:8080", "2.2.2.2:8080"))),
                loader, prober);

        assertEquals(2, collector.checkNow().usableCount());
        assertEquals(2, collector.collect().size());

        prober.allow = false;
        ProxyCheckReport failed = collector.checkNow();
        assertEquals(0, failed.usableCount());
        assertEquals(2, failed.failedCount());
        assertTrue(failed.valid());
        assertEquals(2, collector.collect().size(), "全部失败时应保留既有缓存");
        assertEquals(1, loader.writeCount, "全部失败时不应重写缓存");
        collector.shutdown();
    }

    /**
     * 源返回空时保留既有缓存；手动复验任意条目只返回报告、不写缓存。
     */
    @Test
    void proxyFetcherCollectorKeepsCacheWhenSourceEmpty() {
        MemoryLoader loader = new MemoryLoader();
        StubFetcher fetcher = new StubFetcher("stub", List.of("1.1.1.1:8080", "2.2.2.2:8080"));
        ProxyFetcherIpCollector collector = new ProxyFetcherIpCollector(
                "test-cache", 3_600_000L, List.of(fetcher), loader, stubProber(true));

        assertEquals(2, collector.checkNow().usableCount());
        assertEquals(2, collector.collect().size());

        fetcher.setProxies(List.of());
        ProxyCheckReport empty = collector.checkNow();
        assertEquals(0, empty.total());
        assertTrue(empty.valid());
        assertEquals(2, collector.collect().size(), "源返回空不得清空缓存");

        ProxyCheckReport manual = collector.checkEntries(List.of(IpEntry.of("9.9.9.9", 8080)));
        assertEquals(1, manual.total());
        assertEquals(1, manual.usableCount());
        assertEquals(2, collector.collect().size(), "手动复验不得改写缓存");
        assertEquals(1, loader.writeCount);
        collector.shutdown();
    }

    /**
     * 缓存写入失败时保持旧缓存，不因持久化故障丢数据。
     */
    @Test
    void proxyFetcherCollectorKeepsCacheWhenWriteFails() {
        MemoryLoader loader = new MemoryLoader();
        StubFetcher fetcher = new StubFetcher("stub", List.of("1.1.1.1:8080", "2.2.2.2:8080"));
        ProxyFetcherIpCollector collector = new ProxyFetcherIpCollector(
                "test-cache", 3_600_000L, List.of(fetcher), loader, stubProber(true));

        assertEquals(2, collector.checkNow().usableCount());
        assertEquals(2, collector.collect().size());

        loader.fail = true;
        fetcher.setProxies(List.of("1.1.1.1:8080", "2.2.2.2:8080", "3.3.3.3:8080"));
        ProxyCheckReport report = collector.checkNow();
        assertEquals(3, report.usableCount());
        assertEquals(2, collector.collect().size(), "写缓存失败时不得丢失旧缓存");
        collector.shutdown();
    }

    /**
     * HTTP 轮换拦截器：借出条目写入请求代理，成功后按健康归还。
     *
     * @throws Exception 拦截器链异常
     */
    @Test
    void ipPoolHttpInterceptorAppliesProxyAndReturnsEntry() throws Exception {
        IpEntry entry = IpEntry.of("1.2.3.4", 8080);
        try (IpPool pool = new IpPool(List.of(entry))) {
            ClientRequest request = ClientRequest.of("http://example.com/");
            ClientResponse response = new ClientResponse();
            response.setStatusCode(200);

            ClientResponse result = new IpPoolHttpInterceptor(pool)
                    .intercept(chainOf(request, response), request);

            assertEquals(200, result.getStatusCode());
            assertEquals("1.2.3.4", request.getProxyHost());
            assertEquals(8080, request.getProxyPort());
            assertEquals(1, pool.healthySize(), "成功响应应把条目按健康归还");
        }

        ClientRequest noPoolRequest = ClientRequest.of("http://example.com/");
        ClientResponse response = new ClientResponse();
        response.setStatusCode(200);
        new IpPoolHttpInterceptor(null).intercept(chainOf(noPoolRequest, response), noPoolRequest);
        assertNull(noPoolRequest.getProxyHost(), "无池时应按原样发出请求");

        try (IpPool empty = new IpPool(List.of())) {
            ClientRequest request = ClientRequest.of("http://example.com/");
            new IpPoolHttpInterceptor(empty).intercept(chainOf(request, response), request);
            assertNull(request.getProxyHost(), "池空时不得阻断请求");
        }
    }

    /**
     * HTTP 轮换拦截器：失败响应按 maxFails 剔除条目。
     *
     * @throws Exception 拦截器链异常
     */
    @Test
    void ipPoolHttpInterceptorEvictsFailingEntry() throws Exception {
        IpEntry entry = IpEntry.of("1.2.3.4", 8080);
        try (IpPool pool = new IpPool(List.of(entry), IpPool.Strategy.ROUND_ROBIN, 1)) {
            ClientResponse failure = new ClientResponse();
            failure.setStatusCode(502);

            ClientRequest request = ClientRequest.of("http://example.com/");
            new IpPoolHttpInterceptor(pool).intercept(chainOf(request, failure), request);

            assertEquals("1.2.3.4", request.getProxyHost(), "失败请求同样应写入代理");
            assertEquals(0, pool.size(), "失败累计达阈值后条目应被剔除");
            assertFalse(pool.isAvailable());
        }
    }

    /**
     * 链式构造：未配置采集器时不启动自动维护（避免空任务空转）。
     */
    @Test
    void builderWithoutCollectorDoesNotAutoMaintain() {
        try (IpPool pool = IpPool.builder()
                .entries(List.of(IpEntry.of("1.1.1.1", 8080)))
                .prober(stubProber(true))
                .build()) {
            assertTrue(pool.isVerifyEnabled());
            assertFalse(pool.isAutoMaintained(), "无采集器时不应启动自动维护");
            assertEquals(1, pool.size());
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

    /**
     * 启动本地假代理：读一次请求头后按固定状态行回应，循环接受直到关闭。
     *
     * @param responseLine 状态行
     * @param captured     可选的请求首行采集容器（null 表示不采集）
     * @return 已在监听的服务端 socket
     * @throws Exception 绑定端口失败
     */
    private static ServerSocket startResponder(String responseLine, List<String> captured) throws Exception {
        ServerSocket server = new ServerSocket(0);
        Thread t = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket socket = server.accept()) {
                    socket.setSoTimeout(4000);
                    byte[] buf = new byte[1024];
                    int n = socket.getInputStream().read(buf);
                    if (captured != null && n > 0) {
                        String head = new String(buf, 0, n, StandardCharsets.US_ASCII);
                        captured.add(head.lines().findFirst().orElse(""));
                    }
                    socket.getOutputStream().write((responseLine + "\r\n\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
                    socket.getOutputStream().flush();
                } catch (Exception ignored) {
                    // 关闭时忽略
                }
            }
        }, "fake-proxy-responder");
        t.setDaemon(true);
        t.start();
        return server;
    }

    /**
     * 构造只放行到 {@code proceed} 的拦截器链。
     *
     * @param request  当前请求
     * @param response 固定响应
     * @return 拦截器链
     */
    private static HttpInterceptor.Chain chainOf(ClientRequest request, ClientResponse response) {
        return new HttpInterceptor.Chain() {
            @Override
            public ClientRequest request() {
                return request;
            }

            @Override
            public ClientResponse proceed(ClientRequest req) {
                return response;
            }
        };
    }

    /**
     * 内存版持久化实现：记录写入次数与行数，可模拟写入失败。
     */
    private static final class MemoryLoader implements ConfigSaveOrLoader {

        private final Map<String, byte[]> store = new LinkedHashMap<>();

        private boolean fail;

        private int writeCount;

        @Override
        public ConfigSaveResult saveBytes(String key, byte[] content) {
            writeCount++;
            if (fail) {
                return ConfigSaveResult.builder().success(false).key(key).message("磁盘不可写").build();
            }
            store.put(key, content.clone());
            return ConfigSaveResult.builder().success(true).key(key).size(content.length).build();
        }

        @Override
        public Optional<byte[]> loadBytes(String key) {
            return Optional.ofNullable(store.get(key));
        }

        @Override
        public boolean delete(String key) {
            return store.remove(key) != null;
        }

        /**
         * 已写入缓存的行数（取条目最多的一份）。
         *
         * @return 行数
         */
        int savedLines() {
            return store.values().stream()
                    .mapToInt(bytes -> (int) new String(bytes, StandardCharsets.UTF_8)
                            .lines().filter(line -> !line.isBlank()).count())
                    .max()
                    .orElse(0);
        }
    }

    /**
     * 可换内容的抓取器桩。
     */
    private static final class StubFetcher implements ProxyFetcher {

        private final String name;

        private volatile List<String> proxies;

        StubFetcher(String name, List<String> proxies) {
            this.name = name;
            this.proxies = proxies;
        }

        @Override
        public List<String> fetchProxies() {
            return proxies;
        }

        @Override
        public String getSourceName() {
            return name;
        }

        void setProxies(List<String> proxies) {
            this.proxies = proxies;
        }
    }

    /**
     * 可切换放行结果的校验桩（同一条目可先可用后淘汰）。
     */
    private static final class SwitchableProber extends ProxyProber {

        private volatile boolean allow;

        SwitchableProber(boolean allow) {
            super(ProxyProber.DEFAULT_PROBE_URL, 50, 1);
            this.allow = allow;
        }

        @Override
        public ProxyCheckReport check(List<IpEntry> candidates) {
            List<ProxyCheck> checks = new ArrayList<>();
            if (candidates != null) {
                for (IpEntry e : candidates) {
                    checks.add(allow
                            ? ProxyCheck.ok(e, 1L, 2L, "HTTP/1.1 200 Connection established")
                            : ProxyCheck.failed(e, 2L, "读/连超时"));
                }
            }
            return ProxyCheckReport.of(getProbeUrl(), checks, 2L);
        }
    }
}
