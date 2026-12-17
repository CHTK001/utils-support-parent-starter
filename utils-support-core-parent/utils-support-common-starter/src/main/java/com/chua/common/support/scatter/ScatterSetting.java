package com.chua.common.support.scatter;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.dns.DnsProvider;
import com.chua.common.support.network.dns.DnsServerProvider;
import com.chua.common.support.network.tcp.TcpClient;
import com.chua.common.support.network.tcp.TcpServer;
import lombok.Data;
import java.util.List;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.CollectionUtils;

/**
 * scatter 配置。
 *
 * <p><b>发现方式二选一</b>：</p>
 * <ul>
 *   <li>自动发现（默认）：未配置 {@code seeds} 且 {@code autoDiscovery=true}。
 *       tcp（默认协议）按网段 gossip 扫描，{@code subnet} 为空时默认本机同网段；
 *       udp 则为多播 + 广播宣告（{@code multicastGroup}）；</li>
 *   <li>seed 引导模式：{@code seeds} 非空，仅与 seed 同步 hash、seed 扩散、最小 nodeId 选举。</li>
 * </ul>
 *
 * <p><b>SPI 注入</b>（未启动前设置）：{@code spiName} 指定实现（如 "tcp"/"vertx-tcp"），
 * 或直接注入 {@code server}/{@code client} 实现对象；都为空则默认 jdk 实现。</p>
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
     * SPI 实现名（如 "tcp"/"vertx-tcp"），空则默认 jdk
     */
    private String spiName;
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
     * DNS 服务发现模式：zone 域名（如 "scatter.local"），非空即启用 DNS 发现
     * （SRV/TXT/A 记录承载节点表，优先级高于 udp/tcp 自动发现）。
     */
    private String dnsZone;
    /**
     * DNS 服务器地址（host 或 host:port，如 "127.0.0.1:5353"），供解析器定向查询；
     * 空则走系统默认解析链路。
     */
    private String dnsServerAddress;
    /**
     * DNS 解析器 SPI 名（如 "jndi"；可扩展 dnsjava/netty-dns/doh），默认 jndi
     */
    private String dnsResolverName = "jndi";
    /**
     * DNS 发现模式下发布自身记录的 TTL（秒）
     */
    private int dnsTtl = 30;
    /**
     * 本地内嵌 DNS 服务端（DNS 发现记录发布通道一：直写内存表，优先于 dnsProvider）
     */
    private transient DnsServerProvider dnsServerProvider;
    /**
     * 内嵌 DNS 服务端 SPI 名（如 simple/dnsjava）：未注入实例时按名经门户创建并启动
     */
    private String dnsServerName;
    /**
     * 云 DNS 提供者（DNS 发现记录发布通道二：记录管理 API，启动时登记一次）
     */
    private transient DnsProvider dnsProvider;
    /**
     * 云 DNS 记录管理器 SPI 名（如 cloudflare）：未注入实例时按名经门户创建
     */
    private String dnsPublisherName;
    /**
     * 按名创建内嵌 DNS 服务端时的监听端口（默认 53；0 表示由系统分配，仅建议测试）
     */
    private int dnsServerPort = 53;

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
     * 是否 seed 引导模式（seeds 非空；与自动发现二选一，seeds 优先）。
     *
     * @return 是否成功（true 表示成功）
     */
    public boolean isSeedMode() {
        return CollectionUtils.isNotEmpty(seeds);
    }

    /**
     * 是否 DNS 服务发现模式（dnsZone 非空；优先级高于 udp/tcp 自动发现）。
     *
     * @return 是否 DNS 模式（true 表示成功）
     */
    public boolean isDnsMode() {
        return StringUtils.isNotBlank(dnsZone);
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
