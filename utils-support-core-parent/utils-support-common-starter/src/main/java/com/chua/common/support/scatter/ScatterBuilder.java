package com.chua.common.support.scatter;

import com.chua.common.support.network.tcp.TcpClient;
import com.chua.common.support.network.tcp.TcpServer;
import com.chua.common.support.scatter.discovery.AbstractScatterDiscovery;
import com.chua.common.support.scatter.discovery.RouteModeDiscovery;
import com.chua.common.support.scatter.discovery.ScatterDiscoveryProvider;
import com.chua.common.support.scatter.node.ScatterNodeHandler;
import com.chua.common.support.scatter.node.ScatterNodeServer;
import com.chua.common.support.scatter.node.ScatterNodeServerProvider;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.utils.StringUtils;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * scatter 构建器。
 *
 * <p>三处 SPI 边界：发现方式 {@code ScatterDiscoveryProvider}、节点服务端
 * {@code ScatterNodeServerProvider}（tcp/udp 均为实现）、远程客户端
 * {@code ScatterRemoteClient}。本类不认识具体协议实现，新增传输 = 引入一个
 * 注册了对应 SPI 的 starter。</p>
 *
 * <p>SPI 注入（未启动前）：{@code discovery}/{@code nodeServerName}/{@code spiName}
 * 指定实现名（默认按 {@code protocol}），{@code client} 可注入供 {@code ScatterSyncHelper} 复用。</p>
 *
 * @param <B> 构建器自身类型
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@SuppressWarnings("unchecked")
public abstract class ScatterBuilder<B extends ScatterBuilder<B>> {

    protected final ScatterSetting setting;

    /**
     * 构造方法，创建 ScatterBuilder 实例。
     *
     * @param protocol 方法入参 protocol
     */
    protected ScatterBuilder(String protocol) {
        this(protocol, new ScatterSetting());
    }

    /**
     * 构造方法，创建 ScatterBuilder 实例。
     *
     * @param protocol 方法入参 protocol
     * @param setting 方法入参 setting
     */
    protected ScatterBuilder(String protocol, ScatterSetting setting) {
        this.setting = setting == null ? new ScatterSetting() : setting;
        this.setting.setProtocol(protocol);
    }

    /**
     * udp。
     *
     * @return UdpScatterBuilder 对象
     */
    public static UdpScatterBuilder udp() {
        return new UdpScatterBuilder();
    }

    /**
     * tcp。
     *
     * @return TcpScatterBuilder 对象
     */
    public static TcpScatterBuilder tcp() {
        return new TcpScatterBuilder();
    }

    /**
     * 节点ID。
     *
     * @param nodeId 节点ID，不允许为 null
     * @return B 对象
     */
    public B nodeId(String nodeId) {
        setting.setNodeId(nodeId);
        return (B) this;
    }

    /**
     * 分组ID。
     *
     * @param groupId 分组ID，不允许为 null
     * @return B 对象
     */
    public B groupId(String groupId) {
        setting.setGroupId(groupId);
        return (B) this;
    }

    /**
     * 主机。
     *
     * @param host 主机，不允许为 null
     * @return B 对象
     */
    public B host(String host) {
        setting.setHost(host);
        return (B) this;
    }

    /**
     * 端口。
     *
     * @param port 端口，不允许为 null
     * @return B 对象
     */
    public B port(int port) {
        setting.setPort(port);
        return (B) this;
    }

    /**
     * announce主机。
     *
     * @param announceHost announce主机，不允许为 null
     * @return B 对象
     */
    public B announceHost(String announceHost) {
        setting.setAnnounceHost(announceHost);
        return (B) this;
    }

    /**
     * 服务路径。
     *
     * @param servicePath 服务路径，不允许为 null
     * @return B 对象
     */
    public B servicePath(String servicePath) {
        setting.setServicePath(servicePath);
        return (B) this;
    }

    /**
     * 路由模式：设置网段（如 "192.168.1.0/24"）。
     * @param subnet 方法入参 subnet
     * @return B 对象
     */
    public B subnet(String subnet) {
        setting.setSubnet(subnet);
        return (B) this;
    }

    /**
     * 自动发现开关（与 seeds 二选一，seeds 优先）。默认 true：tcp 本机同网段扫描 / udp 多播+广播。
     * @param autoDiscovery 是否自动发现
     * @return B 对象
     */
    public B autoDiscovery(boolean autoDiscovery) {
        setting.setAutoDiscovery(autoDiscovery);
        return (B) this;
    }

    /**
     * UDP 自动发现多播组地址（protocol=udp 时生效）。
     * @param multicastGroup 多播组地址，不允许为 null
     * @return B 对象
     */
    public B multicastGroup(String multicastGroup) {
        setting.setMulticastGroup(multicastGroup);
        return (B) this;
    }

