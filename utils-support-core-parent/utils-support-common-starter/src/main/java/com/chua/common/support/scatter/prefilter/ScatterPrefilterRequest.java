package com.chua.common.support.scatter.prefilter;

import java.util.List;

/**
 * 预过滤请求（不可变数据载体）。
 *
 * @param hosts       候选主机（IPv4 点分十进制，已按网段展开）
 * @param port        后续探活使用的端口（预过滤实现通常不需要，但允许用它做 TCP 兜底）
 * @param localSubnet 本机所在网段（CIDR，如 {@code 192.168.1.0/24}），用于判定候选是否同广播域
 * @param timeoutMillis 预过滤允许的等待预算毫秒（含主动探测后的等待窗口）
 * @author CH
 * @since 4.0.0.51
 */
public record ScatterPrefilterRequest(List<String> hosts, int port,
                                      String localSubnet, long timeoutMillis) {

    /**
     * 紧凑构造器：防御性拷贝。
     */
    public ScatterPrefilterRequest {
        hosts = hosts == null ? List.of() : List.copyOf(hosts);
    }
}
