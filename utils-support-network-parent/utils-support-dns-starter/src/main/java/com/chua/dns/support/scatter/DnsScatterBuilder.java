package com.chua.dns.support.scatter;

import com.chua.common.support.network.dns.DnsProvider;
import com.chua.common.support.network.dns.DnsServerProvider;
import com.chua.common.support.scatter.Scatter;
import com.chua.common.support.scatter.ScatterBuilder;
import com.chua.common.support.scatter.ScatterSetting;
import com.chua.common.support.utils.StringUtils;

/**
 * DNS 发现的链式构建器（发现方式固定 {@code dns}；传输可选 tcp/udp）。
 *
 * <p>与通用 {@link ScatterBuilder} 相比只暴露 DNS 相关参数（zone / resolver /
 * 内嵌服务端 / 云记录管理器 / TTL），并且：</p>
 * <ul>
 *   <li>{@link #option(String, Object)} 只接受 {@code dns.*} 前缀，写别的提供者
 *       参数会直接抛 {@link IllegalArgumentException}；</li>
 *   <li>{@link #build()} 校验 {@code zone} 必填，端口范围与 TTL 在 setter 内校验。</li>
 * </ul>
 *
 * <pre>{@code
 * Scatter scatter = DnsScatterBuilder.dnsTcp()
 *         .nodeId("node-dns@127.0.0.1:19951")
 *         .groupId("dns-group")
 *         .host("127.0.0.1")
 *         .port(19951)
 *         .zone("scatter.local")
 *         .resolver("dnsjava")
 *         .server("dnsjava")
 *         .serverPort(5353)
 *         .build();
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class DnsScatterBuilder extends ScatterBuilder<DnsScatterBuilder> {

    private DnsScatterBuilder(String protocol) {
        super(protocol, new ScatterSetting());
        discovery("dns");
    }

    /**
     * 以 TCP 传输承载 DNS 发现。
     *
     * @return 构建器
     */
    public static DnsScatterBuilder dnsTcp() {
        return new DnsScatterBuilder("tcp");
    }

    /**
     * 以 UDP 传输承载 DNS 发现。
     *
     * @return 构建器
     */
    public static DnsScatterBuilder dnsUdp() {
        return new DnsScatterBuilder("udp");
    }

    /**
     * 设置发现 zone（必填，如 {@code scatter.local}）。
     *
     * @param zone zone 域名
     * @return 构建器
     */
    public DnsScatterBuilder zone(String zone) {
        option("dns.zone", requireText(zone, "zone"));
        return this;
    }

    /**
     * 解析器 SPI 名（{@code jndi} / {@code dnsjava}）。
     *
     * @param resolverName 解析器名
     * @return 构建器
     */
    public DnsScatterBuilder resolver(String resolverName) {
        option("dns.resolver", requireText(resolverName, "resolver"));
        return this;
    }

    /**
     * 内嵌 DNS 服务端 SPI 名（{@code simple} / {@code dnsjava}）。
     *
     * @param serverName 服务端 SPI 名
     * @return 构建器
     */
    public DnsScatterBuilder server(String serverName) {
        option("dns.server", requireText(serverName, "server"));
        return this;
    }

    /**
     * 云 DNS 记录管理器 SPI 名（如 {@code cloudflare}）；与 {@link #server(String)} 二选一。
     *
     * @param publisherName 记录管理器 SPI 名
     * @return 构建器
     */
    public DnsScatterBuilder publisher(String publisherName) {
        option("dns.publisher", requireText(publisherName, "publisher"));
        return this;
    }

    /**
     * 解析器定向查询的 DNS 服务器地址（{@code host} 或 {@code host:port}）。
     *
     * @param address 地址
     * @return 构建器
     */
    public DnsScatterBuilder serverAddress(String address) {
        option("dns.server-address", requireText(address, "serverAddress"));
        return this;
    }

    /**
     * 按名创建内嵌服务端时的监听端口（0 表示系统分配）。
     *
     * @param port 端口
     * @return 构建器
     */
    public DnsScatterBuilder serverPort(int port) {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("dns.server-port 越界: " + port + "（允许 0~65535）");
        }
        option("dns.server-port", port);
        return this;
    }

    /**
     * 自身记录 TTL（秒）。
     *
     * @param ttl 秒数
     * @return 构建器
     */
    public DnsScatterBuilder ttl(int ttl) {
        if (ttl < 1 || ttl > 86400) {
            throw new IllegalArgumentException("dns.ttl 越界: " + ttl + "（允许 1~86400 秒）");
        }
        option("dns.ttl", ttl);
        return this;
    }

    /**
     * 直接注入内嵌 DNS 服务端实例。
     *
     * @param server 服务端实例
     * @return 构建器
     */
    public DnsScatterBuilder dnsServer(DnsServerProvider server) {
        if (server == null) {
            throw new IllegalArgumentException("dns.server-instance 不能为 null");
        }
        option("dns.server-instance", server);
        return this;
    }

    /**
     * 直接注入云 DNS 记录管理器实例。
     *
     * @param publisher 记录管理器实例
     * @return 构建器
     */
    public DnsScatterBuilder dnsPublisher(DnsProvider publisher) {
        if (publisher == null) {
            throw new IllegalArgumentException("dns.publisher-instance 不能为 null");
        }
        option("dns.publisher-instance", publisher);
        return this;
    }

    @Override
    public DnsScatterBuilder option(String key, Object value) {
        if (key == null || !key.startsWith("dns.")) {
            throw new IllegalArgumentException("DNS 发现不支持该配置项: " + key
                    + "（只允许 dns.* 前缀；KCP 参数请用 KcpScatterBuilder）");
        }
        super.option(key, value);
        return this;
    }

    @Override
    public Scatter build() {
        if (StringUtils.isBlank(setting.option("dns.zone", ""))) {
            throw new IllegalStateException("DNS 发现必须设置 zone(..)（如 scatter.local）");
        }
        return super.build();
    }

    private static String requireText(String value, String name) {
        if (StringUtils.isBlank(value)) {
            throw new IllegalArgumentException("dns." + name + " 不能为空");
        }
        return value.trim();
    }
}
