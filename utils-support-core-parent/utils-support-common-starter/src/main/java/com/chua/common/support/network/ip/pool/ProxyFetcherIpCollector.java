package com.chua.common.support.network.ip.pool;

import com.chua.common.support.config.loader.ConfigSaveOrLoader;
import com.chua.common.support.config.loader.ConfigSaveResult;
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
 * 基于 {@link ProxyFetcher} SPI 的默认 IP 采集器：定时抓取免费代理源，真实探测可用性后
 * 经 {@link ConfigSaveOrLoader} 持久化缓存。
 *
 * <p>与 {@link IpCollector} 接口同包，由同包解析自动发现，无需额外 SPI 索引；宿主装了
 * {@link ProxyFetcher} 实现（免费名单源）即有数据，没装则按「无可用源」降级为空池。</p>
 *
 * <p><b>数据链路：</b>{@code ProxyFetcher SPI} → 聚合抓取 → 解析为 {@link IpEntry} →
 * {@link #prober 真实探测}（只有能转发请求的条目才入池）→
 * {@link ConfigSaveOrLoader#saveBytes(String, byte[])} 落盘 → 常驻内存。
 * {@link #collect()} 只读缓存（毫秒级返回），抓取与探测在后台调度线程进行，
 * 不阻塞 {@link IpPool} 的借还与刷新。</p>
 *
 * <p><b>持久化口径：</b></p>
 * <ul>
 *   <li>缓存内容每行一条 {@code protocol://host:port}（裸 {@code host:port} 视为 http），
 *       存储实现自带原子写与路径逃逸检查，进程重启后首个 {@link #collect()} 直接回填；</li>
 *   <li>存储实现经 {@link ConfigSaveOrLoader} SPI 按优先级选取：{@code FileConfigSaveOrLoader}
 *       标 {@code @SpiDefault}，无更高优先级实现时自动回落本地文件，调用方无需判空；</li>
 *   <li>抓取返回空、或探测后全部不可用时<b>不覆盖</b>既有缓存（防空结果/一轮坏数据毒化好缓存）；</li>
 *   <li>单条非法行（缺端口、端口越界、非 http/socks5 协议、非法 IPv4）跳过，不影响其余条目。</li>
 * </ul>
 *
 * <p><b>可用性口径：</b>免费名单里绝大多数条目已失效，解析后必须经 {@link ProxyProber}
 * 真实验证，只有能转发请求的条目才会写入缓存——保证 {@code IpPool.borrow()} 不会取到坏地址。</p>
 *
 * <p>实现类构造无副作用（SPI 契约）：调度线程在首次 {@link #collect()} 时惰性启动，
 * 线程为 daemon；显式 {@link #shutdown()} 停止调度。</p>
 *
 * @author CH
 * @since 4.0.0.51
 * @see IpCollector
 * @see ProxyFetcher
 * @see ProxyProber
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
     * 可用性探测（真实转发验证，只有通过的条目才入池）。
     */
    private final ProxyProber prober;

    /**
     * 调度是否已启动。
     */
    private final AtomicBoolean started = new AtomicBoolean();

    /**
     * 常驻缓存（不可变视图，替换式更新）。
     */
    private volatile List<IpEntry> cache = List.of();

    /**
     * 最近一次校验报告（自动/手动共用，供外部查看过程）。
     */
    private volatile ProxyCheckReport lastReport;

    /**
     * 后台调度线程。
     */
    private ScheduledExecutorService scheduler;

    /**
     * SPI 无参构造：默认缓存键 + 默认刷新间隔 + 聚合全部 {@link ProxyFetcher} 实现
     * + {@link ConfigSaveOrLoader} SPI 默认实现（本地文件）。
     */
    public ProxyFetcherIpCollector() {
        this(DEFAULT_CACHE_KEY, DEFAULT_REFRESH_MILLIS, resolveFetchers(), null);
    }

    /**
     * 四参构造（测试与宿主装配用，探测器走默认实现）。
     *
     * @param cacheKey             缓存键（{@link ConfigSaveOrLoader} 相对路径），null 时回落默认键
     * @param refreshIntervalMillis 刷新间隔（毫秒），{@code <= 0} 时回落默认 10 分钟
     * @param fetchers             抓取器清单，null 视为无抓取器（纯缓存模式）
     * @param loader               持久化实现，null 时按 SPI 优先级解析（默认实现即本地文件）
     */
    public ProxyFetcherIpCollector(String cacheKey, long refreshIntervalMillis,
                                   List<ProxyFetcher> fetchers, ConfigSaveOrLoader loader) {
        this(cacheKey, refreshIntervalMillis, fetchers, loader, new ProxyProber());
    }

    /**
     * 全参构造（含可用性探测器，测试可注入自定义探测）。
     *
     * @param cacheKey             缓存键（{@link ConfigSaveOrLoader} 相对路径），null 时回落默认键
     * @param refreshIntervalMillis 刷新间隔（毫秒），{@code <= 0} 时回落默认 10 分钟
     * @param fetchers             抓取器清单，null 视为无抓取器（纯缓存模式）
     * @param loader               持久化实现，null 时按 SPI 优先级解析（默认实现即本地文件）
     * @param prober               可用性探测器，null 时回落默认探测（真实转发验证）
     */
    public ProxyFetcherIpCollector(String cacheKey, long refreshIntervalMillis,
                                   List<ProxyFetcher> fetchers, ConfigSaveOrLoader loader,
                                   ProxyProber prober) {
        this.cacheKey = cacheKey != null ? cacheKey : DEFAULT_CACHE_KEY;
        this.refreshIntervalMillis = refreshIntervalMillis > 0 ? refreshIntervalMillis : DEFAULT_REFRESH_MILLIS;
        this.fetchers = fetchers == null ? List.of() : List.copyOf(fetchers);
        this.loader = loader != null ? loader : resolveLoader();
        this.prober = prober != null ? prober : new ProxyProber();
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
            scheduler = new java.util.concurrent.ScheduledThreadPoolExecutor(1, r -> {
                Thread t = new Thread(r, "ip-pool-proxy-refresh");
                t.setDaemon(true);
                return t;
            });
            scheduler.scheduleWithFixedDelay(this::safeRefresh, refreshIntervalMillis,
                    refreshIntervalMillis, TimeUnit.MILLISECONDS);
        }
    }

    /**
     * 抓取一轮（自动校验入口，由调度/首采触发）：聚合源 → 解析 → 校验 → 落盘。
     *
     * <p>校验由 {@link #prober} 执行；同时 {@code IpPool} 侧也内置了同款校验器，
     * 采集器这边只保证「不把明显无效的写进池」，池自身仍会再校验一次。</p>
     */
    private void refresh() {
        List<String> proxies = fetchAll();
        List<IpEntry> parsed = parse(proxies);
        if (parsed.isEmpty()) {
            // 空结果不覆盖既有缓存（全部源失败与真无代理不可区分，宁可保留旧数据）
            if (!cache.isEmpty()) {
                log.debug("[ip-pool] 代理采集返回空，保留既有缓存 {} 条", cache.size());
            }
            return;
        }
        applyReport(runCheck(parsed));
    }

    /**
     * 手动校验：立即抓源 → 解析 → 校验，返回<b>完整报告</b>并同步更新池。
     *
     * <p>与自动校验共用同一套逻辑，区别只在于由调用方主动触发且结果直接返回给调用方，
     * 便于在界面/接口上展示「每个 IP 为什么通过或被淘汰」。</p>
     *
     * @return 校验报告
     */
    public ProxyCheckReport checkNow() {
        List<IpEntry> parsed = parse(fetchAll());
        if (parsed.isEmpty()) {
            ProxyCheckReport empty = ProxyCheckReport.of(prober.getProbeUrl(), List.of(), 0L);
            log.info("[ip-pool] 手动校验：源返回空，保留既有缓存 {} 条", cache.size());
            return empty;
        }
        ProxyCheckReport report = runCheck(parsed);
        applyReport(report);
        log.info("[ip-pool] 手动校验完成：{}", report.summary());
        return report;
    }

    /**
     * 手动校验指定条目（不抓源），用于复验池中已有或外部传入的 IP。
     *
     * @param candidates 待校验条目
     * @return 校验报告（不写缓存，仅返回结果）
     */
    public ProxyCheckReport checkEntries(List<IpEntry> candidates) {
        return prober.check(candidates);
    }

    /**
     * 最近一次校验报告（自动或手动），供外部查看过程快照。
     *
     * @return 最近报告，尚未校验过时为空报告
     */
    public ProxyCheckReport lastReport() {
        ProxyCheckReport r = lastReport;
        return r != null ? r : ProxyCheckReport.of(prober.getProbeUrl(), List.of(), 0L);
    }

    /**
     * 当前生效的校验地址。
     *
     * @return 校验地址
     */
    public String getProbeUrl() {
        return prober.getProbeUrl();
    }

    /**
     * 切换校验地址（下次校验生效）。
     *
     * @param url 校验地址，空时回落默认
     */
    public void setProbeUrl(String url) {
        prober.setProbeUrl(url);
        log.info("[ip-pool] 校验地址已切换为 {}", prober.getProbeUrl());
    }

    /**
     * 执行校验并记录报告。
     *
     * @param parsed 候选条目
     * @return 校验报告
     */
    private ProxyCheckReport runCheck(List<IpEntry> parsed) {
        ProxyCheckReport report = prober.check(parsed);
        lastReport = report;
        return report;
    }

    /**
     * 依据校验报告更新缓存与落盘（无可接口目时保留旧缓存）。
     *
     * @param report 校验报告
     */
    private void applyReport(ProxyCheckReport report) {
        List<IpEntry> entries = report.usableEntries();
        if (entries.isEmpty()) {
            log.debug("[ip-pool] 候选 {} 条全部校验失败，保留既有缓存 {} 条",
                    report.total(), cache.size());
            return;
        }
        ConfigSaveResult result = loader.saveBytes(cacheKey, serialize(entries));
        if (result == null || !result.isSuccess()) {
            log.warn("[ip-pool] 代理缓存写入失败: {}", result == null ? "null" : result.getMessage());
            return;
        }
        cache = List.copyOf(entries);
        log.debug("[ip-pool] 代理采集完成：{}，缓存键 {}", report.summary(), cacheKey);
    }

    /**
     * 调度任务包装：任何异常都不允许杀死 scheduleWithFixedDelay 重试链。
     */
    private void safeRefresh() {
        try {
            refresh();
        } catch (RuntimeException e) {
            log.warn("[ip-pool] 代理采集异常，保留既有缓存: {}", e.getMessage());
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
                log.debug("[ip-pool] 代理源 [{}] 抓取失败: {}", fetcher.getSourceName(), e.getMessage());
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
            log.warn("[ip-pool] 读取 IP 池缓存失败: {}", e.getMessage());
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
     * 按 SPI 优先级解析持久化实现：{@code FileConfigSaveOrLoader} 标 {@code @SpiDefault}，
     * 无更高优先级实现时自动回落本地文件，恒不返回 null。
     *
     * @return 存储实现
     */
    private static ConfigSaveOrLoader resolveLoader() {
        return ServiceProvider.of(ConfigSaveOrLoader.class).getPriority();
    }
}
