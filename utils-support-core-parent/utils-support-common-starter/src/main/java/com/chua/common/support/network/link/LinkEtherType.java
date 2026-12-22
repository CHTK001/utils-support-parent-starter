package com.chua.common.support.network.link;

import java.util.Locale;

/**
 * Ethernet（链路层）协议类型常量与名称转换。
 *
 * <p>{@link #ALL} 是 Linux {@code AF_PACKET} 原始套接字使用的伪协议号（{@code ETH_P_ALL}，
 * 接收全部以太网类型）；其余为 IEEE 注册的 EtherType。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class LinkEtherType {

    /**
     * 所有以太网类型（Linux ETH_P_ALL，仅用于绑定接收，不是真实 EtherType）
     */
    public static final int ALL = 0x0003;

    /**
     * IPv4
     */
    public static final int IPV4 = 0x0800;

    /**
     * ARP
     */
    public static final int ARP = 0x0806;

    /**
     * RARP
     */
    public static final int RARP = 0x8035;

    /**
     * IEEE 802.1Q VLAN
     */
    public static final int VLAN = 0x8100;

    /**
     * IPv6
     */
    public static final int IPV6 = 0x86DD;

    /**
     * PPPoE Discovery
     */
    public static final int PPPOE_DISCOVERY = 0x8863;

    /**
     * PPPoE Session
     */
    public static final int PPPOE_SESSION = 0x8864;

    /**
     * EAPOL（802.1X）
     */
    public static final int EAPOL = 0x888E;

    /**
     * IEEE 802.1ad QinQ（S-TAG）
     */
    public static final int QINQ = 0x88A8;

    /**
     * LLDP
     */
    public static final int LLDP = 0x88CC;

    /**
     * MACsec
     */
    public static final int MACSEC = 0x88E5;

    /**
     * 旧式 VLAN TPID
     */
    public static final int VLAN_LEGACY = 0x9100;

    private LinkEtherType() {
    }

    /**
     * 是否为 VLAN / QinQ 标签封装类型。
     *
     * @param etherType 以太类型
     * @return 802.1Q / 802.1ad / 0x9100 返回 true
     */
    public static boolean isVlanTag(int etherType) {
        return etherType == VLAN || etherType == QINQ || etherType == VLAN_LEGACY;
    }

    /**
     * 以太类型转可读名称（未知类型返回 {@code 0xXXXX}）。
     *
     * @param etherType 以太类型（0..65535）
     * @return 名称
     */
    public static String name(int etherType) {
        return switch (etherType) {
            case ALL -> "ALL(ETH_P_ALL)";
            case IPV4 -> "IPv4";
            case ARP -> "ARP";
            case RARP -> "RARP";
            case VLAN -> "802.1Q";
            case IPV6 -> "IPv6";
            case PPPOE_DISCOVERY -> "PPPoE-Discovery";
            case PPPOE_SESSION -> "PPPoE-Session";
            case EAPOL -> "EAPOL";
            case QINQ -> "802.1ad";
            case LLDP -> "LLDP";
            case MACSEC -> "MACsec";
            case VLAN_LEGACY -> "VLAN(0x9100)";
            default -> String.format(Locale.ROOT, "0x%04X", etherType & 0xFFFF);
        };
    }

    /**
     * 解析以太类型：支持十进制、{@code 0x} 十六进制与常见名称（不区分大小写）。
     *
     * @param text 文本
     * @return 以太类型（0..65535）
     * @throws IllegalArgumentException 无法解析或越界时
     */
    public static int parse(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("以太类型不能为空");
        }
        String value = text.trim();
        String lower = value.toLowerCase(Locale.ROOT);
        int named = switch (lower) {
            case "ipv4", "ip" -> IPV4;
            case "arp" -> ARP;
            case "rarp" -> RARP;
            case "vlan", "802.1q" -> VLAN;
            case "ipv6", "ip6" -> IPV6;
            case "qinq", "802.1ad" -> QINQ;
            case "lldp" -> LLDP;
            case "eapol" -> EAPOL;
            case "all", "eth_p_all" -> ALL;
            default -> -1;
        };
        if (named >= 0) {
            return named;
        }
        try {
            int parsed = lower.startsWith("0x")
                    ? Integer.parseInt(lower.substring(2), 16)
                    : Integer.parseInt(lower);
            if (parsed < 0 || parsed > 0xFFFF) {
                throw new IllegalArgumentException("以太类型超出 16 位范围: " + text);
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("非法以太类型: " + text, e);
        }
    }
}
