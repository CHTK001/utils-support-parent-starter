package com.chua.common.support.datasearch.network.ip.pool;

import com.chua.common.support.config.loader.ConfigSaveLoadSetting;
import com.chua.common.support.config.loader.ConfigSaveOrLoader;
import com.chua.common.support.config.loader.FileConfigSaveOrLoader;
import com.chua.common.support.datasearch.network.proxy.ProxyFetcher;
import com.chua.common.support.network.ip.pool.IpCollector;
import com.chua.common.support.network.ip.pool.IpEntry;
import com.chua.common.support.spi.ServiceProvider;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ProxyFetcherIpCollector} 单元测试：解析容错、文件缓存命中、
 * 冷启动异步刷新、空结果/失败保留旧缓存、定时覆盖、shutdown。
 *
 * @author CH
 * @since 4.0.0.51
 */
class ProxyFetcherIpCollectorTest {

    /**
     * 测试用缓存键。
     */
    private static final String TEST_CACHE_KEY = "test-proxy-cache.txt";

    /**
     * 测试用短刷新间隔（毫秒）。
     */
    private static final long TEST_REFRESH_MILLIS = 120;

    @TempDir
    Path tempDir;

    /**
     * 测试用存储实现（根目录指向临时目录）。
     */
    private FileConfigSaveOrLoader loader;

    /**
     * 当前采集器。
     */
    private ProxyFetcherIpCollector collector;

    @BeforeEach
    void setUp() {
        loader = new FileConfigSaveOrLoader(
                ConfigSaveLoadSetting.builder().rootPath(tempDir.toString()).build());
    }

    @AfterEach
    void tearDown() {
        if (collector != null) {
            collector.shutdown();
        }
    }

    /**
     * 解析：裸 host:port 视为 http，显式协议保留，非法行跳过。
     */
    @Test
    void parseAcceptsValidLinesAndSkipsInvalid() {
        List<IpEntry> entries = ProxyFetcherIpCollector.parse(Arrays.asList(
                "1.2.3.4:8080",
                "socks5://5.6.7.8:1080",
                "http://9.10.11.12:3128",
                "gopher://13.14.15.16:70",
                "no-port",
                "999.1.1.1:99999",
                "   ",
                "# comment",
                null));

        assertEquals(3, entries.size());
        assertEquals(IpEntry.PROTOCOL_HTTP, entries.get(0).protocol());
        assertEquals("1.2.3.4", entries.get(0).host());
        assertEquals(8080, entries.get(0).port());
        assertEquals(IpEntry.PROTOCOL_SOCKS5, entries.get(1).protocol());
        assertEquals("5.6.7.8", entries.get(1).host());
        assertEquals(1080, entries.get(1).port());
        assertEquals(IpEntry.PROTOCOL_HTTP, entries.get(2).protocol());
    }

    /**
     * collect()：缓存文件已存在时直接回填，不触发抓取。
     */
    @Test
    void collectLoadsFromCacheWithoutFetching() throws Exception {
        loader.saveBytes(TEST_CACHE_KEY, "http://1.2.3.4:8080\nsocks5://5.6.7.8:1080\n"
                .getBytes(StandardCharsets.UTF_8));
        AtomicInteger fetchCount = new AtomicInteger();
        List<ProxyFetcher> fetchers = List.of(new StubFetcher(fetchCount, List.of(List.of())));

        collector = new ProxyFetcherIpCollector(TEST_CACHE_KEY, TEST_REFRESH_MILLIS, fetchers, loader);

        List<IpEntry> entries = collector.collect();
        assertEquals(2, entries.size());
        assertEquals("1.2.3.4", entries.get(0).host());
        assertEquals(0, fetchCount.get(), "缓存命中时不得发起抓取");
    }

    /**
     * collect()：冷启动（无缓存）时异步抓取并落盘。
     */
    @Test
    void coldCollectTriggersAsyncRefresh() {
        List<String> source = List.of("http://1.2.3.4:8080", "socks5://5.6.7.8:1080");
        collector = new ProxyFetcherIpCollector(TEST_CACHE_KEY, 60_000,
                List.of(new StubFetcher(new AtomicInteger(), List.of(source))), loader);

        List<IpEntry> first = collector.collect();
        assertTrue(first.isEmpty(), "首采立即返回空，抓取在后台进行");

        awaitTrue(() -> !collector.collect().isEmpty(), "冷启动异步抓取应在超时前完成");
        List<IpEntry> entries = collector.collect();
        assertEquals(2, entries.size());
        assertEquals("5.6.7.8", entries.get(1).host());
        assertTrue(Files.isRegularFile(tempDir.resolve(TEST_CACHE_KEY)), "抓取成功后应落盘");
    }

    /**
     * 抓取返回空结果时保留旧缓存（含落盘内容不变）。
     */
    @Test
    void emptyResultKeepsExistingCache() throws Exception {
        List<List<String>> batches = List.of(
                List.of("http://1.2.3.4:8080"),
                List.of());
        AtomicInteger round = new AtomicInteger();
        List<ProxyFetcher> fetchers = List.of(new StubFetcher(round, batches));

        collector = new ProxyFetcherIpCollector(TEST_CACHE_KEY, TEST_REFRESH_MILLIS, fetchers, loader);
        awaitTrue(() -> !collector.collect().isEmpty(), "首批数据应在超时前落盘");
        byte[] before = Files.readAllBytes(tempDir.resolve(TEST_CACHE_KEY));

        awaitTrue(() -> round.get() >= 2, "第二轮抓取（空结果）应在超时前执行");

        List<IpEntry> entries = collector.collect();
        assertEquals(1, entries.size(), "空结果不得清空缓存");
        assertEquals("1.2.3.4", entries.get(0).host());
        assertEquals(0, new String(Files.readAllBytes(tempDir.resolve(TEST_CACHE_KEY)), StandardCharsets.UTF_8)
                .compareTo(new String(before, StandardCharsets.UTF_8)), "空结果不得改写落盘文件");
    }

