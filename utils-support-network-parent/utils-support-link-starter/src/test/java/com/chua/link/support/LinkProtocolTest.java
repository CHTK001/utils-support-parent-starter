package com.chua.link.support;

import com.chua.common.support.network.link.LinkAddress;
import com.chua.common.support.network.link.LinkFrame;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 链路层协议门户测试：LLDP / CDP / LACP / NDP / WoL 的编解码与边界。
 *
 * <p>全部走静态门户与公开编解码，不依赖 native 实现（编解码是纯 Java）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class LinkProtocolTest {

    @Test
    void lldpTlvRoundTrip() {
        LldpTlv name = LldpTlv.text(LldpTlv.TYPE_SYSTEM_NAME, "switch-01");
        assertEquals(LldpTlv.TYPE_SYSTEM_NAME, name.type());
        assertEquals("switch-01", name.asText());
        byte[] wire = name.toBytes();
        assertEquals(2 + "switch-01".length(), wire.length);
        assertEquals((LldpTlv.TYPE_SYSTEM_NAME << 9 | "switch-01".length()) >>> 8, wire[0] & 0xFF);

        // 值防御性拷贝
        byte[] value = name.value();
        value[0] = 'X';
        assertEquals("switch-01", name.asText());

        byte[] du = LldpTlv.encode(List.of(
                LldpTlv.text(LldpTlv.TYPE_SYSTEM_NAME, "sw"),
                LldpTlv.text(LldpTlv.TYPE_PORT_DESCRIPTION, "gi0/1")));
        List<LldpTlv> parsed = LldpTlv.parse(du);
        assertEquals(2, parsed.size());
        assertEquals("sw", parsed.get(0).asText());
        assertEquals("gi0/1", parsed.get(1).asText());
        assertTrue(du.length >= 4);
        assertEquals(0, du[du.length - 2]);
        assertEquals(0, du[du.length - 1]);

        // ID 型 TLV 的 subtype 解析
        LinkAddress mac = LinkAddress.parse("02:11:22:33:44:55");
        byte[] chassis = new byte[7];
        chassis[0] = 4;
        System.arraycopy(mac.toBytes(), 0, chassis, 1, 6);
        assertEquals("02:11:22:33:44:55", new LldpTlv(LldpTlv.TYPE_CHASSIS_ID, chassis).subAddressText());
        assertThrows(IllegalArgumentException.class, () -> LldpTlv.parse(new byte[]{0x02, 0x01}));
    }

    @Test
    void lldpFrameAndParse() {
        LinkAddress src = LinkAddress.parse("02:11:22:33:44:55");
        LinkFrame frame = Lldp.frame(src, Lldp.standardTlvs(
                src, "eth0", "router-01", 120));
        assertEquals(Lldp.DESTINATION, frame.destination());
        assertEquals(src, frame.source());
        assertEquals(Lldp.ETHERTYPE, frame.etherType());

        Map<Integer, String> parsed = Lldp.parse(frame);
        assertEquals("router-01", parsed.get(LldpTlv.TYPE_SYSTEM_NAME));
        assertEquals("eth0", parsed.get(LldpTlv.TYPE_PORT_DESCRIPTION));
        assertEquals("02:11:22:33:44:55", parsed.get(LldpTlv.TYPE_CHASSIS_ID));
        // TTL TLV 的字节值直接断言（不经 UTF-8 文本转换）
        byte[] ttlValue = null;
        for (LldpTlv tlv : LldpTlv.parse(frame.payload())) {
            if (tlv.type() == LldpTlv.TYPE_TTL) {
                ttlValue = tlv.value();
            }
        }
        assertNotNull(ttlValue);
        assertEquals(120, LinkProtocolBytes.u16(ttlValue, 0));
        assertTrue(Lldp.isAvailable() == com.chua.common.support.network.link.LinkSocket.isAvailable());
    }

    @Test
    void cdpParsing() {
        LinkAddress src = LinkAddress.parse("02:11:22:33:44:55");
        // SNAP 头(8) + 版本/TTL/checksum(4) + Device ID TLV + Platform TLV
        byte[] dev = "cisco-2960".getBytes(StandardCharsets.UTF_8);
        byte[] plat = "Catalyst 2960".getBytes(StandardCharsets.UTF_8);
        byte[] payload = new byte[8 + 4 + 4 + dev.length + 4 + plat.length];
        int off = 0;
        payload[off++] = (byte) 0xAA; payload[off++] = (byte) 0xAA; payload[off++] = 0x03;
        payload[off++] = 0x00; payload[off++] = 0x00; payload[off++] = 0x0C;
        payload[off++] = 0x20; payload[off++] = 0x00;
        payload[off++] = 0x01; // version
        payload[off++] = (byte) 0xB4; // TTL
        off += 2; // checksum
        writeTlv(payload, off, Cdp.TLV_DEVICE_ID, dev);
        off += 4 + dev.length;
        writeTlv(payload, off, Cdp.TLV_PLATFORM, plat);
        LinkFrame frame = new LinkFrame(Cdp.DESTINATION, src, 0x0024, payload);

        assertTrue(Cdp.isCdp(frame));
        assertEquals(2, Cdp.parseTlvs(frame).size());
        Map<Integer, String> parsed = Cdp.parse(frame);
        assertEquals("cisco-2960", parsed.get(Cdp.TLV_DEVICE_ID));
        assertEquals("Catalyst 2960", parsed.get(Cdp.TLV_PLATFORM));

        // 非 CDP 帧
        assertFalse(Cdp.isCdp(new LinkFrame(LinkAddress.BROADCAST, src, 0x0800, new byte[16])));
        assertTrue(Cdp.parse(new LinkFrame(LinkAddress.BROADCAST, src, 0x0800, new byte[16])).isEmpty());
    }

    @Test
    void lacpParsing() {
        LinkAddress actor = LinkAddress.parse("02:11:22:33:44:55");
        LinkAddress partner = LinkAddress.parse("aa:bb:cc:dd:ee:ff");
        byte[] payload = new byte[34];
        payload[0] = 0x01; // LACP subtype
        payload[8] = 0x00; payload[9] = 0x05; // actor port 5
        System.arraycopy(actor.toBytes(), 0, payload, 12, 6);
        payload[24] = 0x00; payload[25] = 0x07; // partner port 7
        System.arraycopy(partner.toBytes(), 0, payload, 28, 6);
        LinkFrame frame = new LinkFrame(Lacp.DESTINATION, actor, Lacp.ETHERTYPE, payload);

        assertTrue(Lacp.isLacp(frame));
        Lacp.Info info = Lacp.parse(frame);
        assertNotNull(info);
        assertEquals(actor, info.actorMac());
        assertEquals(5, info.actorPort());
        assertEquals(partner, info.partnerMac());
        assertEquals(7, info.partnerPort());

        assertFalse(Lacp.isLacp(new LinkFrame(Lacp.DESTINATION, actor, 0x0800, payload)));
        byte[] badSubtype = payload.clone();
        badSubtype[0] = 0x02;
        LinkFrame badFrame = new LinkFrame(Lacp.DESTINATION, actor, Lacp.ETHERTYPE, badSubtype);
        assertFalse(Lacp.isLacp(badFrame));
        assertNull(Lacp.parse(badFrame));
    }

    @Test
    void ndpChecksumAndMulticast() {
        byte[] target = new byte[16];
        target[13] = 0x12; target[14] = 0x34; target[15] = 0x56;
        assertEquals("33:33:ff:12:34:56", Ndp.solicitedNodeMulticast(target).toString());

        LinkAddress src = LinkAddress.parse("02:11:22:33:44:55");
        byte[] sourceIp = new byte[16];
        sourceIp[0] = 0x20; sourceIp[1] = 0x01;
        byte[] icmp = Ndp.neighborSolicitation(src, sourceIp, target);
        assertEquals(32, icmp.length);
        assertEquals(Ndp.ICMPV6_NS, icmp[0] & 0xFF);
        assertEquals(1, icmp[24] & 0xFF); // source LL addr option
        assertEquals(1, icmp[25] & 0xFF);
        assertArrayEquals(src.toBytes(), Arrays.copyOfRange(icmp, 26, 32));
        assertArrayEquals(target, Arrays.copyOfRange(icmp, 8, 24));
        // 校验和非零即已写入
        assertTrue(((icmp[2] & 0xFF) << 8 | (icmp[3] & 0xFF)) != 0);

        // NA 解析
        byte[] naPacket = new byte[40 + 24];
        naPacket[6] = 58; // ICMPv6
        naPacket[40] = (byte) Ndp.ICMPV6_NA;
        byte[] naTarget = new byte[16];
        naTarget[11] = 0x01;
        System.arraycopy(naTarget, 0, naPacket, 48, 16);
        LinkFrame na = new LinkFrame(src, src, Ndp.ETHERTYPE, naPacket);
        assertArrayEquals(naTarget, Ndp.advertisementTarget(na));

        // 非 NA（NS）返回 null —— 必须用新帧，LinkFrame 会防御性拷贝载荷
        byte[] nsPacket = naPacket.clone();
        nsPacket[40] = (byte) Ndp.ICMPV6_NS;
        LinkFrame nsFrame = new LinkFrame(src, src, Ndp.ETHERTYPE, nsPacket);
        assertNull(Ndp.advertisementTarget(nsFrame));
        assertThrows(IllegalArgumentException.class, () -> Ndp.solicitedNodeMulticast(new byte[4]));
    }

    @Test
    void wolMagicPacket() {
        LinkAddress target = LinkAddress.parse("aa:bb:cc:dd:ee:ff");
        byte[] magic = Wol.magicPacket(target);
        assertEquals(6 + 16 * 6, magic.length);
        for (int i = 0; i < 6; i++) {
            assertEquals((byte) 0xFF, magic[i]);
        }
        for (int i = 0; i < Wol.REPEAT; i++) {
            assertArrayEquals(target.toBytes(), Arrays.copyOfRange(magic, 6 + i * 6, 12 + i * 6));
        }
        LinkAddress source = LinkAddress.parse("02:11:22:33:44:55");
        LinkFrame frame = Wol.frame(source, target);
        assertEquals(LinkAddress.BROADCAST, frame.destination());
        assertEquals(source, frame.source());
        assertEquals(Wol.ETHERTYPE, frame.etherType());
        assertArrayEquals(magic, frame.payload());
    }

    @Test
    void portalHelpersAvailable() {
        assertNotNull(LinkProtocols.lldp());
        assertNotNull(LinkProtocols.cdp());
        assertNotNull(LinkProtocols.lacp());
        assertNotNull(LinkProtocols.ndp());
        assertNotNull(LinkProtocols.wol());
        assertEquals(com.chua.common.support.network.link.LinkSocket.isAvailable(), LinkProtocols.isAvailable());
    }

    private static void writeTlv(byte[] payload, int offset, int type, byte[] value) {
        int length = 4 + value.length;
        payload[offset] = (byte) (type >>> 8);
        payload[offset + 1] = (byte) type;
        payload[offset + 2] = (byte) (length >>> 8);
        payload[offset + 3] = (byte) length;
        System.arraycopy(value, 0, payload, offset + 4, value.length);
    }
}
