package com.chua.common.support.datasearch.network.ip.pool;

import com.chua.common.support.config.loader.ConfigSaveLoadSetting;
import com.chua.common.support.config.loader.ConfigSaveOrLoader;
import com.chua.common.support.config.loader.ConfigSaveResult;
import com.chua.common.support.config.loader.FileConfigSaveOrLoader;
import com.chua.common.support.datasearch.network.proxy.ProxyFetcher;
import com.chua.common.support.network.ip.pool.IpCollector;
import com.chua.common.support.network.ip.pool.IpEntry;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 基于 datasearch 代理抓取 SPI 的 IP 采集器：定时抓取代理列表并经
 * {@link ConfigSaveOrLoader} 持久化缓存。
 *
 * <p>数据链路：{@code ProxyFetcher SPI} → 聚合抓取 → 解析为 {@link IpEntry} →
 * {@link ConfigSaveOrLoader#saveBytes(String, byte[])} 落盘 → 常驻内存。
 * {@link #collect()} 只读缓存（毫秒级返回），抓取在后台调度线程进行，
 * 不阻塞 {@link com.chua.common.support.network.ip.pool.IpPool} 的借还与刷新。</p>
 *
 * <p><b>持久化口径：</b></p>
 * <ul>
 *   <li>缓存内容每行一条 {@code protocol://host:port}（裸 {@code host:port} 视为 http），
 *       存储实现自带原子写与路径逃逸检查，进程重启后首个 {@link #collect()} 直接回填；</li>
 *   <li>存储实现经 {@link ConfigSaveOrLoader} SPI 按优先级选取（{@code file} 实现
 *       {@code order=100} 为默认），无注册实现时回落本地文件；</li>
 *   <li>抓取返回空或全部失败时<b>不覆盖</b>既有缓存（防空结果毒化好缓存）；</li>
 *   <li>单条非法行（缺端口、端口越界、非 http/socks5 协议）跳过，不影响其余条目。</li>
 * </ul>
 *
 * <p>实现类构造无副作用（SPI 契约）：调度线程在首次 {@link #collect()} 时惰性启动，
 * 线程为 daemon；显式 {@link #shutdown()} 停止调度。</p>
 *
 * @author CH
 * @since 4.0.0.51
 * @see IpCollector
 * @see ProxyFetcher
 * @see ConfigSaveOrLoader
 */
@Slf4j
@Spi(ProxyFetcherIpCollector.SPI_NAME)
public final class ProxyFetcherIpCollector implements IpCollector {

    /**
     * SPI 注册名。
     */
    public static final String SPI_NAME = "proxy-fetcher";

    /**
     * 默认刷新间隔（分钟）。
     */
    private static final long DEFAULT_REFRESH_MINUTES = 10;

    /**
     * 默认刷新间隔（毫秒）。
     */
    private static final long DEFAULT_REFRESH_MILLIS = DEFAULT_REFRESH_MINUTES * 60_000L;

    /**
     * 默认缓存键（{@link ConfigSaveOrLoader} 相对路径）。
     */
    private static final String DEFAULT_CACHE_KEY = "ip-pool/proxy-cache.txt";

    /**
     * 缓存键。
     */
    private final String cacheKey;

    /**
     * 刷新间隔（毫秒）。
     */
    private final long refreshIntervalMillis;

    /**
     * 抓取器清单（构造时快照）。
     */
    private final List<ProxyFetcher> fetchers;

    /**
     * 持久化实现（构造时快照）。
     */
    private final ConfigSaveOrLoader loader;

    /**
     * 调度是否已启动。
     */
    private final AtomicBoolean started = new AtomicBoolean();

    /**
     * 常驻缓存（不可变视图，替换式更新）。
     */
    private volatile List<IpEntry> cache = List.of();

    /**
     * 后台调度线程。
     */
    private ScheduledExecutorService scheduler;

    /**
     * SPI 无参构造：默认缓存键 + 默认刷新间隔 + 聚合全部 {@link ProxyFetcher} 实现
     * + 优先 {@link ConfigSaveOrLoader} SPI（无注册实现回落本地文件）。
     */
    public ProxyFetcherIpCollector() {
        this(DEFAULT_CACHE_KEY, DEFAULT_REFRESH_MILLIS, resolveFetchers(), null);
    }

    /**
     * 全参构造（测试与宿主装配用）。
     *
     * @param cacheKey             缓存键（{@link ConfigSaveOrLoader} 相对路径），null 时回落默认键
     * @param refreshIntervalMillis 刷新间隔（毫秒），{@code <= 0} 时回落默认 10 分钟
     * @param fetchers             抓取器清单，null 视为无抓取器（纯缓存模式）
     * @param loader               持久化实现，null 时按 SPI 优先级解析（无注册回落本地文件）
     */
    public ProxyFetcherIpCollector(String cacheKey, long refreshIntervalMillis,
                                   List<ProxyFetcher> fetchers, ConfigSaveOrLoader loader) {
        this.cacheKey = cacheKey != null ? cacheKey : DEFAULT_CACHE_KEY;
        this.refreshIntervalMillis = refreshIntervalMillis > 0 ? refreshIntervalMillis : DEFAULT_REFRESH_MILLIS;
        this.fetchers = fetchers == null ? List.of() : List.copyOf(fetchers);
        this.loader = loader != null ? loader : resolveLoader();
    }

    @Override
    public List<IpEntry> collect() {
        ensureStarted();
        if (cache.isEmpty()) {
            loadFromLoader();
        }
        if (cache.isEmpty()) {
            // 首采：异步触发一次抓取，不阻塞调用方
            scheduler.execute(this::safeRefresh);
        }
        return cache;
    }

    @Override
    public String getType() {
        return SPI_NAME;
    }

    /**
     * 停止后台调度（幂等）。
     */
    public void shutdown() {
        ScheduledExecutorService s = this.scheduler;
        if (s != null) {
            s.shutdownNow();
        }
    }

    /**
     * 首次调用时启动调度：daemon 单线程，按间隔重复抓取刷新缓存。
     */
    private void ensureStarted() {
        if (started.compareAndSet(false, true)) {
            scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "ip-pool-proxy-refresh");
                t.setDaemon(true);
                return t;
            });
            scheduler.scheduleWithFixedDelay(this::safeRefresh, refreshIntervalMillis,
                    refreshIntervalMillis, TimeUnit.MILLISECONDS);
        }
    }

    /**
     * 抓取一轮：聚合全部抓取器 → 解析 → 落盘 → 更新内存；失败保留旧缓存。
     */
    private void refresh() {
        List<String> proxies = fetchAll();
        List<IpEntry> entries = parse(proxies);
        if (entries.isEmpty()) {
            // 空结果不覆盖既有缓存（全部源失败与真无代理不可区分，宁可保留旧数据）
            if (!cache.isEmpty()) {
                log.debug("[datasearch] 代理采集返回空，保留既有缓存 {} 条", cache.size());
            }
            return;
        }
        ConfigSaveResult result = loader.saveBytes(cacheKey, serialize(entries));
        if (result == null || !result.isSuccess()) {
            log.warn("[datasearch] 代理缓存写入失败: {}", result == null ? "null" : result.getMessage());
            return;
        }
        cache = List.copyOf(entries);
        log.debug("[datasearch] 代理采集完成：{} 条，缓存键 {}", entries.size(), cacheKey);
    }

    /**
     * 调度任务包装：任何异常都不允许杀死 scheduleWithFixedDelay 重试链。
     */
    private void safeRefresh() {
        try {
            refresh();
        } catch (RuntimeException e) {
            log.warn("[datasearch] 代理采集异常，保留既有缓存: {}", e.getMessage());
        }
    }

    /**
     * 聚合全部抓取器的产出（单个失败不影响其余）。
     *
     * @return 代理地址字符串列表
     */
    private List<String> fetchAll() {
        List<String> result = new ArrayList<>();
        for (ProxyFetcher fetcher : fetchers) {
            try {
                List<String> proxies = fetcher.fetchProxies();
                if (proxies != null) {
                    result.addAll(proxies);
                }
            } catch (RuntimeException e) {
                log.debug("[datasearch] 代理源 [{}] 抓取失败: {}", fetcher.getSourceName(), e.getMessage());
            }
        }
        return result;
    }

    /**
     * 从持久化实现回填内存（无缓存或读取失败时保持空缓存）。
     */
    private void loadFromLoader() {
        try {
            Optional<byte[]> bytes = loader.loadBytes(cacheKey);
            if (bytes.isEmpty()) {
                return;
            }
            String text = new String(bytes.get(), StandardCharsets.UTF_8);
            List<String> lines = text.lines().toList();
            this.cache = parse(lines);
        } catch (RuntimeException e) {
            log.warn("[datasearch] 读取 IP 池缓存失败: {}", e.getMessage());
        }
    }

    /**
     * 解析代理地址字符串为条目：裸 {@code host:port} 视为 http，
     * {@code protocol://host:port} 显式协议；非法行跳过。
     *
     * @param lines 原始行（抓取器产出或缓存行）
     * @return 条目列表
     */
    static List<IpEntry> parse(List<String> lines) {
        List<IpEntry> entries = new ArrayList<>();
        if (lines == null) {
            return entries;
        }
        for (String line : lines) {
            if (line == null) {
                continue;
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            String protocol = IpEntry.PROTOCOL_HTTP;
            String hostPort = trimmed;
            int schemeIdx = trimmed.indexOf("://");
            if (schemeIdx > 0) {
                protocol = trimmed.substring(0, schemeIdx);
                hostPort = trimmed.substring(schemeIdx + 3);
            }
            if (!IpEntry.PROTOCOL_HTTP.equalsIgnoreCase(protocol)
                    && !IpEntry.PROTOCOL_SOCKS5.equalsIgnoreCase(protocol)) {
                continue;
            }
            int colon = hostPort.lastIndexOf(':');
            if (colon <= 0) {
                continue;
            }
            String host = hostPort.substring(0, colon).trim();
            String portText = hostPort.substring(colon + 1).trim();
            int port;
            try {
                port = Integer.parseInt(portText);
            } catch (NumberFormatException e) {
                continue;
            }
            try {
                entries.add(IpEntry.of(host, port, protocol));
            } catch (IllegalArgumentException e) {
                // host 空 / 端口越界：跳过该条目
            }
        }
        return entries;
    }

    /**
     * 条目序列化为缓存字节（每行 {@code protocol://host:port}，UTF-8）。
     *
     * @param entries 条目
     * @return 缓存字节
     */
    private static byte[] serialize(List<IpEntry> entries) {
        List<String> lines = new ArrayList<>(entries.size());
        for (IpEntry entry : entries) {
            lines.add(entry.proxyString());
        }
        return String.join("\n", lines).getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 解析 SPI 注册的抓取器清单。
     *
     * @return 抓取器列表，未注册时为空
     */
    private static List<ProxyFetcher> resolveFetchers() {
        return new ArrayList<>(ServiceProvider.of(ProxyFetcher.class).list().values());
    }

    /**
     * 按优先级解析持久化实现：无 SPI 注册时回落本地文件实现。
     *
     * @return 存储实现，不会返回 null
     */
    private static ConfigSaveOrLoader resolveLoader() {
        ConfigSaveOrLoader loader = ServiceProvider.of(ConfigSaveOrLoader.class).getPriority();
        return loader != null ? loader : new FileConfigSaveOrLoader();
    }
}
