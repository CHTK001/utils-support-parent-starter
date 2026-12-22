package com.chua.common.support.network.link;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 链路层通用对象的门户测试（MAC / 以太网帧 / VLAN / EtherType）。
 *
 * @author CH
 * @since 4.0.0.51
 */
class LinkFrameTest {

    @Test
    void parsesAndFormatsMacAddresses() {
        LinkAddress expected = LinkAddress.of(new byte[]{
                0x02, 0x11, 0x22, 0x33, 0x44, 0x55});
        assertEquals(expected, LinkAddress.parse("02:11:22:33:44:55"));
        assertEquals(expected, LinkAddress.parse("02-11-22-33-44-55"));
        assertEquals(expected, LinkAddress.parse("0211.2233.4455"));
        assertEquals(expected, LinkAddress.parse("021122334455"));
        assertEquals("02:11:22:33:44:55", expected.toString());
        assertArrayEquals(new byte[]{0x02, 0x11, 0x22, 0x33, 0x44, 0x55}, expected.toBytes());

        assertTrue(LinkAddress.BROADCAST.isBroadcast());
        assertTrue(LinkAddress.BROADCAST.isMulticast());
        assertFalse(expected.isBroadcast());
        assertTrue(expected.isLocallyAdministered());
        assertFalse(LinkAddress.ZERO.isMulticast());
        assertTrue(LinkAddress.ZERO.isZero());
        assertThrows(IllegalArgumentException.class, () -> LinkAddress.parse("not-a-mac"));
        assertThrows(IllegalArgumentException.class, () -> LinkAddress.parse("02:11:22:33:44"));
        assertThrows(IllegalArgumentException.class, () -> LinkAddress.of(new byte[5]));
    }

    @Test
    void encodesAndParsesEthernetFrame() {
        LinkAddress dst = LinkAddress.parse("ff:ff:ff:ff:ff:ff");
        LinkAddress src = LinkAddress.parse("02:11:22:33:44:55");
        byte[] payload = new byte[]{0x01, 0x02, 0x03, 0x04};
        LinkFrame frame = new LinkFrame(dst, src, LinkEtherType.ARP, payload);

        assertEquals(18, frame.length());
        assertEquals(4, frame.payloadLength());
        assertTrue(frame.isBroadcast());
        assertTrue(frame.isMulticast());
        assertFalse(frame.isVlanTagged());

        // 载荷与读取均为防御性拷贝
        payload[0] = 0x7f;
        assertEquals(0x01, frame.payload()[0]);
        byte[] copy = frame.payload();
        copy[1] = 0x7f;
        assertEquals(0x02, frame.payload()[1]);

        byte[] wire = frame.toBytes();
        assertEquals(18, wire.length);
        assertEquals((byte) 0x02, wire[6]);
        assertEquals((byte) 0x08, wire[12]);
        assertEquals((byte) 0x06, wire[13]);
        LinkFrame parsed = LinkFrame.parse(wire);
        assertEquals(frame, parsed);
        assertEquals(LinkEtherType.ARP, parsed.etherType());
        assertArrayEquals(new byte[]{0x01, 0x02, 0x03, 0x04}, parsed.payload());
    }

    @Test
    void encodesAndParsesVlanStack() {
        LinkAddress dst = LinkAddress.parse("01:80:c2:00:00:0e");
        LinkAddress src = LinkAddress.parse("aa:bb:cc:dd:ee:ff");
        LinkVlanTag outer = new LinkVlanTag(LinkVlanTag.TPID_DOT1AD, 100, 5, true);
        LinkVlanTag inner = new LinkVlanTag(LinkVlanTag.TPID_DOT1Q, 200, 2, false);
        byte[] payload = "hello".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        LinkFrame frame = new LinkFrame(dst, src, LinkEtherType.IPV4, List.of(outer, inner), payload);

        assertEquals(14 + 8 + payload.length, frame.length());
        assertTrue(frame.isVlanTagged());
        assertFalse(frame.isBroadcast());
        assertEquals(5, outer.priority());
        assertTrue(outer.dropEligible());
        assertEquals((5 << 13) | (1 << 12) | 100, outer.tci());
        assertEquals(outer, LinkVlanTag.fromTci(outer.tpid(), outer.tci()));
        assertEquals(inner, LinkVlanTag.fromTci(LinkVlanTag.TPID_DOT1Q, inner.tci()));

        byte[] wire = frame.toBytes();
        assertEquals((byte) 0x88, wire[12]);
        assertEquals((byte) 0xa8, wire[13]);
        assertEquals((byte) 0x81, wire[16]);
        assertEquals((byte) 0x00, wire[17]);
        assertEquals((byte) 0x08, wire[20]);
        assertEquals((byte) 0x00, wire[21]);

        LinkFrame parsed = LinkFrame.parse(wire);
        assertEquals(frame, parsed);
        assertEquals(List.of(outer, inner), parsed.vlanTags());
        assertEquals(LinkEtherType.IPV4, parsed.etherType());
        assertArrayEquals(payload, parsed.payload());

        assertThrows(IllegalArgumentException.class, () -> LinkFrame.parse(new byte[13]));
        byte[] truncatedVlan = new byte[16];
        truncatedVlan[12] = (byte) 0x81;
        truncatedVlan[13] = 0x00;
        assertThrows(IllegalArgumentException.class, () -> LinkFrame.parse(truncatedVlan));
        assertThrows(IllegalArgumentException.class, () -> new LinkVlanTag(5000));
        assertThrows(IllegalArgumentException.class, () -> new LinkVlanTag(1, 10, 8, false));
    }

    @Test
    void etherTypeNamesAndParsing() {
        assertEquals("IPv4", LinkEtherType.name(LinkEtherType.IPV4));
        assertEquals("ARP", LinkEtherType.name(LinkEtherType.ARP));
        assertEquals("0x1234", LinkEtherType.name(0x1234));
        assertEquals(LinkEtherType.IPV4, LinkEtherType.parse("0x0800"));
        assertEquals(LinkEtherType.ARP, LinkEtherType.parse("arp"));
        assertEquals(LinkEtherType.IPV6, LinkEtherType.parse("IPv6"));
        assertEquals(0x86DD, LinkEtherType.parse("34525"));
        assertTrue(LinkEtherType.isVlanTag(LinkEtherType.VLAN));
        assertTrue(LinkEtherType.isVlanTag(LinkEtherType.QINQ));
        assertFalse(LinkEtherType.isVlanTag(LinkEtherType.ARP));
        assertThrows(IllegalArgumentException.class, () -> LinkEtherType.parse("0x10000"));
        assertThrows(IllegalArgumentException.class, () -> LinkEtherType.parse("nope"));
    }
}
