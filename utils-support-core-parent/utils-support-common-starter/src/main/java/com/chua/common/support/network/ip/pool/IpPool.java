package com.chua.common.support.network.ip.pool;

import com.chua.common.support.spi.ServiceProvider;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.lang.ref.WeakReference;

/**
 * IP 池：管理一批可用的出口 IP（代理地址），按轮换策略借出与归还。
 *
 * <p>条目来源二选一：</p>
 * <ul>
 *   <li><b>SPI 聚合</b> — {@link #create()} 读取全部 {@link IpCollector} 实现
 *       （含默认空采集器 {@link IpCollector#NONE}），把各采集器产出的条目合并去重；</li>
 *   <li><b>手工注入</b> — {@link #create(List)} 直接注入条目清单，不经过 SPI。</li>
 * </ul>
 *
 * <p><b>借还语义：</b></p>
 * <ul>
 *   <li>{@link #borrow()} 按 {@link Strategy#ROUND_ROBIN}（默认，等权轮转）或
 *       {@link Strategy#WEIGHTED}（按条目 {@code weight} 平滑加权轮转）取一个健康条目，
 *       池空或全部不健康时返回 null（调用方按「无可用 IP」处理，不得伪造）；</li>
 *   <li>{@link #release(IpEntry, boolean)} 归还：健康条目回池并清零失败计数；
 *       不健康条目失败计数 +1，达到 {@code maxFails}（默认 3）后剔除出池；</li>
 *   <li>{@link #refresh()} 重新采集：合并各采集器当前产出，<b>保留</b>池中健康条目
 *       （避免刷新窗口空池），已剔除条目不再复活。</li>
 * </ul>
 *
 * <p><b>自动维护（仅 SPI 聚合池）：</b> {@link #create()} 系列静态工厂创建的池
 * 默认启用自动维护——共享守护线程按固定周期（默认 {@value #DEFAULT_MAINTAIN_INTERVAL_MILLIS} 毫秒）
 * 执行一轮 {@link #maintain()}：</p>
 * <ul>
 *   <li><b>固定重新查询</b>：每轮调用 {@link #refresh()} 重新向采集器要数据；</li>
 *   <li><b>定时删除无用数据</b>：连续 {@code staleRounds}（默认 {@value #DEFAULT_STALE_ROUNDS}）轮
 *       未被任何采集器再提供的条目视为源已下架，剔除出池；重新被提供后计数归零；
 *       不健康且失败计数达 {@code maxFails} 的死条目同样剔除；配置 {@code idleTtlMillis > 0} 时，
 *       长期（超过空闲 TTL）未被借出的条目一并剔除（默认 0 = 不按空闲剔除）。</li>
 * </ul>
 * <p>手工注入构造器创建的池<b>不启用</b>自动维护（无采集器可重查），{@link #maintain()}
 * 对手工池与已关闭的池是空操作，不会误删注入数据。</p>
 *
 * <p><b>线程模型：</b> 自动维护用进程内单例守护调度器 + 弱引用注册表实现——池 {@code close()}
 * 或被 GC 后任务自动注销，不随池数量增长线程数。</p>
 *
 * <p><b>使用示例：</b></p>
 * <pre>{@code
 * // SPI 聚合：自动装载全部 IpCollector 实现（含默认空采集器），并自动维护
 * try (IpPool pool = IpPool.create()) {
 *     IpEntry ip = pool.borrow();
 *     if (ip == null) {
 *         throw new IllegalStateException("无可用出口 IP");
 *     }
 *     try {
 *         // 用 ip.proxyString() 作为代理地址发请求
 *     } finally {
 *         pool.release(ip, true);  // 失败传 false，累计剔除
 *     }
 * }
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 * @see IpCollector
 * @see IpEntry
 */
public final class IpPool implements AutoCloseable {

    /**
     * 轮换策略。
     */
    public enum Strategy {
        /**
         * 等权轮转：游标依次取下一个健康条目。
         */
        ROUND_ROBIN,
        /**
         * 平滑加权轮转：按条目 {@code weight} 用平滑加权轮询（SWRR），权重越大被选中越频繁。
         */
        WEIGHTED
    }

    /**
     * 自动维护默认周期（毫秒）：10 分钟。
     */
    public static final long DEFAULT_MAINTAIN_INTERVAL_MILLIS = 600_000L;

