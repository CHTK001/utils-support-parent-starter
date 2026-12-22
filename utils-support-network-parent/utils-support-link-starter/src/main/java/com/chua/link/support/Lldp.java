package com.chua.link.support;

import com.chua.common.support.network.link.LinkAddress;
import com.chua.common.support.network.link.LinkEtherType;
import com.chua.common.support.network.link.LinkFrame;
import com.chua.common.support.network.link.LinkSocket;
import com.chua.common.support.network.link.LinkSocketOptions;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * LLDP（Link Layer Discovery Protocol，IEEE 802.1AB）发现门户。
 *
 * <p>纯 Java：基于 common 的 {@link LinkSocket} 门户收发以太网帧，不依赖原生实现模块。
 * 目的 MAC 为 LLDP 组播 {@code 01:80:C2:00:00:0E}，EtherType 为 {@code 0x88CC}，
 * 载荷是一串 TLV（见 {@link LldpTlv}）。</p>
 *
 * <p>链路层不可用时（Windows/macOS 原生实现缺失）{@link #isAvailable()} 返回 false，
 * 调用方应降级；本门户不伪造邻居。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class Lldp {

    /**
     * LLDP 目的组播 MAC
     */
    public static final LinkAddress DESTINATION = LinkAddress.parse("01:80:C2:00:00:0E");
    /**
     * LLDP EtherType
     */
    public static final int ETHERTYPE = 0x88CC;

    Lldp() {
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
     * 构造 LLDP 帧（目的 MAC 固定，源 MAC 由调用方给定）。
     *
     * @param source 源 MAC
     * @param tlvs   TLV 列表（自动追加 End TLV）
     * @return 完整以太网帧
     */
    public static LinkFrame frame(LinkAddress source, List<LldpTlv> tlvs) {
        return new LinkFrame(DESTINATION, source, ETHERTYPE, LldpTlv.encode(tlvs));
    }

    /**
     * 从帧载荷解析邻居信息（系统名、端口描述、管理地址等 TLV 文本）。
     *
     * @param frame LLDP 帧
     * @return TLV 类型到文本的映射（按 TLV 顺序）
     */
    public static Map<Integer, String> parse(LinkFrame frame) {
        if (frame == null || frame.etherType() != ETHERTYPE) {
            return Map.of();
        }
        Map<Integer, String> result = new LinkedHashMap<>();
        for (LldpTlv tlv : LldpTlv.parse(frame.payload())) {
            if (tlv.type() == LldpTlv.TYPE_CHASSIS_ID || tlv.type() == LldpTlv.TYPE_PORT_ID
                    || tlv.type() == LldpTlv.TYPE_MANAGEMENT_ADDRESS) {
                result.put(tlv.type(), tlv.subAddressText());
            } else {
                result.put(tlv.type(), tlv.asText());
            }
        }
        return result;
    }

    /**
     * 在指定网卡发送一个 LLDP 帧并监听邻居应答（LLDP 是周期性组播宣告，
     * 这里只做一次「发送 + 有界监听」，调用方可循环调用）。
     *
     * @param deviceName 网卡名称
     * @param tlvs       本端 TLV
     * @param waitMillis 监听窗口毫秒
     * @return 收到的邻居帧（去重后按源 MAC），超时返回空列表
     * @throws IOException 网卡不存在或链路层不可用
     */
    public static Map<LinkAddress, Map<Integer, String>> discover(String deviceName,
                                                                  List<LldpTlv> tlvs,
                                                                  int waitMillis) throws IOException {
        LinkSocketOptions options = LinkSocketOptions.builder()
                .deviceName(deviceName)
                .etherType(ETHERTYPE)
                .promiscuous(true)
                .readTimeoutMillis(Math.min(waitMillis, 1000))
                .build();
        Map<LinkAddress, Map<Integer, String>> neighbors = new LinkedHashMap<>();
        try (LinkSocket socket = LinkSocket.open(options)) {
            LinkAddress source = socket.localAddress();
            if (source != null) {
                socket.send(frame(source, tlvs));
            }
            long deadline = System.currentTimeMillis() + waitMillis;
            while (System.currentTimeMillis() < deadline) {
                LinkFrame received = socket.receive(500);
                if (received == null || received.etherType() != ETHERTYPE
                        || received.source().equals(source)) {
                    continue;
                }
                neighbors.putIfAbsent(received.source(), parse(received));
            }
        }
        return neighbors;
    }

    /**
     * 构造常见的 LLDP 宣告 TLV（Chassis ID=MAC、Port ID=端口名、TTL、系统名、端口描述）。
     *
     * @param mac        本机 MAC
     * @param portName   端口名
     * @param systemName 系统名
     * @param ttlSeconds TTL 秒数
     * @return TLV 列表
     */
    public static List<LldpTlv> standardTlvs(LinkAddress mac, String portName, String systemName, int ttlSeconds) {
        ByteBuffer chassis = ByteBuffer.allocate(1 + mac.toBytes().length);
        chassis.put((byte) 4); // MAC address subtype
        chassis.put(mac.toBytes());
        ByteBuffer port = ByteBuffer.allocate(1 + (portName == null ? 0 : portName.getBytes(java.nio.charset.StandardCharsets.UTF_8).length));
        port.put((byte) 5); // Interface name subtype
        if (portName != null) {
            port.put(portName.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        ByteBuffer ttl = ByteBuffer.allocate(2);
        ttl.putShort((short) Math.max(0, Math.min(ttlSeconds, 65535)));
        return List.of(
                new LldpTlv(LldpTlv.TYPE_CHASSIS_ID, chassis.array()),
                new LldpTlv(LldpTlv.TYPE_PORT_ID, port.array()),
                new LldpTlv(LldpTlv.TYPE_TTL, ttl.array()),
                LldpTlv.text(LldpTlv.TYPE_SYSTEM_NAME, systemName),
                LldpTlv.text(LldpTlv.TYPE_PORT_DESCRIPTION, portName));
    }
}
