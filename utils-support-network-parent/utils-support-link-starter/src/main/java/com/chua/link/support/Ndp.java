package com.chua.link.support;

import com.chua.common.support.network.link.LinkAddress;
import com.chua.common.support.network.link.LinkEtherType;
import com.chua.common.support.network.link.LinkFrame;
import com.chua.common.support.network.link.LinkSocket;
import com.chua.common.support.network.link.LinkSocketOptions;

import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * IPv6 NDP（Neighbor Discovery Protocol）邻居探测门户。
 *
 * <p>与 ARP 对等：对候选 IPv6 地址发多播 Neighbor Solicitation（ICMPv6 type=135），
 * 监听 Neighbor Advertisement（type=136），收到即认为该地址在本 L2 段存在。
 * ICMPv6 校验和由 Java 计算（含 IPv6 伪首部）。</p>
 *
 * <p>纯 Java：基于 common 的 {@link LinkSocket} 门户收发以太网帧。链路层不可用时
 * 返回空映射（fail-open），调用方保留原候选集。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class Ndp {

    /**
     * IPv6 EtherType
     */
    public static final int ETHERTYPE = LinkEtherType.IPV6;
    /**
     * ICMPv6 Neighbor Solicitation
     */
    public static final int ICMPV6_NS = 135;
    /**
     * ICMPv6 Neighbor Advertisement
     */
    public static final int ICMPV6_NA = 136;
    /**
     * 被请求节点多播前缀 {@code ff02::1:ff00:0/104}
     */
    private static final byte[] SOLICITED_NODE_PREFIX = {
            (byte) 0xff, 0x02, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x01, (byte) 0xff, 0x00};

    Ndp() {
    }

    /**
     * 链路层门户是否可用。
     *
     * @return 可用返回 true
     */
    public static boolean isAvailable() {
        return LinkSocket.isAvailable();
    }

    /**
     * 由 IPv6 地址计算被请求节点多播 MAC：{@code 33:33:ff:XX:XX:XX}（后 3 字节取地址低 24 位）。
     *
     * @param address IPv6 地址
     * @return 多播 MAC
     */
    public static LinkAddress solicitedNodeMulticast(byte[] address) {
        if (address == null || address.length != 16) {
            throw new IllegalArgumentException("IPv6 地址必须 16 字节");
        }
        return LinkAddress.of(new byte[]{0x33, 0x33, (byte) 0xff, address[13], address[14], address[15]});
    }

    /**
     * 构造 ICMPv6 Neighbor Solicitation 载荷（不含以太网头）。
     *
     * @param sourceMac 源 MAC
     * @param sourceIp  源 IPv6（16 字节）
     * @param targetIp  目标 IPv6（16 字节）
     * @return ICMPv6 NS 报文（含伪首部计算出的校验和）
     */
    public static byte[] neighborSolicitation(LinkAddress sourceMac, byte[] sourceIp, byte[] targetIp) {
        if (sourceIp == null || sourceIp.length != 16 || targetIp == null || targetIp.length != 16) {
            throw new IllegalArgumentException("IPv6 地址必须 16 字节");
        }
        byte[] icmp = new byte[24];
        icmp[0] = (byte) ICMPV6_NS;
        icmp[1] = 0; // code
        icmp[2] = 0; // checksum placeholder
        icmp[3] = 0;
        // reserved (4 bytes) 已是 0
        System.arraycopy(targetIp, 0, icmp, 8, 16);
        // 源链路层地址选项：type=1, len=1, sourceMac（追加 8 字节）
        byte[] withOption = new byte[32];
        System.arraycopy(icmp, 0, withOption, 0, 24);
        withOption[24] = 1; // Source link-layer address
        withOption[25] = 1; // length in 8-byte units
        System.arraycopy(sourceMac.toBytes(), 0, withOption, 26, 6);
        int checksum = icmpv6Checksum(sourceIp, targetIp, withOption);
        withOption[2] = (byte) (checksum >>> 8);
        withOption[3] = (byte) checksum;
        return withOption;
    }

    /**
     * 从 ICMPv6 Neighbor Advertisement 中取目标 IPv6。
     *
     * @param frame 以太网帧
     * @return 目标 IPv6（16 字节）；非 NA 返回 null
     */
    public static byte[] advertisementTarget(LinkFrame frame) {
        if (frame == null || frame.etherType() != ETHERTYPE) {
            return null;
        }
        byte[] payload = frame.payload();
        if (payload.length < 40) {
            return null;
        }
        // IPv6 基本头：40 字节；nextHeader=58 表示 ICMPv6
        if ((payload[6] & 0xFF) != 58) {
            return null;
        }
        int icmpOffset = 40;
        if ((payload[icmpOffset] & 0xFF) != ICMPV6_NA || payload.length < icmpOffset + 24) {
            return null;
        }
        byte[] target = new byte[16];
        System.arraycopy(payload, icmpOffset + 8, target, 0, 16);
        return target;
    }

    /**
     * 在指定网卡对一批 IPv6 候选做 NDP 探测。
     *
     * @param deviceName 网卡名称
     * @param sourceIp   本机 IPv6（16 字节）
     * @param targets    候选 IPv6（每个 16 字节）
     * @param waitMillis 等待窗口毫秒
     * @return 有应答的地址（点分十六进制）→ 源 MAC
     * @throws IOException 网卡不存在或链路层不可用
     */
    public static Map<String, LinkAddress> probe(String deviceName, byte[] sourceIp,
                                                 List<byte[]> targets, int waitMillis) throws IOException {
        Map<String, LinkAddress> answers = new LinkedHashMap<>();
        if (!isAvailable() || sourceIp == null || sourceIp.length != 16 || targets == null || targets.isEmpty()) {
            return answers;
        }
        LinkSocketOptions options = LinkSocketOptions.builder()
                .deviceName(deviceName)
                .etherType(ETHERTYPE)
                .readTimeoutMillis(Math.min(waitMillis, 1000))
                .build();
        try (LinkSocket socket = LinkSocket.open(options)) {
            LinkAddress sourceMac = socket.localAddress();
            if (sourceMac == null) {
                return answers;
            }
            for (byte[] target : targets) {
                if (target == null || target.length != 16) {
                    continue;
                }
                byte[] icmp = neighborSolicitation(sourceMac, sourceIp, target);
                // IPv6 基本头
                byte[] packet = new byte[40 + icmp.length];
                packet[0] = 0x60; // version 6
                packet[4] = (byte) (icmp.length >>> 8);
                packet[5] = (byte) icmp.length;
                packet[6] = 58; // ICMPv6
                packet[7] = (byte) 255; // hop limit
                System.arraycopy(sourceIp, 0, packet, 8, 16);
                System.arraycopy(solicitedNodeIp(target), 0, packet, 24, 16);
                System.arraycopy(icmp, 0, packet, 40, icmp.length);
                socket.send(new LinkFrame(solicitedNodeMulticast(target), sourceMac, ETHERTYPE, packet));
            }
            long deadline = System.currentTimeMillis() + waitMillis;
            while (answers.size() < targets.size() && System.currentTimeMillis() < deadline) {
                LinkFrame frame = socket.receive(500);
                byte[] target = advertisementTarget(frame);
                if (target != null) {
                    answers.putIfAbsent(ipv6Text(target), frame.source());
                }
            }
        }
        return answers;
    }

    /**
     * 计算被请求节点 IPv6 多播地址（ff02::1:ffXX:XXXX）。
     *
     * @param target 目标 IPv6（16 字节）
     * @return 被请求节点多播 IPv6
     */
    private static byte[] solicitedNodeIp(byte[] target) {
        byte[] ip = SOLICITED_NODE_PREFIX.clone();
        ip[13] = target[13];
        ip[14] = target[14];
        ip[15] = target[15];
        return ip;
    }

    /**
     * IPv6 地址转十六进制文本（简写形式）。
     *
     * @param ip 16 字节
     * @return 文本
     */
    private static String ipv6Text(byte[] ip) {
        StringBuilder sb = new StringBuilder(39);
        for (int i = 0; i < 16; i += 2) {
            if (i > 0) {
                sb.append(':');
            }
            sb.append(Integer.toHexString(((ip[i] & 0xFF) << 8) | (ip[i + 1] & 0xFF)));
        }
        return sb.toString();
    }

    /**
     * 计算 ICMPv6 校验和（含 IPv6 伪首部）。
     *
     * @param sourceIp 源 IPv6
     * @param destIp   目的 IPv6
     * @param icmp     ICMPv6 报文（校验和字段须为 0）
     * @return 16 位校验和
     */
    private static int icmpv6Checksum(byte[] sourceIp, byte[] destIp, byte[] icmp) {
        byte[] pseudo = new byte[40 + icmp.length];
        System.arraycopy(sourceIp, 0, pseudo, 0, 16);
        System.arraycopy(destIp, 0, pseudo, 16, 16);
        pseudo[32] = (byte) (icmp.length >>> 24);
        pseudo[33] = (byte) (icmp.length >>> 16);
        pseudo[34] = (byte) (icmp.length >>> 8);
        pseudo[35] = (byte) icmp.length;
        pseudo[39] = 58; // next header: ICMPv6
        System.arraycopy(icmp, 0, pseudo, 40, icmp.length);
        return LinkProtocolBytes.internetChecksum(pseudo);
    }
}
