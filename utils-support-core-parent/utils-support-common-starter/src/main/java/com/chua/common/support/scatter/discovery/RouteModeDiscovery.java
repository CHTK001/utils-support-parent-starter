package com.chua.common.support.scatter.discovery;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.scatter.ScatterContext;
import com.chua.common.support.scatter.ScatterNetworks;
import com.chua.common.support.scatter.ScatterNode;
import com.chua.common.support.scatter.ScatterSyncHelper;
import com.chua.common.support.scatter.ScatterSetting;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import com.chua.common.support.utils.StringUtils;

/**
 * 路由模式发现：subnet 网段内 gossip 探测扩散（tcp 自动发现默认实现）。
 *
 * <p>策略：入网后前 3 轮强制全量探测（新节点尽快被全网感知），后续随机抽样扩散
 * （每次取 gossipTargetCount 台已知节点 + 网段随机抽样），每 3 轮全量兜底保证最终一致。
 * REQ 拉取携带本端服务表（被拉方先合并再回表），新节点全扫到谁，谁立即知道新节点。
 * {@code subnet} 为空时默认取本机非回环 IPv4 所在网段（同网段自动发现）。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
public class RouteModeDiscovery extends AbstractScatterDiscovery {

    /**
     * 全量兜底周期（轮）：配合 REQ 自表（双向 gossip），每 3 轮全扫一次保证最终一致
     */
    private static final int FULL_PROBE_INTERVAL_ROUNDS = 3;
    /**
     * 入网加速：启动后前 N 轮强制全扫（新节点尽快被全网感知）
     */
    private static final int JOIN_BURST_FULL_ROUNDS = 3;
    /**
     * 并发同步线程池（固定大小，避免节点数过多时线程爆炸）
     */
    private static final int SYNC_POOL_SIZE = 8;

    /**
     * 网段预探活线程池：与 gossip 同步池分开，避免「扫 254 台」把同步任务挤出去。
     * 队列满时由调用线程兜底，保证不会静默丢探测。
     */
    private static final ThreadPoolExecutor SCAN_EXECUTOR = new ThreadPoolExecutor(
            Math.max(8, Math.min(64, Runtime.getRuntime().availableProcessors() * 4)),
            Math.max(8, Math.min(64, Runtime.getRuntime().availableProcessors() * 4)),
            30L,
            TimeUnit.SECONDS,
            new java.util.concurrent.LinkedBlockingQueue<>(),
            r -> {
                Thread t = new Thread(r, "scatter-scan");
                t.setDaemon(true);
                return t;
            },
            new ThreadPoolExecutor.CallerRunsPolicy());

    /**
     * 并发同步线程池队列容量：与线程数同量级，队列满时由调用线程兜底执行，避免任务无限堆积。
     */
    private static final int SYNC_QUEUE_SIZE = 8;

    /**
     * 并发同步线程池实例。
     */
    private static final ThreadPoolExecutor SYNC_EXECUTOR = new ThreadPoolExecutor(
            SYNC_POOL_SIZE,
            SYNC_POOL_SIZE,
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(SYNC_QUEUE_SIZE),
            r -> {
                Thread t = new Thread(r, "scatter-sync");
                t.setDaemon(true);
                return t;
            },
            new ThreadPoolExecutor.CallerRunsPolicy());

    /**
     * probeRound
     */
    private long probeRound = 0;
    /**
     * 每轮同步请求 ID 计数器
     */
    private final AtomicInteger roundRequestIdSeq = new AtomicInteger(0);
    /**
     * 端口未配置告警（仅告警一次）
     */
    private final AtomicBoolean portWarned = new AtomicBoolean(false);

    /**
     * 构造方法，创建 Route模式Discovery 实例。
     *
     * @param setting 方法入参 setting
     */
    public RouteModeDiscovery(ScatterSetting setting) {
        super(setting);
    }

    @Override
    protected void doDiscoveryRound() {
        if (!setting.isAutoDiscovery()) {
            // autoDiscovery=false 且无 seeds/dns：独立节点，不做网段扫描
            return;
        }
        List<ScatterNode> discovered = resolveSubnetNodes();
        if (discovered.isEmpty()) {
            return;
        }
        // 先只探活（成本 ≈ 候选数 ÷ 并发 × 300ms），只对存活主机发 REQ：
        // 旧实现对 254 台不可达地址各付一次完整同步超时，空网段白等 30s+。
        List<ScatterNode> targets = probeAlive(discovered);
        if (targets.isEmpty()) {
            return;
        }
        boolean fullProbe = probeRound < JOIN_BURST_FULL_ROUNDS
                || probeRound % FULL_PROBE_INTERVAL_ROUNDS == 0;
        if (!fullProbe && targets.size() > setting.getGossipTargetCount()) {
            Collections.shuffle(targets);
            targets = targets.subList(0, setting.getGossipTargetCount());
        }
        probeRound++;

        // 并发拉取，等待所有目标完成（任一失败不中断其他）
        List<CompletableFuture<Void>> futures = targets.stream()
                .map(node -> CompletableFuture.runAsync(() -> syncWith(node), SYNC_EXECUTOR))
                .collect(Collectors.toList());
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
    }

    /**
     * 网段候选主机预探活：并发 TCP connect，只返回可达的节点。
     *
     * <p>这是 route 模式的核心成本项——同网段可达是亚毫秒级、不可达要等到超时，
     * 所以「并发数」和「探测超时」直接决定单轮耗时（254 台 / 8 并发 / 1s ≈ 32s，
     * 提到 32 并发 / 300ms ≈ 2s）。两个参数都可由 {@code ScatterSetting} 覆盖。</p>
     *
     * <p>若宿主引入了 native 探活制品（{@code NativeScatterProbe}），优先交给它做
     * ARP/ICMP 探活，再对存活者建 TCP；拿不到就回落纯 TCP 并发探活——语义一致，只是更慢。</p>
     *
     * @param candidates 网段候选节点（含端口）
     * @return 可达节点（保序）
     */
    private List<ScatterNode> probeAlive(List<ScatterNode> candidates) {
        List<ScatterNode> alive = scanning(candidates);
        return alive.isEmpty() ? List.of() : alive;
    }

    /**
     * 并发 TCP 探活实现（native 不可用时的默认路径）。
     *
     * @param candidates 候选节点
     * @return 可达节点（保序）
     */
    private List<ScatterNode> scanning(List<ScatterNode> candidates) {
        long timeout = setting.effectiveScanProbeTimeoutMillis();
        int concurrency = Math.max(1, setting.effectiveScanConcurrency());
        List<ScatterNode> alive = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.concurrent.Semaphore permits = new java.util.concurrent.Semaphore(concurrency);
        List<CompletableFuture<Void>> futures = new ArrayList<>(candidates.size());
        for (ScatterNode node : candidates) {
            futures.add(CompletableFuture.runAsync(() -> {
                boolean acquired = false;
                try {
                    permits.acquire();
                    acquired = true;
                    if (reachable(node.getHost(), node.getPort(), timeout)) {
                        alive.add(node);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (Throwable e) {
                    log.debug("网段探活异常 {}:{} - {}", node.getHost(), node.getPort(), e.getMessage());
                } finally {
                    if (acquired) {
                        permits.release();
                    }
                }
            }, SCAN_EXECUTOR));
        }
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
        // 恢复候选顺序，避免随机化影响抽样公平性
        alive.sort(java.util.Comparator.comparingInt(candidates::indexOf));
        return alive;
    }

    /**
     * 单台可达性探测（TCP connect，超时即判不可达）。
     *
     * @param host    主机
     * @param port    端口
     * @param timeout 超时毫秒
     * @return true 表示可达
     */
    private static boolean reachable(String host, int port, long timeout) {
        try (java.net.Socket socket = new java.net.Socket()) {
            socket.connect(new java.net.InetSocketAddress(host, port), (int) Math.min(timeout, Integer.MAX_VALUE));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 向目标节点拉取服务表并合并（gossip 扩散）。
     * @param node 节点，不允许为 null
     */
    protected void syncWith(ScatterNode node) {
        ScatterContext ctx = new ScatterContext(String.valueOf(roundRequestIdSeq.incrementAndGet()),
                setting.getServicePath(), setting.getTimeoutMillis());
        var result = ScatterSyncHelper.fetch(ctx, node, setting.getTimeoutMillis(), fullTablePayloadBytes());
        if (result != null && result.isSuccess() && result.getData() != null) {
            syncSuccesses.incrementAndGet();
            mergeRemote(result.getData());
            log.debug("gossip 合并: {}:{}", node.getHost(), node.getPort());
        } else {
            syncFailures.incrementAndGet();
        }
    }

    /**
     * 解析网段内所有可达主机（前 254 个地址，跳过网络/广播地址）。
     *
     * @return 网段节点列表
     */
    private List<ScatterNode> resolveSubnetNodes() {
        String subnet = setting.getSubnet();
        if (StringUtils.isBlank(subnet)) {
            // 自动发现默认：本机非回环 IPv4 所在网段（如 192.168.1.0/24）
            subnet = ScatterNetworks.localSubnetCidr();
            if (StringUtils.isBlank(subnet)) {
                if (portWarned.compareAndSet(false, true)) {
                    log.warn("自动发现未配置 subnet 且无法推断本机网段，跳过本轮网段扫描");
                }
                return List.of();
            }
        }
        int port = setting.discoveryPort();
        if (port <= 0) {
            // 自动发现要求各节点使用固定一致端口，port=0（系统分配）时无法定位对端
            if (portWarned.compareAndSet(false, true)) {
                log.warn("自动发现要求固定端口（port>0），当前 port=0，跳过网段扫描");
            }
            return List.of();
        }
        String[] parts = subnet.trim().split("/");
        if (parts.length != 2) {
            return List.of();
        }
        int prefix;
        try {
            prefix = Integer.parseInt(parts[1].trim());
        } catch (NumberFormatException e) {
            return List.of();
        }
        if (prefix < 0 || prefix > 32) {
            return List.of();
        }
        try {
            byte[] base = InetAddress.getByName(parts[0].trim()).getAddress();
            int hostBits = 32 - prefix;
            long baseIp = toLong(base) & (prefix == 0 ? 0L : (~0L << hostBits));
            List<ScatterNode> nodes = Wraps.list();
            int maxHosts = (1 << Math.max(1, 32 - prefix)) - 2;
            int limit = Math.min(maxHosts, 254);
            for (int i = 1; i <= limit; i++) {
                String host = toIp(baseIp + i);
                if (isSelf(host)) {
                    continue;
                }
                nodes.add(new ScatterNode(host + ":" + port, host, port,
                        setting.getProtocol(), getGroupId(), setting.getServicePath()));
            }
            return nodes;
        } catch (Exception e) {
            return List.of();
        }
    }

    /**
     * 判断目标地址是否为本机（host 配置值或本机任一非回环 IPv4），避免自我探测。
     *
     * @param host 目标地址，不允许为 null
     * @return 是否本机
     */
    private boolean isSelf(String host) {
        if (host.equals(setting.effectiveHost())) {
            return true;
        }
        return ScatterNetworks.localIPv4s().contains(host);
    }

    /**
     * 转为Long。
     *
     * @param addr 方法入参 addr
     * @return 结果数值
     */
    private static long toLong(byte[] addr) {
        long v = 0;
        for (byte b : addr) {
            v = (v << 8) | (b & 0xffL);
        }
        return v;
    }

    /**
     * 转为IP。
     *
     * @param value 值，不允许为 null
     * @return 结果字符串
     */
    private static String toIp(long value) {
        return ((value >> 24) & 0xff) + "." + ((value >> 16) & 0xff) + "."
                + ((value >> 8) & 0xff) + "." + (value & 0xff);    }}
