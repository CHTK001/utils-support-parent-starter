package com.chua.common.support.network.ip.pool;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * IP 池条目：一条可用的出口 IP（代理地址）。
 *
 * <p>条目由 {@link IpCollector} 采集器产出，由 {@link IpPool} 统一管理。
 * 调用方<b>不得</b>直接构造长期持有的引用语义——条目的所有权在池，
 * 借出后必须经 {@link IpPool#release(IpEntry, boolean)} 归还或失效。</p>
 *
 * <p><b>字段说明：</b></p>
 * <ul>
 *   <li>{@code host} — 代理主机名或 IP，不可为空</li>
 *   <li>{@code port} — 代理端口，1~65535</li>
 *   <li>{@code protocol} — 代理协议，{@code http}（默认）或 {@code socks5}</li>
 *   <li>{@code weight} — 轮换权重，{@code > 0}，仅 {@code WEIGHTED} 策略使用，默认 1</li>
 *   <li>{@code metadata} — 采集器附带的元数据（地区、到期时间等），不可变视图</li>
 * </ul>
 *
 * @param host     代理主机名或 IP
 * @param port     代理端口
 * @param protocol 代理协议（http / socks5）
 * @param weight   轮换权重
 * @param metadata 元数据，可能为空映射
 * @author CH
 * @since 4.0.0.51
 * @see IpPool
 * @see IpCollector
 */
public record IpEntry(String host, int port, String protocol, double weight, Map<String, String> metadata) {

    /**
     * HTTP 代理协议标识。
     */
    public static final String PROTOCOL_HTTP = "http";

    /**
     * SOCKS5 代理协议标识。
     */
    public static final String PROTOCOL_SOCKS5 = "socks5";

    /**
     * 紧凑构造器：校验必填项并规范化缺省值。
     *
     * <p>规则：host 为空或 port 越界直接失败（静默吞掉非法条目会让轮换
     * 带着坏地址反复重试）；protocol / weight 缺省回落默认值；
     * metadata 做防御性拷贝并剔除 null 键值。</p>
     */
    public IpEntry {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("IP 条目 host 不能为空");
        }
        if (port <= 0 || port > 65535) {
            throw new IllegalArgumentException("IP 条目 port 非法: " + port);
        }
        if (protocol == null || protocol.isBlank()) {
            protocol = PROTOCOL_HTTP;
        }
        if (weight <= 0) {
            weight = 1.0d;
        }
        Map<String, String> safe = new LinkedHashMap<>();
        if (metadata != null) {
            for (Map.Entry<String, String> e : metadata.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    safe.put(e.getKey(), e.getValue());
                }
            }
        }
        metadata = Map.copyOf(safe);
    }

    /**
     * 构造 HTTP 代理条目（权重默认 1，无元数据）。
     *
     * @param host 代理主机名或 IP
     * @param port 代理端口
     * @return IP 条目
     */
    public static IpEntry of(String host, int port) {
        return new IpEntry(host, port, PROTOCOL_HTTP, 1.0d, null);
    }

    /**
     * 构造指定协议的代理条目（权重默认 1，无元数据）。
     *
     * @param host     代理主机名或 IP
     * @param port     代理端口
     * @param protocol 代理协议（http / socks5），空视为 http
     * @return IP 条目
     */
    public static IpEntry of(String host, int port, String protocol) {
        return new IpEntry(host, port, protocol, 1.0d, null);
    }

    /**
     * 生成代理地址字符串，形如 {@code http://1.2.3.4:8080} 或 {@code socks5://1.2.3.4:1080}。
     *
     * <p>该字符串可直接赋给 {@code ChatClientSetting#proxy} 一类的既有代理配置字段，
     * 由客户端按 {@code http:// / socks5://} 前缀自行解析。</p>
     *
     * @return 代理地址字符串
     */
    public String proxyString() {
        return protocol + "://" + host + ":" + port;
    }

    /**
     * 生成条目唯一键（协议 + host + port），供池内去重。
     *
     * @return 唯一键
     */
    public String key() {
        return protocol + "://" + host + ":" + port;
    }

    /**
     * 是否为 SOCKS5 代理条目。
     *
     * @return true 表示 socks5 协议
     */
    public boolean isSocks5() {
        return PROTOCOL_SOCKS5.equalsIgnoreCase(protocol);
    }
}