    /**
     * 自动维护默认陈旧轮数阈值：连续 3 轮采集未再提供即剔除。
     */
    public static final int DEFAULT_STALE_ROUNDS = 3;

    /**
     * 自动维护默认空闲 TTL（毫秒）：0 表示不按空闲剔除。
     */
    public static final long DEFAULT_IDLE_TTL_MILLIS = 0L;

    /**
     * 自动维护配置（不可变）。
     *
     * @param enabled        是否启用自动维护
     * @param intervalMillis 维护周期（毫秒）
     * @param idleTtlMillis  空闲剔除 TTL（毫秒），0 表示不按空闲剔除
     * @param staleRounds    陈旧轮数阈值
     */
    private record Maintenance(boolean enabled, long intervalMillis, long idleTtlMillis, int staleRounds) {
    }

    /**
     * 池内条目：IP 条目 + 健康状态 + 失败计数 + 维护元数据。
     *
     * @param entry        IP 条目
     * @param healthy      是否健康
     * @param failCount    连续失败次数
     * @param createdAt    入池时间戳（毫秒）
     * @param lastBorrowAt 最近一次借出时间戳（毫秒），0 表示从未借出
     * @param missedRounds 连续未被采集器提供的轮数
     */
    private record PooledEntry(IpEntry entry, boolean healthy, int failCount, long createdAt,
                               long lastBorrowAt, int missedRounds) {

        /**
         * 生成不健康副本（失败计数 +1）。
         *
         * @return 新副本
         */
        PooledEntry failed() {
            return new PooledEntry(entry, false, failCount + 1, createdAt, lastBorrowAt, missedRounds);
        }

        /**
         * 生成更新借出时间的副本。
         *
         * @param timestamp 借出时间戳（毫秒）
         * @return 新副本
         */
        PooledEntry withLastBorrowAt(long timestamp) {
            return new PooledEntry(entry, healthy, failCount, createdAt, timestamp, missedRounds);
        }

        /**
         * 生成更新陈旧轮数的副本。
         *
         * @param rounds 陈旧轮数
         * @return 新副本
         */
        PooledEntry withMissedRounds(int rounds) {
            return new PooledEntry(entry, healthy, failCount, createdAt, lastBorrowAt, rounds);
        }
    }

    /**
     * 条目清单（按 key 去重，保持插入顺序）。
     */
    private final Map<String, PooledEntry> entries = new LinkedHashMap<>();

    /**
     * 轮转游标（ROUND_ROBIN 用）。
     */
    private final AtomicInteger cursor = new AtomicInteger();

    /**
     * 平滑加权轮询的当前权重（WEIGHTED 用，按条目 key 保存）。
     */
    private final Map<String, Double> currentWeights = new LinkedHashMap<>();

    /**
     * 轮换策略。
     */
    private final Strategy strategy;

    /**
     * 连续失败达到该次数即剔除。
     */
    private final int maxFails;

    /**
     * 自动维护配置，null 表示未启用（手工池）。
     */
    private Maintenance maintenance;

    /**
     * SPI 采集器清单（手工注入时为空）。
     */
    private List<IpCollector> collectors;

    /**
     * 可用性校验器（null 表示不校验，直接信任采集结果）。
     */
    private ProxyProber prober;

    /**
     * 最近一次校验报告（启用校验器且执行过刷新时非空）。
     */
    private volatile ProxyCheckReport lastReport;

    /**
     * 最近一轮采集实际提供的条目 key 集合（维护清扫的判定依据）。
     */
    private Set<String> lastCollectedKeys = Set.of();

    /**
     * 本池的维护任务句柄（未启用自动维护时为 null）。
     */
    private ScheduledFuture<?> task;