    /**
     * 宣告载荷模式：{@code self}（默认，只带自身条目）/ {@code table}（全量服务表）。
     *
     * @param announceMode 模式名
     * @return B 对象
     */
    public B announceMode(String announceMode) {
        setting.setAnnounceMode(announceMode);
        return (B) this;
    }

    /**
     * 宣告突发次数（UDP 单包易丢，多播/广播连发若干次更稳）；1 表示单发。
     *
     * @param announceBurst 突发次数（&lt;=0 视为 1）
     * @return B 对象
     */
    public B announceBurst(int announceBurst) {
        setting.setAnnounceBurst(announceBurst);
        return (B) this;
    }

    /**
     * 宣告突发间隔毫秒。
     *
     * @param millis 间隔毫秒
     * @return B 对象
     */
    public B announceBurstIntervalMillis(long millis) {
        setting.setAnnounceBurstIntervalMillis(millis);
        return (B) this;
    }

    /**
     * UDP 多播 TTL（hop limit）；1 表示只在本地子网内扩散，0 表示沿用系统默认。
     *
     * @param ttl TTL
     * @return B 对象
     */
    public B multicastTtl(int ttl) {
        setting.setMulticastTtl(ttl);
        return (B) this;
    }

    /**
     * 是否按网卡逐个收发多播（多网卡/多宿主机必需），默认 true。
     *
     * @param perInterface true 表示每块可用网卡各建一个 socket
     * @return B 对象
     */
    public B multicastPerInterface(boolean perInterface) {
        setting.setMulticastPerInterface(perInterface);
        return (B) this;
    }

    /**
     * 网段扫描并发数（route 模式；0 = 按核数推导，{@code min(32, 4×核数)} 且下限 8）。
     *
     * @param concurrency 并发数
     * @return B 对象
     */
    public B scanConcurrency(int concurrency) {
        setting.setScanConcurrency(concurrency);
        return (B) this;
    }

    /**
     * 网段扫描单台探测超时毫秒（route 模式；0 = 取 {@code min(timeoutMillis, 300)}）。
     *
     * @param millis 超时毫秒
     * @return B 对象
     */
    public B scanProbeTimeoutMillis(long millis) {
        setting.setScanProbeTimeoutMillis(millis);
        return (B) this;
    }

    /**
     * 网段扫描预过滤实现名（route 模式）：{@code none}（默认，不过滤）/ {@code arp}。
     *
     * <p>预过滤只减不增，且必须 fail-open；ARP 跨不过路由器，默认只对同广播域候选生效，
     * seed 模式不启用本项。</p>
     *
     * @param name 实现名
     * @return B 对象
     */
    public B scanPrefilter(String name) {
        setting.setScanPrefilter(name);
        return (B) this;
    }

    /**
     * 是否只对同广播域候选启用预过滤（默认 true）。
     *
     * @param sameBroadcastOnly true 表示校验候选与本机同网段
     * @return B 对象
     */
    public B scanPrefilterSameBroadcastOnly(boolean sameBroadcastOnly) {
        setting.setScanPrefilterSameBroadcastOnly(sameBroadcastOnly);
        return (B) this;
    }

    /**
     * 预过滤等待预算毫秒（主动探测后等邻居表回填；0 由实现决定）。
     *
     * @param millis 预算毫秒
     * @return B 对象
     */
    public B scanPrefilterTimeoutMillis(long millis) {
        setting.setScanPrefilterTimeoutMillis(millis);
        return (B) this;
    }

    /**
     * 预过滤等待预算毫秒（允许传 long；与 {@link #scanPrefilterTimeoutMillis(long)} 同义）。
     *
     * @param millis 预算毫秒
     * @return B 对象
     */
    public B scanPrefilterTimeoutMillis(int millis) {
        return scanPrefilterTimeoutMillis((long) millis);
    }

    /**
     * seed 引导模式：设置 seed 地址列表。
     * @param addresses 方法入参 addresses
     * @return B 对象
     */
    public B seeds(String... addresses) {
        setting.setSeeds(java.util.Arrays.asList(addresses));
        return (B) this;
    }

    /**
     * seeds。
     *
     * @param addresses 方法入参 addresses
     * @return B 对象
     */
    public B seeds(java.util.List<String> addresses) {
        setting.setSeeds(addresses);
        return (B) this;
    }

    /**
     * SPI 实现名（如 "tcp"/"vertx-tcp"），空则默认 jdk。
     * @param spiName spi名称，不允许为 null
     * @return B 对象
     */
    public B spiName(String spiName) {
        setting.setSpiName(spiName);
        return (B) this;
    }

