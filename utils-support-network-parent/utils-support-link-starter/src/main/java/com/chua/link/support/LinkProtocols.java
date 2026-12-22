package com.chua.link.support;

import com.chua.common.support.network.link.LinkSocket;

/**
 * 链路层协议统一门户。
 *
 * <p>所有协议都是纯 Java（基于 common 的 {@link LinkSocket}），本模块只提供编解码与
 * 轻量收发助手，不依赖原生实现模块。链路层不可用时 {@link #isAvailable()} 为 false，
 * 调用方须降级（fail-open），不得伪造邻居或状态。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class LinkProtocols {

    private LinkProtocols() {
    }

    /**
     * 链路层门户是否可用（决定 LLDP/NDP/DHCP 等需要收发的协议能否真跑）。
     *
     * @return 可用返回 true
     */
    public static boolean isAvailable() {
        return LinkSocket.isAvailable();
    }

    /**
     * LLDP 发现门户。
     *
     * @return LLDP 静态门户
     */
    public static Lldp lldp() {
        return LldpHolder.INSTANCE;
    }

    /**
     * CDP 被动解析门户。
     *
     * @return CDP 静态门户
     */
    public static Cdp cdp() {
        return CdpHolder.INSTANCE;
    }

    /**
     * LACP 被动解析门户。
     *
     * @return LACP 静态门户
     */
    public static Lacp lacp() {
        return LacpHolder.INSTANCE;
    }

    /**
     * IPv6 NDP 邻居探测门户。
     *
     * @return NDP 静态门户
     */
    public static Ndp ndp() {
        return NdpHolder.INSTANCE;
    }

    /**
     * WoL magic packet 构造门户。
     *
     * @return WoL 静态门户
     */
    public static Wol wol() {
        return WolHolder.INSTANCE;
    }

    private static final class LldpHolder {
        private static final Lldp INSTANCE = new Lldp();
    }

    private static final class CdpHolder {
        private static final Cdp INSTANCE = new Cdp();
    }

    private static final class LacpHolder {
        private static final Lacp INSTANCE = new Lacp();
    }

    private static final class NdpHolder {
        private static final Ndp INSTANCE = new Ndp();
    }

    private static final class WolHolder {
        private static final Wol INSTANCE = new Wol();
    }
}
