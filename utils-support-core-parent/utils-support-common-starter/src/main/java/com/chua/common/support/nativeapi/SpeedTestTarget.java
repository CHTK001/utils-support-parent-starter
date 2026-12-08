package com.chua.common.support.nativeapi;

import java.util.Objects;

/**
 * 测速目标。
 *
 * <p>LAN 目标由调用方显式配置；互联网目标由上层从 speedtest 节点清单解析后填入，
 * 本记录只描述「测向谁」，不区分来源。</p>
 *
 * @param ip       目标 IP / 主机名
 * @param port     目标端口（iperf3 默认 5201）
 * @param label    展示名（城市或 ISP 名称）
 * @param category 来源分类：ISP（电信/联通/移动）或 LAN
 * @param type     目标类型：LAN 或 INTERNET
 * @author CH
 * @since 4.0.0.51
 */
public record SpeedTestTarget(String ip, int port, String label, String category, TargetType type) {

    /**
     * 紧凑构造器：必填字段与端口合法性。
     */
    public SpeedTestTarget {
        Objects.requireNonNull(ip, "ip 不能为空");
        if (port <= 0 || port > 65535) {
            throw new IllegalArgumentException("端口非法: " + port);
        }
        if (type == null) {
            throw new IllegalArgumentException("type 不能为空");
        }
    }

    /**
     * 目标类型。
     */
    public enum TargetType {
        /**
         * 局域网目标（显式配置）。
         */
        LAN,
        /**
         * 互联网目标（来自 speedtest 节点清单）。
         */
        INTERNET
    }
}