    /**
     * 进程内共享的守护调度器：所有池共用一个线程，避免池数量增长线程数。
     */
    private static final ScheduledExecutorService SCHEDULER = new java.util.concurrent.ScheduledThreadPoolExecutor(1, r -> {
        Thread thread = new Thread(r, "ip-pool-maintenance");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * 池 → 维护任务注册表（弱键）：池关闭或被 GC 后条目自动消失。
     */
    private static final Map<IpPool, ScheduledFuture<?>> TASKS = new java.util.WeakHashMap<>();

    /**
     * 注册表锁。
     */
    private static final Object TASK_LOCK = new Object();

    /**
     * 手工注入模式构造（不启用自动维护）。
     *
     * @param entries 初始条目，允许为空
     * @param strategy 轮换策略，为 null 时回落 {@link Strategy#ROUND_ROBIN}
     * @param maxFails 连续失败剔除阈值，{@code <= 0} 时回落 3
     */
    public IpPool(List<IpEntry> entries, Strategy strategy, int maxFails) {
        this(entries, strategy, maxFails, null, false, 0L, 0L, 0);
    }

    /**
     * 手工注入模式构造（默认 ROUND_ROBIN、maxFails=3）。
     *
     * @param entries 初始条目，允许为空
     */
    public IpPool(List<IpEntry> entries) {
        this(entries, null, 0);
    }

    /**
     * 全参构造：手工注入或带采集器注入，并可选启用自动维护。
     *
     * @param entries 初始条目，允许为空
     * @param strategy 轮换策略，为 null 时回落 {@link Strategy#ROUND_ROBIN}
     * @param maxFails 连续失败剔除阈值，{@code <= 0} 时回落 3
     * @param collectors 采集器清单，null/空表示手工池（不重查、不自动维护）
     * @param autoMaintain true 时按 intervalMillis 周期自动执行 {@link #maintain()}
     * @param intervalMillis 自动维护周期（毫秒），{@code <= 0} 时回落
     *                       {@link #DEFAULT_MAINTAIN_INTERVAL_MILLIS}
     * @param idleTtlMillis 空闲剔除 TTL（毫秒），0 表示不按空闲剔除
     * @param staleRounds 陈旧轮数阈值，{@code <= 0} 时回落 {@link #DEFAULT_STALE_ROUNDS}
     */
    public IpPool(List<IpEntry> entries, Strategy strategy, int maxFails, List<IpCollector> collectors,
                  boolean autoMaintain, long intervalMillis, long idleTtlMillis, int staleRounds) {
        this(entries, strategy, maxFails, collectors, autoMaintain, intervalMillis, idleTtlMillis, staleRounds,
                null);
    }

    /**
     * 全参构造（含可用性校验器）：手工注入或带采集器注入，并可选启用自动维护。
     *
     * <p>传入 {@code prober} 后，池在 {@code refresh()} 时会先按校验器过滤候选，
     * 只把真正能转发请求的条目入池——校验与并发度都由池内部统一管理，
     * 调用方无需自己先跑一遍校验。</p>
     *
     * @param entries 初始条目，允许为空
     * @param strategy 轮换策略，为 null 时回落 {@link Strategy#ROUND_ROBIN}
     * @param maxFails 连续失败剔除阈值，{@code <= 0} 时回落 3
     * @param collectors 采集器清单，null/空表示手工池（不重查、不自动维护）
     * @param autoMaintain true 时按 intervalMillis 周期自动执行 {@link #maintain()}
     * @param intervalMillis 自动维护周期（毫秒），{@code <= 0} 时回落
     *                       {@link #DEFAULT_MAINTAIN_INTERVAL_MILLIS}
     * @param idleTtlMillis 空闲剔除 TTL（毫秒），0 表示不按空闲剔除
     * @param staleRounds 陈旧轮数阈值，{@code <= 0} 时回落 {@link #DEFAULT_STALE_ROUNDS}
     * @param prober 可用性校验器，null 表示不校验（直接信任采集结果）
     */
    public IpPool(List<IpEntry> entries, Strategy strategy, int maxFails, List<IpCollector> collectors,
                  boolean autoMaintain, long intervalMillis, long idleTtlMillis, int staleRounds,
                  ProxyProber prober) {
        this.strategy = strategy != null ? strategy : Strategy.ROUND_ROBIN;
        this.maxFails = maxFails > 0 ? maxFails : 3;
        this.collectors = collectors != null ? List.copyOf(collectors) : List.of();
        this.prober = prober;
        if (entries != null) {
            for (IpEntry entry : entries) {
                put(entry, true, 0);
            }
        }
        if (autoMaintain && !this.collectors.isEmpty()) {
            this.maintenance = new Maintenance(true,
                    intervalMillis > 0 ? intervalMillis : DEFAULT_MAINTAIN_INTERVAL_MILLIS,
                    idleTtlMillis >= 0 ? idleTtlMillis : 0L,
                    staleRounds > 0 ? staleRounds : DEFAULT_STALE_ROUNDS);
            startAutoMaintenance();
        }
    }

    /**
     * SPI 聚合构造：装载全部 {@link IpCollector} 实现并立即采集一次，启用自动维护。
     *
     * <p>无注册实现或全部采集失败时得到空池（{@link #borrow()} 返回 null，
     * 调用方按「无可用 IP」处理）。</p>
     *
     * @param strategy 轮换策略，为 null 时回落 {@link Strategy#ROUND_ROBIN}
     * @param maxFails 连续失败剔除阈值，{@code <= 0} 时回落 3
     * @return IP 池
     */
    public static IpPool create(Strategy strategy, int maxFails) {
        return create(strategy, maxFails, null);
    }

    /**
     * SPI 聚合构造（可指定校验器）。
     *
     * <p>传入 {@code prober} 时池内会真实校验后才入池；传 null 则信任采集器结果
     * （{@code ProxyFetcherIpCollector} 自身已带校验）。</p>
     *
     * @param strategy 轮换策略
     * @param maxFails 连续失败剔除阈值
     * @param prober   校验器，null 表示不校验
     * @return IP 池
     */
    public static IpPool create(Strategy strategy, int maxFails, ProxyProber prober) {
        IpPool pool = new IpPool(null, strategy, maxFails,
                ServiceProvider.of(IpCollector.class).getNewExtensions(null),
                true, 0L, 0L, 0, prober);
        pool.refresh();
        return pool;
    }

    /**
     * SPI 聚合构造（默认 ROUND_ROBIN、maxFails=3，自动维护默认周期/阈值）。
     *
     * @return IP 池
     */
    public static IpPool create() {
        return create(null, 0);
    }

    /**
     * 按 SPI 名装载单个采集器并启用自动维护（{@code null} 或 {@link IpCollector#NONE}
     * 回落默认空采集器）。
     *
     * @param name SPI 名，为 null/空/未注册时回落默认实现
     * @param strategy 轮换策略，为 null 时回落 {@link Strategy#ROUND_ROBIN}
     * @param maxFails 连续失败剔除阈值，{@code <= 0} 时回落 3
     * @return IP 池
     */
    public static IpPool create(String name, Strategy strategy, int maxFails) {
        return create(name, strategy, maxFails, 0L, 0L, 0);
    }

    /**
     * 按 SPI 名装载单个采集器并自定义自动维护参数。
     *
     * @param name SPI 名，为 null/空/未注册时回落默认实现
     * @param strategy 轮换策略，为 null 时回落 {@link Strategy#ROUND_ROBIN}
     * @param maxFails 连续失败剔除阈值，{@code <= 0} 时回落 3
     * @param intervalMillis 自动维护周期（毫秒），{@code <= 0} 时回落默认 10 分钟
     * @param idleTtlMillis 空闲剔除 TTL（毫秒），0 表示不按空闲剔除
     * @param staleRounds 陈旧轮数阈值，{@code <= 0} 时回落默认 3
     * @return IP 池
     */
    public static IpPool create(String name, Strategy strategy, int maxFails,
                                long intervalMillis, long idleTtlMillis, int staleRounds) {
        IpPool pool = new IpPool(null, strategy, maxFails, null, true, intervalMillis, idleTtlMillis, staleRounds);
        IpCollector collector = ServiceProvider.of(IpCollector.class).getExtension(name);
        pool.collectors = collector != null ? List.of(collector) : List.of();
        if (pool.maintenance == null && !pool.collectors.isEmpty()) {
            pool.maintenance = new Maintenance(true,
                    intervalMillis > 0 ? intervalMillis : DEFAULT_MAINTAIN_INTERVAL_MILLIS,
                    idleTtlMillis >= 0 ? idleTtlMillis : 0L,
                    staleRounds > 0 ? staleRounds : DEFAULT_STALE_ROUNDS);
            pool.startAutoMaintenance();
        }
        pool.refresh();
        return pool;
    }

    /**
     * 启动自动维护：向共享守护调度器注册本池的周期任务（弱引用持有池，池 GC 后任务自注销）。
     */
    private void startAutoMaintenance() {
        if (maintenance == null || collectors == null || collectors.isEmpty()) {
            return;
        }
        WeakReference<IpPool> reference = new WeakReference<>(this);
        AtomicReference<ScheduledFuture<?>> self = new AtomicReference<>();
        self.set(SCHEDULER.scheduleWithFixedDelay(() -> {
            IpPool pool = reference.get();
            if (pool == null) {
                // 池已被 GC：注销任务，避免空转占用调度队列
                ScheduledFuture<?> future = self.get();
                if (future != null) {
                    future.cancel(false);
                }
                return;
            }
            try {
                pool.maintain();
            } catch (RuntimeException ignored) {
                // 单轮维护失败不中断后续周期
            }
        }, maintenance.intervalMillis(), maintenance.intervalMillis(), TimeUnit.MILLISECONDS));
        synchronized (TASK_LOCK) {
            TASKS.put(this, self.get());
        }
        this.task = self.get();
    }

    /**
     * 手动执行一轮维护：重新查询采集器 + 清扫无用数据（手工池/已关闭池为空操作）。
     *
     * <p>清扫口径：连续 {@code staleRounds} 轮未被采集器提供的条目、超过空闲 TTL 未被借出的
     * 条目（配置启用时）剔除出池；重新被提供后陈旧计数归零；不健康且失败计数达 {@code maxFails}
     * 的死条目同样剔除。</p>
     */
    public synchronized void maintain() {
        if (maintenance == null || collectors == null || collectors.isEmpty()) {
            return;
        }
        refresh();
        long now = System.currentTimeMillis();
        var iterator = entries.entrySet().iterator();
        while (iterator.hasNext()) {
            var item = iterator.next();
            PooledEntry pooled = item.getValue();
            int missed = lastCollectedKeys.contains(item.getKey()) ? 0 : pooled.missedRounds() + 1;
            boolean stale = missed >= maintenance.staleRounds();
            boolean dead = !pooled.healthy() && pooled.failCount() >= maxFails;
            boolean idle = maintenance.idleTtlMillis() > 0
                    && now - Math.max(pooled.createdAt(), pooled.lastBorrowAt()) > maintenance.idleTtlMillis();
            if (stale || dead || idle) {
                iterator.remove();
            } else if (missed != pooled.missedRounds()) {
                item.setValue(pooled.withMissedRounds(missed));
            }
        }
    }

    /**
     * 是否启用了自动维护。
     *
     * @return true 表示有周期维护任务
     */
    public synchronized boolean isAutoMaintained() {
        return maintenance != null && maintenance.enabled();
    }

    /**
     * 关闭自动维护（保留池中条目）。
     */
    public synchronized void disableAutoMaintenance() {
        cancelTask();
        maintenance = null;
    }

    /**
     * 轮换借出一个健康条目。
     *
     * <p>ROUND_ROBIN：游标取下一个健康条目；WEIGHTED：按权重平滑轮转。
     * 池空或全部不健康时返回 null。</p>
     *
     * @return 可用条目；无可用条目时为 null
     */
    public synchronized IpEntry borrow() {
        List<PooledEntry> healthy = healthyEntries();
        if (healthy.isEmpty()) {
            return null;
        }
        PooledEntry picked;
        if (strategy == Strategy.WEIGHTED) {
            picked = weightedPick(healthy);
        } else {
            int idx = Math.floorMod(cursor.getAndIncrement(), healthy.size());
            picked = healthy.get(idx);
        }
        // 记录借出时间，供空闲剔除判定
        entries.put(picked.entry().key(), picked.withLastBorrowAt(System.currentTimeMillis()));
        return picked.entry();
    }

    /**
     * 归还条目。
     *
     * @param entry  借出的条目（必须是 {@link #borrow()} 返回的实例）
     * @param healthy 本次使用是否健康：false 时失败计数 +1，达到 {@code maxFails} 剔除
     */
    public synchronized void release(IpEntry entry, boolean healthy) {
        if (entry == null) {
            return;
        }
        PooledEntry current = entries.get(entry.key());
        if (current == null) {
            return;
        }
        if (healthy) {
            // 健康归还：回池并清零失败计数
            put(current.entry(), true, 0);
        } else if (current.failCount() + 1 >= maxFails) {
            // 失败计数达到阈值：剔除出池（不再复活）
            entries.remove(entry.key());
        } else {
            // 不健康且未达阈值：标记不健康并累计失败
            entries.put(entry.key(), current.failed());
        }
    }

    /**
     * 重新采集（SPI 聚合模式有效）：合并各采集器当前产出，保留池中健康条目。
     *
     * <p>单个采集器抛异常或返回空时跳过该采集器；已剔除条目不复活。
     * 本方法只合并不剔除——剔除由 {@link #maintain()} 按陈旧轮数执行。</p>
     *
     * <p>启用校验器（{@link Builder#prober}）时，采集结果会先经过真实转发校验，
     * 只有能用的条目才入池，校验报告可从 {@link #lastReport()} 查看。</p>
     */
    public synchronized void refresh() {
        Set<String> seen = new HashSet<>();
        for (IpCollector collector : collectors) {
            List<IpEntry> collected;
            try {
                collected = collector.collect();
            } catch (RuntimeException e) {
                continue;
            }
            if (collected == null) {
                continue;
            }
            List<IpEntry> verified = verify(collected);
            for (IpEntry entry : verified) {
                seen.add(entry.key());
                PooledEntry existing = entries.get(entry.key());
                if (existing == null) {
                    put(entry, true, 0);
                } else if (existing.healthy()) {
                    // 健康条目已存在：只更新权重/元数据，不重置健康状态
                    entries.put(entry.key(), new PooledEntry(entry, true, existing.failCount(),
                            existing.createdAt(), existing.lastBorrowAt(), existing.missedRounds()));
                }
            }
        }
        lastCollectedKeys = seen;
    }

    /**
     * 池中全部条目快照（只读副本，含不健康）。
     *
     * @return 当前条目列表
     */
    public synchronized List<IpEntry> snapshot() {
        return entries.values().stream().map(PooledEntry::entry).toList();
    }

    /**
     * 池中条目总数（含不健康）。
     *
     * @return 条目数
     */
    public synchronized int size() {
        return entries.size();
    }

    /**
     * 健康条目数。
     *
     * @return 健康条目数
     */
    public synchronized int healthySize() {
        return healthyEntries().size();
    }

    /**
     * 池中是否存在健康条目。
     *
     * @return true 表示可借出
     */
    public synchronized boolean isAvailable() {
        return !healthyEntries().isEmpty();
    }

    /**
     * 关闭池：清空全部条目并注销维护任务（SPI 采集器为无状态单例，不关闭）。
     */
    @Override
    public synchronized void close() {
        entries.clear();
        cursor.set(0);
        currentWeights.clear();
        lastCollectedKeys = Set.of();
        cancelTask();
        maintenance = null;
    }

    /**
     * 取健康条目清单（快照）。
     *
     * @return 健康条目
     */
    private List<PooledEntry> healthyEntries() {
        List<PooledEntry> healthy = new ArrayList<>(entries.size());
        for (PooledEntry entry : entries.values()) {
            if (entry.healthy()) {
                healthy.add(entry);
            }
        }
        return healthy;
    }

    /**
     * 写入/覆盖条目（保持插入顺序）。
     *
     * @param entry    IP 条目
     * @param healthy  是否健康
     * @param failCount 失败计数
     */
    private void put(IpEntry entry, boolean healthy, int failCount) {
        entries.put(entry.key(), new PooledEntry(entry, healthy, failCount, System.currentTimeMillis(), 0L, 0));
    }

    /**
     * 注销维护任务并从注册表移除。
     */
    private void cancelTask() {
        ScheduledFuture<?> future = task;
        task = null;
        if (future != null) {
            future.cancel(false);
        }
        synchronized (TASK_LOCK) {
            TASKS.remove(this);
        }
    }

    /**
     * 池中是否启用可用性校验。
     *
     * @return true 表示刷新时会真实校验
     */
    public synchronized boolean isVerifyEnabled() {
        return prober != null;
    }

    /**
     * 最近一次校验报告（启用校验且已刷新过时非空）。
     *
     * @return 校验报告；未启用或未刷新时为空报告
     */
    public ProxyCheckReport lastReport() {
        ProxyCheckReport r = lastReport;
        return r != null ? r : ProxyCheckReport.of(
                prober != null ? prober.getProbeUrl() : ProxyProber.DEFAULT_PROBE_URL, List.of(), 0L);
    }

    /**
     * 手动校验一批条目（不写池），用于复验已有 IP 是否仍然可用。
     *
     * <p>未配置校验器时按默认校验器执行，保证手动校验始终可用。</p>
     *
     * @param candidates 待校验条目
     * @return 校验报告
     */
    public ProxyCheckReport checkEntries(List<IpEntry> candidates) {
        ProxyProber p = prober;
        return (p != null ? p : new ProxyProber()).check(candidates);
    }

    /**
     * 记录一次校验报告（供 Builder 在手工条目校验后回填）。
     *
     * @param report 校验报告
     */
    void recordReport(ProxyCheckReport report) {
        if (report != null) {
            this.lastReport = report;
        }
    }

    /**
     * 执行校验并按报告返回可用条目（供刷新路径使用）。
     *
     * @param candidates 候选条目
     * @return 通过校验的条目
     */
    private List<IpEntry> verify(List<IpEntry> candidates) {
        if (prober == null) {
            return candidates;
        }
        ProxyCheckReport report = prober.check(candidates);
        lastReport = report;
        return report.usableEntries();
    }

    /**
     * 创建链式构造器。
     *
     * @return 构造器
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * IP 池链式构造器：把轮换策略、失败阈值、采集器、自动维护与可用性校验收敛到一处配置。
     *
     * <pre>{@code
     * try (IpPool pool = IpPool.builder()
     *         .strategy(IpPool.Strategy.ROUND_ROBIN)
     *         .maxFails(3)
     *         .collector("proxy-fetcher")
     *         .autoMaintain(true)
     *         .prober(new ProxyProber("https://www.google.com/search?q=s", 6000, 64))
     *         .build()) {
     *     IpEntry ip = pool.borrow();
     * }
     * }</pre>
     *
     * @author CH
     * @since 4.0.0.51
     */
    public static final class Builder {

        /**
         * 初始条目。
         */
        private List<IpEntry> entries;

        /**
         * 轮换策略。
         */
        private Strategy strategy = Strategy.ROUND_ROBIN;

        /**
         * 失败剔除阈值。
         */
        private int maxFails = 3;

        /**
         * 采集器 SPI 名。
         */
        private List<String> collectorNames;

        /**
         * 采集器实例。
         */
        private List<IpCollector> collectors;

        /**
         * 是否使用全部已注册采集器。
         */
        private boolean useAll;

        /**
         * 自动维护开关。
         */
        private boolean autoMaintain = true;

        /**
         * 自动维护周期（毫秒）。
         */
        private long intervalMillis;

        /**
         * 空闲剔除 TTL（毫秒）。
         */
        private long idleTtlMillis;

        /**
         * 陈旧轮数阈值。
         */
        private int staleRounds;

        /**
         * 可用性校验器。
         */
        private ProxyProber prober;

        /**
         * 是否启用校验（默认 true：出池条目必须验证过）。
         */
        private boolean verify = true;

        /**
         * 私有构造（经 {@link IpPool#builder()} 获取）。
         */
        private Builder() {
        }

        /**
         * 设置初始条目。
         *
         * @param entries 条目
         * @return this
         */
        public Builder entries(List<IpEntry> entries) {
            this.entries = entries;
            return this;
        }

        /**
         * 设置轮换策略。
         *
         * @param strategy 策略
         * @return this
         */
        public Builder strategy(Strategy strategy) {
            this.strategy = strategy;
            return this;
        }

        /**
         * 设置失败剔除阈值。
         *
         * @param maxFails 阈值
         * @return this
         */
        public Builder maxFails(int maxFails) {
            this.maxFails = maxFails;
            return this;
        }

        /**
         * 按 SPI 名装载单个采集器（与 {@link #collectors} / {@link #allCollectors()} 互斥，后设者生效）。
         *
         * @param name SPI 名，为空或未注册时回落默认采集器
         * @return this
         */
        public Builder collector(String name) {
            this.collectorNames = List.of(name == null ? "" : name);
            this.collectors = null;
            this.useAll = false;
            return this;
        }

        /**
         * 直接注入采集器实例。
         *
         * @param collectors 采集器
         * @return this
         */
        public Builder collectors(List<IpCollector> collectors) {
            this.collectors = collectors;
            this.collectorNames = null;
            this.useAll = false;
            return this;
        }

        /**
         * 使用全部已注册采集器（SPI 聚合）。
         *
         * @return this
         */
        public Builder allCollectors() {
            this.collectorNames = null;
            this.collectors = null;
            this.useAll = true;
            return this;
        }

        /**
         * 设置自动维护开关（默认开启）。
         *
         * @param autoMaintain 是否自动维护
         * @return this
         */
        public Builder autoMaintain(boolean autoMaintain) {
            this.autoMaintain = autoMaintain;
            return this;
        }

        /**
         * 设置自动维护周期。
         *
         * @param intervalMillis 周期（毫秒）
         * @return this
         */
        public Builder maintainInterval(long intervalMillis) {
            this.intervalMillis = intervalMillis;
            return this;
        }

        /**
         * 设置空闲剔除 TTL。
         *
         * @param idleTtlMillis TTL（毫秒），0 表示不按空闲剔除
         * @return this
         */
        public Builder idleTtl(long idleTtlMillis) {
            this.idleTtlMillis = idleTtlMillis;
            return this;
        }

        /**
         * 设置陈旧轮数阈值。
         *
         * @param staleRounds 轮数
         * @return this
         */
        public Builder staleRounds(int staleRounds) {
            this.staleRounds = staleRounds;
            return this;
        }

        /**
         * 启用可用性校验（真实转发验证，只放行能用的条目）。
         *
         * @param prober 校验器
         * @return this
         */
        public Builder prober(ProxyProber prober) {
            this.prober = prober;
            this.verify = prober != null;
            return this;
        }

        /**
         * 关闭校验（默认开启）：信任采集结果与注入条目，不再真实探测。
         *
         * <p>仅在「上游已保证可信」时使用（如自建独享代理、内网服务）；
         * 免费名单场景必须保持开启，否则会把大量失效 IP 放进池。</p>
         *
         * @return this
         */
        public Builder noVerify() {
            this.verify = false;
            this.prober = null;
            return this;
        }

        /**
         * 用指定校验地址启用校验（超时与并发取默认）。
         *
         * @param probeUrl 校验地址，如 {@code https://www.google.com/search?q=s}
         * @return this
         */
        public Builder probeUrl(String probeUrl) {
            this.prober = new ProxyProber(probeUrl, 0, 0);
            this.verify = true;
            return this;
        }

        /**
         * 构建池：带采集器时立即采集一次，启用校验时同步校验（含手工注入条目）。
         *
         * @return IP 池
         */
        public IpPool build() {
            ProxyProber effective = verify ? (prober != null ? prober : new ProxyProber()) : null;
            List<IpEntry> verifiedEntries = entries;
            ProxyCheckReport entriesReport = null;
            if (effective != null && entries != null && !entries.isEmpty()) {
                // 手工注入的条目同样必须验证，保证「出池必为有效」
                entriesReport = effective.check(entries);
                verifiedEntries = entriesReport.usableEntries();
            }
            List<IpCollector> resolved = resolveCollectors();
            boolean hasCollector = !resolved.isEmpty();
            IpPool pool = new IpPool(verifiedEntries, strategy, maxFails, resolved,
                    autoMaintain && hasCollector, intervalMillis, idleTtlMillis, staleRounds, effective);
            pool.recordReport(entriesReport);
            if (hasCollector) {
                pool.refresh();
            }
            return pool;
        }

        /**
         * 解析最终采集器清单。
         *
         * @return 采集器
         */
        private List<IpCollector> resolveCollectors() {
            if (collectors != null) {
                return collectors;
            }
            ServiceProvider<IpCollector> provider = ServiceProvider.of(IpCollector.class);
            if (useAll) {
                return provider.getNewExtensions(null);
            }
            if (collectorNames != null && !collectorNames.isEmpty()) {
                List<IpCollector> result = new ArrayList<>();
                for (String name : collectorNames) {
                    IpCollector c = provider.getExtension(name);
                    if (c != null) {
                        result.add(c);
                    }
                }
                return result;
            }
            return List.of();
        }
    }

    /**
     * 平滑加权轮询（SWRR）：按权重选出当前条目。
     *
     * <p>每轮：各条目 currentWeight += weight，选最大者，
     * 其 currentWeight -= 总权重。状态跨轮次保存在 {@code currentWeights}。</p>
     *
     * @param healthy 健康条目清单
     * @return 选中的条目副本
     */
    private PooledEntry weightedPick(List<PooledEntry> healthy) {
        double total = 0;
        for (PooledEntry pooled : healthy) {
            double w = pooled.entry().weight() > 0 ? pooled.entry().weight() : 1.0d;
            total += w;
        }
        if (total <= 0) {
            return healthy.get(0);
        }
        double best = -1;
        int bestIdx = 0;
        for (int i = 0; i < healthy.size(); i++) {
            IpEntry entry = healthy.get(i).entry();
            double w = entry.weight() > 0 ? entry.weight() : 1.0d;
            double current = currentWeights.merge(entry.key(), w, Double::sum) + w;
            if (current > best) {
                best = current;
                bestIdx = i;
            }
        }
        IpEntry picked = healthy.get(bestIdx).entry();
        currentWeights.put(picked.key(), currentWeights.getOrDefault(picked.key(), 0.0d) - total);
        return healthy.get(bestIdx);
    }
}
