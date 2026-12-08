package com.chua.common.support.network.ip.pool;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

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
}