    /**
     * 节点服务端 SPI 名（如 "tcp"/"udp"）；空则按 {@code protocol} 取同名实现。
     *
     * @param nodeServerName 节点服务端 SPI 名
     * @return B 对象
     */
    public B nodeServerName(String nodeServerName) {
        setting.setNodeServerName(nodeServerName);
        return (B) this;
    }

    /**
     * 直接注入服务端实现对象（未启动）。
     * @param server 服务端，不允许为 null
     * @return B 对象
     */
    public B server(TcpServer server) {
        setting.setServer(server);
        return (B) this;
    }

    /**
     * 直接注入客户端实现对象（未启动）。
     * @param client 客户端，不允许为 null
     * @return B 对象
     */
    public B client(TcpClient client) {
        setting.setClient(client);
        return (B) this;
    }

    /**
     * autoDiscovery间隔。
     *
     * @param millis 毫秒数，不允许为 null
     * @return B 对象
     */
    public B autoDiscoveryInterval(long millis) {
        setting.setAutoDiscoveryIntervalMillis(millis);
        return (B) this;
    }

    /**
     * heartbeat间隔。
     *
     * @param millis 毫秒数，不允许为 null
     * @return B 对象
     */
    public B heartbeatInterval(long millis) {
        setting.setHeartbeatIntervalMillis(millis);
        return (B) this;
    }

    /**
     * fail移除数量。
     *
     * @param count 数量，不允许为 null
     * @return B 对象
     */
    public B failRemoveCount(int count) {
        setting.setFailRemoveCount(count);
        return (B) this;
    }

    /**
     * 超时时间毫秒数。
     *
     * @param millis 毫秒数，不允许为 null
     * @return B 对象
     */
    public B timeoutMillis(long millis) {
        setting.setTimeoutMillis(millis);
        return (B) this;
    }

    /**
     * persistenceEnabled。
     *
     * @param enabled enabled（布尔开关）
     * @return B 对象
     */
    public B persistenceEnabled(boolean enabled) {
        setting.setPersistenceEnabled(enabled);
        return (B) this;
    }

    /**
     * 持久化文件路径。
     * @param file 文件，不允许为 null
     * @return B 对象
     */
    public B persistenceFile(String file) {
        setting.setPersistenceFile(file);
        return (B) this;
    }

    /**
     * 指定发现提供者 SPI 名（{@code seed} / {@code udp} / {@code route} / {@code dns} 等）。
     *
     * <p>为空时按各实现的 {@code order()} + {@code supports(setting)} 自动选择；
     * 指定但未注册时告警并回落自动选择。</p>
     *
     * @param name 发现提供者 SPI 名，不允许为 null
     * @return B 对象
     */
    public B discovery(String name) {
        setting.setDiscovery(name);
        return (B) this;
    }

    /**
     * 设置发现提供者的自定义参数（scatter 核心不解释，由对应实现读取）。
     *
     * @param key   参数名（如 {@code dns.zone}）
     * @param value 参数值（字符串或实例对象）
     * @return B 对象
     */
    public B option(String key, Object value) {
        if (key != null && value != null) {
            setting.getOptions().put(key, value);
        }
        return (B) this;
    }

    /**
     * 构建节点服务端：按 {@code ScatterNodeServerProvider} SPI 选择（不硬编码 tcp/udp）。
     *
     * <p>显式 {@code nodeServerName} 优先，否则按 {@code protocol} 取同名实现；
     * 未注册时抛可读异常（不静默换协议，避免节点连不上对端）。</p>
     *
     * @param handler 帧处理器（discovery）
     * @return 节点服务端
     */
    public ScatterNodeServer buildNodeServer(ScatterNodeHandler handler) {
        String protocol = setting.getProtocol();
        String name = StringUtils.isBlank(setting.getNodeServerName())
                ? protocol : setting.getNodeServerName().trim();
        ScatterNodeServerProvider provider = ServiceProvider.of(ScatterNodeServerProvider.class)
                .getExtension(name);
        if (provider == null && !name.equalsIgnoreCase(protocol)) {
            provider = ServiceProvider.of(ScatterNodeServerProvider.class).getExtension(protocol);
        }
        if (provider == null) {
            // 历史行为：非 udp 的未知协议一律落到 tcp 节点服务端（如 protocol=vertx-tcp 只换客户端实现）
            String fallback = "udp".equalsIgnoreCase(protocol) ? "udp" : "tcp";
            provider = ServiceProvider.of(ScatterNodeServerProvider.class).getExtension(fallback);
            if (provider != null && !fallback.equalsIgnoreCase(protocol)) {
                log.warn("[Scatter] 节点服务端 SPI 未找到: {}，按历史行为回落 {}", name, fallback);
            }
        }
        if (provider == null) {
            throw new IllegalStateException("scatter 节点服务端 SPI 未找到: " + name
                    + "（按 protocol=" + protocol + " 与 tcp/udp 也未注册；请引入对应传输 starter）");
        }
        return provider.create(setting, handler);
    }

