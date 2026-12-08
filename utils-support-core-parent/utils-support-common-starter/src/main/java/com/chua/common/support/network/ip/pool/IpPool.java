package com.chua.common.support.network.ip.pool;

import com.chua.common.support.spi.ServiceProvider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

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
 * <p><b>使用示例：</b></p>
 * <pre>{@code
 * // SPI 聚合：自动装载全部 IpCollector 实现（含默认空采集器）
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
     * 池内条目：IP 条目 + 健康状态 + 失败计数。
     *
     * @param entry    IP 条目
     * @param healthy  是否健康
     * @param failCount 连续失败次数
     */
    private record PooledEntry(IpEntry entry, boolean healthy, int failCount) {

        /**
         * 生成不健康副本（失败计数 +1）。
         *
         * @return 新副本
         */
        PooledEntry failed() {
            return new PooledEntry(entry, false, failCount + 1);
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
     * SPI 采集器清单（手工注入时为空）。
     */
    private List<IpCollector> collectors;

    /**
     * 手工注入模式构造。
     *
     * @param entries 初始条目，允许为空
     * @param strategy 轮换策略，为 null 时回落 {@link Strategy#ROUND_ROBIN}
     * @param maxFails 连续失败剔除阈值，{@code <= 0} 时回落 3
     */
    public IpPool(List<IpEntry> entries, Strategy strategy, int maxFails) {
        this.strategy = strategy != null ? strategy : Strategy.ROUND_ROBIN;
        this.maxFails = maxFails > 0 ? maxFails : 3;
        this.collectors = List.of();
        if (entries != null) {
            for (IpEntry entry : entries) {
                put(entry, true, 0);
            }
        }
    }

    /**
     * 手工注入条目（默认 ROUND_ROBIN、maxFails=3）。
     *
     * @param entries 初始条目，允许为空
     */
    public IpPool(List<IpEntry> entries) {
        this(entries, null, 0);
    }

    /**
     * SPI 聚合构造：装载全部 {@link IpCollector} 实现并立即采集一次。
     *
     * <p>无注册实现或全部采集失败时得到空池（{@link #borrow()} 返回 null，
     * 调用方按「无可用 IP」处理）。</p>
     *
     * @param strategy 轮换策略，为 null 时回落 {@link Strategy#ROUND_ROBIN}
     * @param maxFails 连续失败剔除阈值，{@code <= 0} 时回落 3
     * @return IP 池
     */
    public static IpPool create(Strategy strategy, int maxFails) {
        IpPool pool = new IpPool(null, strategy, maxFails);
        pool.collectors = ServiceProvider.of(IpCollector.class).getNewExtensions(null);
        pool.refresh();
        return pool;
    }

    /**
     * SPI 聚合构造（默认 ROUND_ROBIN、maxFails=3）。
     *
     * @return IP 池
     */
    public static IpPool create() {
        return create(null, 0);
    }

    /**
     * 按 SPI 名装载单个采集器（{@code null} 或 {@link IpCollector#NONE} 回落默认空采集器）。
     *
     * @param name SPI 名，为 null/空/未注册时回落默认实现
     * @param strategy 轮换策略，为 null 时回落 {@link Strategy#ROUND_ROBIN}
     * @param maxFails 连续失败剔除阈值，{@code <= 0} 时回落 3
     * @return IP 池
     */
    public static IpPool create(String name, Strategy strategy, int maxFails) {
        IpPool pool = new IpPool(null, strategy, maxFails);
        IpCollector collector = ServiceProvider.of(IpCollector.class).getExtension(name);
        pool.collectors = collector != null ? List.of(collector) : List.of();
        pool.refresh();
        return pool;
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
        if (strategy == Strategy.WEIGHTED) {
            return weightedPick(healthy).entry();
        }
        int idx = Math.floorMod(cursor.getAndIncrement(), healthy.size());
        return healthy.get(idx).entry();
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
     * <p>单个采集器抛异常或返回空时跳过该采集器；已剔除条目不复活。</p>
     */
    public synchronized void refresh() {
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
            for (IpEntry entry : collected) {
                PooledEntry existing = entries.get(entry.key());
                if (existing == null) {
                    put(entry, true, 0);
                } else if (existing.healthy()) {
                    // 健康条目已存在：只更新权重/元数据，不重置健康状态
                    entries.put(entry.key(), new PooledEntry(entry, true, existing.failCount()));
                }
            }
        }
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
     * 关闭池：清空全部条目（SPI 采集器为无状态单例，不关闭）。
     */
    @Override
    public synchronized void close() {
        entries.clear();
        cursor.set(0);
        currentWeights.clear();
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
        entries.put(entry.key(), new PooledEntry(entry, healthy, failCount));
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
