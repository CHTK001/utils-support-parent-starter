package com.chua.common.support.scatter;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.tcp.TcpClient;
import com.chua.common.support.network.tcp.TcpServer;
import lombok.Data;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.CollectionUtils;

/**
 * scatter 配置。
 *
 * <p><b>发现方式由 {@code ScatterDiscoveryProvider} SPI 决定</b>（本类只存配置，不认识具体协议）：</p>
 * <ul>
 *   <li>seed 引导（{@code seeds} 非空，SPI 名 {@code seed}）；</li>
 *   <li>udp 多播/广播（{@code autoDiscovery=true} 且协议 udp，SPI 名 {@code udp}）；</li>
 *   <li>tcp 网段 gossip（其余情况，SPI 名 {@code route}）；</li>
 *   <li>DNS 等扩展发现：{@code discovery} 指定 SPI 名，参数放 {@code options}
 *       （如 {@code discovery=dns} + {@code options["dns.zone"]}，实现由引入的 starter 提供）。</li>
 * </ul>
 *
 * <p><b>SPI 注入</b>（未启动前设置）：{@code spiName} 指定远程客户端实现（如 "tcp"/"vertx-tcp"），
 * {@code nodeServerName} 指定节点服务端实现（如 "tcp"/"udp"），两者留空按 {@code protocol} 取；
 * {@code client} 可注入底层 TCP 客户端供 {@code ScatterSyncHelper} 复用。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Data
public class ScatterSetting {

    /**
     * 节点唯一标识
     */
    private String nodeId;
    /**
     * 分组标识（仅同分组节点互相发现/合并）
     */
    private String groupId = "default";
    /**
     * 监听地址
     */
    private String host = "0.0.0.0";
    /**
     * 监听端口（0 = 系统分配）。scatter 节点服务端直接绑定该端口，
     * 实际绑定结果（含系统分配的临时端口）由 NodeServer 启动后回填到 {@code scatterPort}。
     * 注意：自动发现要求各节点使用固定一致端口（port &gt; 0）。
     */
    private int port;
    /**
     * scatter 通信端口（由 NodeServer 启动后自动填充）
     */
    private int scatterPort;
    /**
     * 传输协议：tcp / udp
     */
    private String protocol = "tcp";
    /**
     * 对外宣告地址（announceHost 非空时优先用于注册，便于 NAT 场景）
     */
    private String announceHost;

    /**
     * 服务路径
     */
    private String servicePath = "/scatter";

    /**
     * seed 引导模式：seed 地址列表（如 "192.168.1.10:19000"），非空即 seed 模式
     */
    private List<String> seeds = Wraps.list();

    /**
     * 路由模式：网段（如 "192.168.1.0/24"），非空即按该网段自动发现
     */
    private String subnet;

    /**
     * 自动发现开关（与 seeds 二选一，seeds 非空时优先 seed 模式）。
     * true=自动发现：tcp 默认本机同网段扫描（subnet 可显式指定），udp 为多播+广播宣告
     */
    private boolean autoDiscovery = true;
    /**
     * UDP 自动发现多播组地址（protocol=udp 时生效）
     */
    private String multicastGroup = "239.255.0.1";

    /**
     * 远程客户端 SPI 名（如 "tcp"/"vertx-tcp"），空则按 {@code protocol}（tcp/udp）取同名实现
     */
    private String spiName;
    /**
     * 节点服务端 SPI 名（如 "tcp"/"udp"），空则按 {@code protocol} 取同名实现
     */
    private String nodeServerName;
    /**
     * 直接注入服务端实现对象（未启动）
     */
    private TcpServer server;
    /**
     * 直接注入客户端实现对象（未启动）
     */
    private TcpClient client;

    /**
     * 自动发现（gossip/同步）周期毫秒
     */
    private long autoDiscoveryIntervalMillis = 30_000L;
    /**
     * 心跳探活周期毫秒
     */
    private long heartbeatIntervalMillis = 30_000L;
    /**
     * 连续心跳失败剔除阈值
     */
    private int failRemoveCount = 3;
    /**
     * 单次同步超时毫秒
     */
    private long timeoutMillis = 2000L;
    /**
     * 单次心跳超时毫秒（默认与 timeoutMillis 相同，可单独配置以加快剔除速度）
     */
    private long heartbeatTimeoutMillis = 0L;

    /**
     * 持久化开关
     */
    private boolean persistenceEnabled = true;
    /**
     * 持久化文件
     */
    private String persistenceFile = ".scatter-nodes.json";

    /**
     * gossip 扩散目标数（路由模式抽样）
     */
    private int gossipTargetCount = 4;

    /**
     * 节点自定义元数据（随自身服务条目同步/扩散；如 role、version、机房/分片标签等）。
     * 注意：seed 引导/网关模式会自动为自身条目附加 {@code seed=true} 标记，无需在此配置。
     */
    private java.util.Map<String, String> metadata;

    /**
     * 启动预热等待毫秒：start() 完成注册后等待首轮发现收敛的时间。
     * &lt;0（默认）保持历史行为 min(autoDiscoveryIntervalMillis, 500ms)；0 表示不等待。
     */
    private long warmupMillis = -1L;

    /**
     * 发现提供者 SPI 名（如 {@code seed} / {@code dns} / {@code udp} / {@code route}）。
     *
     * <p>为空时由各 {@code ScatterDiscoveryProvider} 按 {@code supports(setting)} 自动选择
     * （顺序见各实现的 {@code order()}）；显式指定但实现未注册时告警并回落自动选择。</p>
     */
    private String discovery;

    /**
     * 发现提供者的自定义参数：scatter 核心不解释 key，由对应 SPI 实现读取
     * （如 DNS 发现的 {@code dns.zone} / {@code dns.resolver}）；值可为字符串或实例对象。
     */
    private Map<String, Object> options = new LinkedHashMap<>();

    /**
     * 帧鉴权共享密钥（HMAC-SHA256）：非空时所有收发帧追加签名尾部，
     * 收到无签名/验签失败的帧一律丢弃（fail-closed）。空/空白（默认）不启用鉴权，
     * 与未升级节点保持兼容。集群内所有节点必须配置相同密钥。
     */
    private String authToken;
    /**
     * 成员表上限（含自身与 seed 条目）：合并远端成员时达到上限即拒绝新成员并入表（防灌表）。
     * 0（默认）= 不限制。
     */
    private int maxMembers = 0;
    /**
     * DISC 自动发现宣告帧限流：每秒最大处理数，超出部分丢弃并计数（防广播风暴）。
     * 0（默认）= 不限流。
     */
    private int discRateLimitPerSecond = 0;

    /**
     * 宣告载荷模式：{@code self}（默认）= 只带自身条目，收到宣告的对端按需向宣告方拉全表
     * （UDP 单数据报几百字节，成员数再多也不超 MTU）；{@code table} = 携带全量服务表
     * （历史行为，表大时降级为只带自身）。
     */
    private String announceMode = "self";

    /**
     * 宣告突发次数（每轮向多播组/广播地址连发几次）：UDP 单包易丢、刚入网节点可能尚未就绪，
     * 单发一次等于把整轮收敛押在一次不可靠投递上。1（默认）= 单发。
     */
    private int announceBurst = 1;

    /**
     * 宣告突发间隔毫秒（仅在 {@link #announceBurst} &gt; 1 时生效）。
     */
    private long announceBurstIntervalMillis = 300L;

    /**
     * UDP 自动发现多播 TTL（hop limit）：1（默认）= 只在本地子网扩散，不越过路由器。
     * 0 = 沿用系统默认（不设置）。
     */
    private int multicastTtl = 1;

    /**
     * UDP 自动发现是否按网卡逐个收发：true（默认）= 每块可用 IPv4 网卡各建一个 socket 并显式指定
     * 出站网卡（多网卡/虚拟网卡/多宿主机才不会只从路由表选中的那一块发出）；false = 单 socket。
     */
    private boolean multicastPerInterface = true;

    /**
     * 网段扫描并发数（route 模式）：单轮同时探测的候选主机数。
     *
     * <p>空网段单轮成本 ≈ 候选数 ÷ 并发 × 探测超时，这是 route 模式收敛慢的唯一主因
     * （254 台 / 8 并发 / 1s 超时 ≈ 32s）。0（默认）= 按核数推导（{@code min(32, 4×核数)}，
     * 下限 8），兼顾旧行为与吞吐。</p>
     */
    private int scanConcurrency = 0;

    /**
     * 网段扫描单台探测超时毫秒（route 模式）：只用于「判断这台主机是否可达」，
     * 与 {@link #timeoutMillis}（REQ 同步超时）解耦。
     *
     * <p>同网段亚毫秒级可达，300ms 足以判定「不在线」；0（默认）= 取
     * {@code min(timeoutMillis, 300)}。</p>
     */
    private long scanProbeTimeoutMillis = 0L;

    /**
     * 网段扫描预过滤实现名（route 模式）：进入逐台 TCP 探活之前，先按链路层信息
     * 剔掉明显离线的地址，把候选集从 254 缩到几十台。
     *
     * <p>{@code none}（默认）= 不预过滤，行为与历史一致；{@code arp} = 由
     * {@code utils-support-native-link} 基于 common 的 {@code LinkSocket} 门户
     * （AF_PACKET 原始帧实现）提供，制品缺失或平台不支持时自动跳过。</p>
     *
     * <p><b>只在同广播域生效</b>：ARP 跨不过路由器，所以实现只处理本机网段内的候选；
     * seed 模式不启用本项（地址显式、数量少，且可能跨网段）。</p>
     */
    private String scanPrefilter = "none";

    /**
     * 是否只对「同广播域」的候选启用预过滤：默认 true。
     *
     * <p>置 false 时不校验候选与本机是否同网段——只在确认整段都在同一 L2 域
     * （例如点对点专线、扁平大二层）时才应关闭该校验。</p>
     */
    private boolean scanPrefilterSameBroadcastOnly = true;

    /**
     * 预过滤等待预算毫秒：主动探测（如 UDP 触发 ARP）后等待邻居表回填的时间。
     * 0（默认）= 由实现决定（通常 150~300ms）。
     */
    private long scanPrefilterTimeoutMillis = 0L;

    /**
     * 是否 seed 引导模式（seeds 非空；与自动发现二选一，seeds 优先）。
     *
     * @return 是否成功（true 表示成功）
     */
    public boolean isSeedMode() {
        return CollectionUtils.isNotEmpty(seeds);
    }

    /**
     * 宣告是否只携带自身条目（{@code announceMode=self}，默认）。
     *
     * <p>自身模式把 UDP 宣告压到几百字节：对端合并出新成员后，按条目自身的 host:port
     * 定向拉取完整服务表（REQ 走单播，不受数据报大小限制），成员数再多也不会超 MTU。</p>
     *
     * @return true 表示只宣告自身
     */
    public boolean isSelfOnlyAnnounce() {
        return !"table".equalsIgnoreCase(StringUtils.isBlank(announceMode) ? "self" : announceMode.trim());
    }

    /**
     * 生效的网段扫描并发数：显式配置优先，0 时按核数推导（{@code min(32, 4×核数)}，下限 8）。
     *
     * @return 并发数（恒 &gt;= 1）
     */
    public int effectiveScanConcurrency() {
        if (scanConcurrency > 0) {
            return scanConcurrency;
        }
        int derived = Math.max(8, Math.min(32, Math.max(1, Runtime.getRuntime().availableProcessors()) * 4));
        return Math.max(1, derived);
    }

    /**
     * 生效的网段扫描单台探测超时毫秒：显式配置优先，0 时取 {@code min(timeoutMillis, 300)}。
     *
     * @return 超时毫秒（恒 &gt;= 1）
     */
    public long effectiveScanProbeTimeoutMillis() {
        if (scanProbeTimeoutMillis > 0) {
            return scanProbeTimeoutMillis;
        }
        return Math.max(1L, Math.min(timeoutMillis > 0 ? timeoutMillis : 2000L, 300L));
    }

    /**
     * 是否只对同广播域候选启用预过滤（{@code scanPrefilterSameBroadcastOnly}）。
     *
     * <p>显式命名与 {@code @Data} 的 {@code isScanPrefilterSameBroadcastOnly()} 并存，
     * 让调用方不必依赖 Lombok 的生成规则。</p>
     *
     * @return true 表示校验候选与本机同网段
     */
    public boolean scanPrefilterSameBroadcastOnly() {
        return scanPrefilterSameBroadcastOnly;
    }

    /**
     * 生效的预过滤实现名：空值归一为 {@code none}（不过滤）。
     *
     * @return 实现名（小写）
     */
    public String effectiveScanPrefilter() {
        String name = scanPrefilter == null ? "" : scanPrefilter.trim();
        return name.isEmpty() ? "none" : name.toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * 生效的预过滤等待预算毫秒：显式配置优先，0 时由实现自行决定。
     *
     * @return 预算毫秒；0 表示交给实现
     */
    public long effectiveScanPrefilterTimeoutMillis() {
        return Math.max(0L, scanPrefilterTimeoutMillis);
    }

    /**
     * 读取发现提供者参数（未知 key 返回 null）。
     *
     * @param key 参数名
     * @return 参数值
     */
    public Object option(String key) {
        return options == null || key == null ? null : options.get(key);
    }

    /**
     * 读取发现提供者字符串参数（缺省/空值时返回默认值）。
     *
     * @param key          参数名
     * @param defaultValue 默认值
     * @return 参数值
     */
    public String option(String key, String defaultValue) {
        Object value = option(key);
        if (value == null) {
            return defaultValue;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? defaultValue : text;
    }

    /**
     * 读取发现提供者整型参数（缺省/非法时返回默认值）。
     *
     * @param key          参数名
     * @param defaultValue 默认值
     * @return 参数值
     */
    public int intOption(String key, int defaultValue) {
        Object value = option(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * 自动发现目标端口：显式 port &gt; 0 用之，否则回落 scatter 通信端口。
     * 自动发现要求各节点使用固定一致端口；port=0（系统分配）时无法定位对端。
     *
     * @return 发现目标端口（&lt;=0 表示不可用）
     */
    public int discoveryPort() {
        return port > 0 ? port : scatterPort;
    }

    /**
     * 对外宣告地址：announceHost 非空时优先，否则回落 host。
     *
     * @return 宣告地址
     */
    public String effectiveHost() {
        return StringUtils.isBlank(announceHost) ? host : announceHost;
    }
}