    /**
     * 构建远程客户端（短连接）：按 {@code ScatterRemoteClient} SPI 选择（tcp/udp 均为 SPI 实现）。
     *
     * @return 远程客户端
     */
    public ScatterRemoteClient buildRemoteClient() {
        if (setting.getClient() != null) {
            ScatterSyncHelper.setCustomClient(setting.getClient());
        }
        String protocol = setting.getProtocol();
        String name = StringUtils.isBlank(setting.getSpiName())
                ? protocol : setting.getSpiName().trim();
        ScatterRemoteClient client = newRemoteClient(name);
        if (client == null && !name.equalsIgnoreCase(protocol)) {
            client = newRemoteClient(protocol);
        }
        if (client != null) {
            return client;
        }
        log.warn("[Scatter] 远程客户端 SPI 未找到: {}，回落内置实现", name);
        if ("udp".equalsIgnoreCase(protocol)) {
            return new UdpScatterRemoteClient();
        }
        return new TcpScatterRemoteClient();
    }

    /**
     * 创建远程客户端：先按「实现名 + setting」构造（兼容需要配置的实现），
     * 失败再按无参构造（内置 tcp/udp 实现）。
     *
     * @param name SPI 名
     * @return 客户端；未注册或构造失败返回 null
     */
    private ScatterRemoteClient newRemoteClient(String name) {
        ServiceProvider<ScatterRemoteClient> provider = ServiceProvider.of(ScatterRemoteClient.class);
        try {
            ScatterRemoteClient client = provider.getNewExtension(name, setting);
            if (client != null) {
                return client;
            }
        } catch (RuntimeException e) {
            log.debug("[Scatter] 远程客户端 {} 带参构造失败，尝试无参: {}", name, e.getMessage());
        }
        try {
            return provider.getNewExtension(name);
        } catch (RuntimeException e) {
            log.debug("[Scatter] 远程客户端 {} 创建失败: {}", name, e.getMessage());
            return null;
        }
    }

    /**
     * 构建发现服务：按 {@code ScatterDiscoveryProvider} SPI 选择实现。
     *
     * <p>显式 {@link ScatterSetting#getDiscovery()} 命中优先；否则按实现的 {@code order()} +
     * {@code supports(setting)} 自动选择（内置 seed(0) &lt; dns(5) &lt; udp(10) &lt; route(MAX)）。
     * 全部不命中或指定实现未注册时回落内置 route（tcp 网段 gossip），并告警。</p>
     *
     * @return 发现服务
     */
    public AbstractScatterDiscovery buildDiscovery() {
        AbstractScatterDiscovery discovery = resolveDiscovery();
        discovery.remoteClient(buildRemoteClient());
        return discovery;
    }

    /**
     * 按 SPI 解析发现实现。
     *
     * @return 发现服务（兜底 route）
     */
    private AbstractScatterDiscovery resolveDiscovery() {
        ServiceProvider<ScatterDiscoveryProvider> providers =
                ServiceProvider.of(ScatterDiscoveryProvider.class);
        String explicit = setting.getDiscovery();
        if (explicit != null && !explicit.trim().isEmpty()) {
            ScatterDiscoveryProvider selected = providers.getExtension(explicit.trim());
            if (selected != null) {
                return selected.create(setting);
            }
            log.warn("[Scatter] 发现提供者未注册: {}（按内置支持度自动选择）", explicit);
        }
        List<ScatterDiscoveryProvider> candidates = new ArrayList<>(providers.list().values());
        candidates.sort(Comparator.comparingInt(ScatterDiscoveryProvider::order));
        for (ScatterDiscoveryProvider candidate : candidates) {
            try {
                if (candidate.supports(setting)) {
                    return candidate.create(setting);
                }
            } catch (RuntimeException e) {
                log.warn("[Scatter] 发现提供者 {} 判定失败: {}",
                        candidate.getClass().getSimpleName(), e.getMessage());
            }
        }
        log.warn("[Scatter] 无匹配的发现提供者，回落 tcp 网段 gossip");
        return new RouteModeDiscovery(setting);
    }

    /**
     * 聚合入口：构建完整 scatter（discovery + nodeServer 组装）。
     *
     * @return Scatter 聚合实例
     */
    public Scatter build() {
        return new DefaultScatter(this);
    }
}