    /**
     * 抓取器抛异常时保留旧缓存。
     */
    @Test
    void fetcherFailureKeepsExistingCache() {
        List<List<String>> batches = List.of(
                List.of("http://1.2.3.4:8080"),
                List.of());
        AtomicInteger round = new AtomicInteger();
        List<ProxyFetcher> fetchers = List.of(new StubFetcher(round, batches, 2));

        collector = new ProxyFetcherIpCollector(TEST_CACHE_KEY, TEST_REFRESH_MILLIS, fetchers, loader);
        awaitTrue(() -> !collector.collect().isEmpty(), "首批数据应在超时前落盘");
        awaitTrue(() -> round.get() >= 2, "第二轮抓取（异常）应在超时前执行");

        assertEquals(1, collector.collect().size(), "抓取异常不得清空缓存");
    }

    /**
     * 定时刷新：抓取器产出变化后，缓存与落盘内容随之覆盖。
     */
    @Test
    void scheduledRefreshOverwritesCache() throws Exception {
        List<List<String>> batches = List.of(
                List.of("http://1.2.3.4:8080"),
                List.of("http://9.9.9.9:8080"));
        AtomicInteger round = new AtomicInteger();
        List<ProxyFetcher> fetchers = List.of(new StubFetcher(round, batches));

        collector = new ProxyFetcherIpCollector(TEST_CACHE_KEY, TEST_REFRESH_MILLIS, fetchers, loader);
        awaitTrue(() -> !collector.collect().isEmpty(), "首批数据应在超时前落盘");

        awaitTrue(() -> {
            List<IpEntry> entries = collector.collect();
            return entries.size() == 1 && "9.9.9.9".equals(entries.get(0).host());
        }, "定时刷新应在超时前覆盖缓存");

        String content = new String(Files.readAllBytes(tempDir.resolve(TEST_CACHE_KEY)), StandardCharsets.UTF_8);
        assertTrue(content.contains("9.9.9.9"), "落盘文件应同步更新");
    }

    /**
     * shutdown 幂等；getType 返回 SPI 名。
     */
    @Test
    void shutdownIsIdempotentAndTypeIsRegisteredName() {
        collector = new ProxyFetcherIpCollector(TEST_CACHE_KEY, TEST_REFRESH_MILLIS, List.of(), loader);
        assertEquals(ProxyFetcherIpCollector.SPI_NAME, collector.getType());
        collector.collect(); // 启动调度
        collector.shutdown();
        collector.shutdown(); // 第二次不抛异常
    }

    /**
     * 无参构造可创建实例（SPI 契约：构造无副作用）。
     */
    @Test
    void noArgConstructorCreatesInstance() {
        ProxyFetcherIpCollector spiInstance = new ProxyFetcherIpCollector();
        assertNotNull(spiInstance);
        assertEquals(IpCollector.class, spiInstance.getClass().getInterfaces()[0]);
        spiInstance.shutdown();
    }

    /**
     * SPI 优先级解析持久化实现：{@code FileConfigSaveOrLoader} 标 {@code @SpiDefault}，
     * 无更高优先级实现时回落本地文件，{@code getPriority()} 恒不返回 null。
     */
    @Test
    void spiPriorityAlwaysResolvesFileLoader() {
        ConfigSaveOrLoader resolved = ServiceProvider.of(ConfigSaveOrLoader.class).getPriority();
        assertNotNull(resolved, "FileConfigSaveOrLoader 标 @SpiDefault 后 getPriority() 恒不返回 null");
        assertTrue(resolved instanceof FileConfigSaveOrLoader, "无更高优先级实现时应回落默认本地文件实现");
    }

    /**
     * 等待条件成立（轮询，超时抛断言错误）。
     *
     * @param condition 条件
     * @param message   超时提示
     */
    private static void awaitTrue(BooleanSupplier condition, String message) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleepQuietly(20);
        }
        assertTrue(condition.getAsBoolean(), message);
    }

    /**
     * 静默睡眠（测试用）。
     *
     * @param millis 毫秒
     */
    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 测试用抓取器：按轮次返回预设数据（最后一轮数据固定重复），可计数调用；
     * {@code failFromRound > 0} 时从该轮起抛异常（验证失败保留旧缓存）。
     */
    private static class StubFetcher implements ProxyFetcher {

        /**
         * 轮次计数器。
         */
        private final AtomicInteger round;

        /**
         * 各轮数据（按轮次顺序取，越界取最后一轮）。
         */
        private final List<List<String>> batches;

        /**
         * 从第几轮开始抛异常（0 = 永不抛）。
         */
        private final int failFromRound;

        /**
         * @param round   轮次计数器
         * @param batches 各轮数据
         */
        StubFetcher(AtomicInteger round, List<List<String>> batches) {
            this(round, batches, 0);
        }

        /**
         * @param round         轮次计数器
         * @param batches       各轮数据
         * @param failFromRound 从第几轮起抛异常
         */
        StubFetcher(AtomicInteger round, List<List<String>> batches, int failFromRound) {
            this.round = round;
            this.batches = batches;
            this.failFromRound = failFromRound;
        }

        @Override
        public List<String> fetchProxies() {
            int current = round.incrementAndGet();
            if (failFromRound > 0 && current >= failFromRound) {
                throw new IllegalStateException("source down");
            }
            int idx = Math.min(current - 1, batches.size() - 1);
            return batches.get(idx);
        }

        @Override
        public String getSourceName() {
            return "stub";
        }
    }
}
