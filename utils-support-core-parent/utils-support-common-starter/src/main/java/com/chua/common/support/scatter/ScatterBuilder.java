package com.chua.common.support.scatter;

import com.chua.common.support.network.dns.DnsProvider;
import com.chua.common.support.network.dns.DnsServerProvider;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.tcp.TcpClient;
import com.chua.common.support.network.tcp.TcpServer;
import com.chua.common.support.scatter.discovery.AbstractScatterDiscovery;
import com.chua.common.support.scatter.discovery.DnsScatterDiscovery;
import com.chua.common.support.scatter.discovery.RouteModeDiscovery;
import com.chua.common.support.scatter.discovery.SeedModeDiscovery;
import com.chua.common.support.scatter.discovery.UdpBroadcastDiscovery;
import com.chua.common.support.scatter.node.ScatterNodeHandler;
import com.chua.common.support.scatter.node.ScatterTcpNodeServer;
import com.chua.common.support.scatter.node.ScatterNodeServer;
import com.chua.common.support.scatter.node.ScatterTcpNodeServer;
import com.chua.common.support.scatter.node.UdpScatterNodeServer;

/**
 * scatter 构建器（仅 tcp/udp 两协议）。
 *
 * <p>SPI 注入（未启动前）：{@code spiName} 指定实现（如 "tcp"/"vertx-tcp"），
 * 或直接注入 {@code server}/{@code client} 实现对象；都为空则默认 jdk 实现。</p>
 *
 * @param <B> 构建器自身类型
 * @author CH
 * @since 4.0.0.42
 */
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
     * DNS 服务发现：设置 zone 域名（如 "scatter.local"），非空即启用 DNS 发现。
     * @param zone zone 域名，不允许为 null
     * @return B 对象
     */
    public B dnsZone(String zone) {
        setting.setDnsZone(zone);
        return (B) this;
    }

    /**
     * DNS 服务发现：解析器定向查询的 DNS 服务器地址（host 或 host:port）。
     * @param address DNS 服务器地址，不允许为 null
     * @return B 对象
     */
    public B dnsServerAddress(String address) {
        setting.setDnsServerAddress(address);
        return (B) this;
    }

    /**
     * DNS 服务发现：解析器 SPI 名（jndi/dnsjava/netty-dns/doh 等），默认 jndi。
     * @param resolverName 解析器名，不允许为 null
     * @return B 对象
     */
    public B dnsResolverName(String resolverName) {
        setting.setDnsResolverName(resolverName);
        return (B) this;
    }

    /**
     * DNS 服务发现：发布自身记录的 TTL（秒）。
     * @param ttl TTL 秒数
     * @return B 对象
     */
    public B dnsTtl(int ttl) {
        setting.setDnsTtl(ttl);
        return (B) this;
    }

    /**
     * DNS 服务发现：注入本地内嵌 DNS 服务端（记录直写内存表，优先于云 DNS）。
     * @param dnsServer 内嵌 DNS 服务端，不允许为 null
     * @return B 对象
     */
    public B dnsServer(DnsServerProvider dnsServer) {
        setting.setDnsServerProvider(dnsServer);
        return (B) this;
    }

    /**
     * DNS 服务发现：注入云 DNS 记录管理器（启动时登记一次自身记录）。
     * @param dnsProvider 云 DNS 提供者，不允许为 null
     * @return B 对象
     */
    public B dnsPublisher(DnsProvider dnsProvider) {
        setting.setDnsProvider(dnsProvider);
        return (B) this;
    }

    /**
     * DNS 服务发现：按 SPI 名创建内嵌 DNS 服务端（不注入实例时生效，如 simple/dnsjava）。
     * @param serverName 服务端 SPI 名，不允许为 null
     * @return B 对象
     */
    public B dnsServerName(String serverName) {
        setting.setDnsServerName(serverName);
        return (B) this;
    }

    /**
     * DNS 服务发现：按 SPI 名创建云 DNS 记录管理器（不注入实例时生效，如 cloudflare）。
     * @param publisherName 云 DNS 实现名，不允许为 null
     * @return B 对象
     */
    public B dnsPublisherName(String publisherName) {
        setting.setDnsPublisherName(publisherName);
        return (B) this;
    }

    /**
     * DNS 服务发现：按名创建内嵌 DNS 服务端时的监听端口（默认 53）。
     * @param port 监听端口
     * @return B 对象
     */
    public B dnsServerPort(int port) {
        setting.setDnsServerPort(port);
        return (B) this;
    }

    /**
     * 构建节点服务端。
     *
     * @param handler 帧处理器（discovery）
     * @return 节点服务端
     */
    public ScatterNodeServer buildNodeServer(ScatterNodeHandler handler) {
        ServerSetting serverSetting = ServerSetting.defaults();
        serverSetting.setHost(setting.getHost());
        serverSetting.setPort(setting.getPort());
        serverSetting.setProtocol(setting.getProtocol());
        serverSetting.setBacklog(2048);
        // 缩短 readTimeout：与 scatter timeoutMillis 一致，确保健康检查能快速检测到对端下线
        serverSetting.setReadTimeout((int) Math.min(setting.getTimeoutMillis(), 3000L));
        if ("udp".equalsIgnoreCase(setting.getProtocol())) {
            return new ScatterNodeServerWrapper(
                    new UdpScatterNodeServer(serverSetting, handler, setting.getMulticastGroup()), setting);
        }
        return new ScatterNodeServerWrapper(
                new ScatterTcpNodeServer(serverSetting, handler), setting);
    }

    /**
     * 构建远程客户端（短连接）。
     *
     * @return 远程客户端
     */
    public ScatterRemoteClient buildRemoteClient() {
        if (setting.getClient() != null) {
            ScatterSyncHelper.setCustomClient(setting.getClient());
        }
        if (setting.getSpiName() != null && !setting.getSpiName().isBlank()) {
            return com.chua.common.support.spi.ServiceProvider.of(ScatterRemoteClient.class)
                    .getNewExtension(setting.getSpiName(), setting);
        }
        if ("udp".equalsIgnoreCase(setting.getProtocol())) {
            return new UdpScatterRemoteClient();
        }
        return new TcpScatterRemoteClient();
    }

    /**
     * 构建发现服务（按发现方式选择：seed 引导 / DNS 服务发现 / udp 多播广播自动发现 / tcp 网段自动发现）。
     *
     * @return 发现服务
     */
    public AbstractScatterDiscovery buildDiscovery() {
        AbstractScatterDiscovery discovery;
        if (setting.isSeedMode()) {
            // seed 引导模式
            discovery = new SeedModeDiscovery(setting);
        } else if (setting.isDnsMode()) {
            // DNS 服务发现：SRV/TXT/A 记录承载节点表（跨网段/跨机房场景）
            discovery = new DnsScatterDiscovery(setting)
                    .dnsServer(setting.getDnsServerProvider())
                    .dnsPublisher(setting.getDnsProvider());
        } else if (setting.isAutoDiscovery()
                && "udp".equalsIgnoreCase(setting.getProtocol())) {
            // udp 自动发现：多播 + 广播宣告
            discovery = new UdpBroadcastDiscovery(setting);
        } else {
            // tcp 自动发现（subnet 为空时默认本机同网段）；autoDiscovery=false 时退化为独立节点
            discovery = new RouteModeDiscovery(setting);
        }
        discovery.remoteClient(buildRemoteClient());
        return discovery;
    }

    /**
     * 聚合入口：构建完整 scatter（discovery + nodeServer 组装）。
     *
     * @return Scatter 聚合实例
     */
    public Scatter build() {
        return new DefaultScatter(this);
    }

    /**
     * 节点服务端包装：桥接 ScatterNodeServer 接口。
     */
    private static final class ScatterNodeServerWrapper implements ScatterNodeServer {
        private final AutoCloseable delegate;
        private final ScatterSetting setting;

        /**
         * Scatter Node Server Wrapper
         * @param delegate 参数
         * @param setting 参数
         * @return 返回值
        */
        ScatterNodeServerWrapper(AutoCloseable delegate, ScatterSetting setting) {
            this.delegate = delegate;
            this.setting = setting;
        }

        @Override
        public void start() throws Exception {
            if (delegate instanceof com.chua.common.support.network.server.Server s) {
                s.start();
            } else if (delegate instanceof Runnable r) {
                r.run();
            }
        }

        @Override
        public void stop() throws Exception {
            if (delegate instanceof com.chua.common.support.network.server.Server s) {
                s.stop();
            } else {
                delegate.close();
            }
        }

        @Override
        public int getPort() {
            if (delegate instanceof com.chua.common.support.network.server.Server s) {
                return s.getPort();
            }
            return setting.getPort();
        }
    }
}