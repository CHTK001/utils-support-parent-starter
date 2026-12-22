package com.chua.common.support.network.link;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * 链路层以太网帧通用对象。
 *
 * <p>封装 Ethernet II 帧头：目的 MAC、源 MAC、EtherType、可选的 802.1Q/802.1ad VLAN
 * 标签栈与载荷。{@link #parse(byte[])} / {@link #toBytes()} 提供与 wire 字节的双向转换，
 * 不依赖任何 native 库，可在所有平台作为原始帧收发与解析的通用载体。</p>
 *
 * <p>VLAN 标签按 wire 顺序保存（外层在前、内层在后）；载荷字段在构造与读取时均做
 * 防御性拷贝。</p>
 *
 * @param destination 目的 MAC
 * @param source      源 MAC
 * @param etherType   最内层 EtherType（如 0x0800 / 0x0806 / 0x86DD）
 * @param vlanTags    VLAN 标签栈（可为空）
 * @param payload     载荷（不含以太网头与 VLAN 标签）
 * @author CH
 * @since 4.0.0.51
 */
public record LinkFrame(
        LinkAddress destination,
        LinkAddress source,
        int etherType,
        List<LinkVlanTag> vlanTags,
        byte[] payload) {

    /**
     * 以太网帧最小头长度（不含 VLAN）
     */
    public static final int HEADER_LENGTH = 14;

    /**
     * VLAN 标签长度（TPID + TCI）
     */
    public static final int VLAN_TAG_LENGTH = 4;

    /**
     * 紧凑构造器：校验并防御性拷贝。
     */
    public LinkFrame {
        if (destination == null || source == null) {
            throw new IllegalArgumentException("链路层帧的源/目的 MAC 不能为空");
        }
        if (etherType < 0 || etherType > 0xFFFF) {
            throw new IllegalArgumentException("EtherType 必须在 0..65535: " + etherType);
        }
        vlanTags = vlanTags == null ? List.of() : List.copyOf(vlanTags);
        payload = payload == null ? new byte[0] : payload.clone();
    }

    /**
     * 创建不带 VLAN 标签的以太网帧。
     *
     * @param destination 目的 MAC
     * @param source      源 MAC
     * @param etherType   EtherType
     * @param payload     载荷
     */
    public LinkFrame(LinkAddress destination, LinkAddress source, int etherType, byte[] payload) {
        this(destination, source, etherType, List.of(), payload);
    }

    /**
     * 读取载荷副本。
     *
     * @return 载荷字节副本
     */
    @Override
    public byte[] payload() {
        return payload.clone();
    }

    /**
     * 载荷长度。
     *
     * @return 字节数
     */
    public int payloadLength() {
        return payload.length;
    }

    /**
     * 帧总长度（含以太网头与 VLAN 标签）。
     *
     * @return 字节数
     */
    public int length() {
        return HEADER_LENGTH + vlanTags.size() * VLAN_TAG_LENGTH + payload.length;
    }

    /**
     * 是否带 VLAN 标签。
     *
     * @return 标签栈非空返回 true
     */
    public boolean isVlanTagged() {
        return !vlanTags.isEmpty();
    }

    /**
     * 是否广播帧（目的 MAC 为全 FF）。
     *
     * @return 广播帧返回 true
     */
    public boolean isBroadcast() {
        return destination.isBroadcast();
    }

    /**
     * 是否组播帧（目的 MAC 组播位为 1，广播也满足组播位）。
     *
     * @return 组播帧返回 true
     */
    public boolean isMulticast() {
        return destination.isMulticast();
    }

    /**
     * 编码为 wire 字节。
     *
     * @return 以太网帧字节
     */
    public byte[] toBytes() {
        byte[] out = new byte[length()];
        byte[] dst = destination.toBytes();
        byte[] src = source.toBytes();
        System.arraycopy(dst, 0, out, 0, LinkAddress.LENGTH);
        System.arraycopy(src, 0, out, LinkAddress.LENGTH, LinkAddress.LENGTH);
        int offset = 12;
        for (LinkVlanTag tag : vlanTags) {
            byte[] encoded = tag.toBytes();
            System.arraycopy(encoded, 0, out, offset, VLAN_TAG_LENGTH);
            offset += VLAN_TAG_LENGTH;
        }
        out[offset++] = (byte) ((etherType >>> 8) & 0xFF);
        out[offset++] = (byte) (etherType & 0xFF);
        System.arraycopy(payload, 0, out, offset, payload.length);
        return out;
    }

    /**
     * 解析 wire 字节为链路层帧。
     *
     * @param frame 以太网帧字节（至少 14 字节）
     * @return 链路层帧
     * @throws IllegalArgumentException 帧头或 VLAN 标签不完整时
     */
    public static LinkFrame parse(byte[] frame) {
        if (frame == null || frame.length < HEADER_LENGTH) {
            throw new IllegalArgumentException("以太网帧长度不足 " + HEADER_LENGTH + " 字节");
        }
        LinkAddress destination = LinkAddress.of(Arrays.copyOfRange(frame, 0, 6));
        LinkAddress source = LinkAddress.of(Arrays.copyOfRange(frame, 6, 12));
        int offset = 12;
        int etherType = readU16(frame, offset);
        offset += 2;
        List<LinkVlanTag> tags = new ArrayList<>();
        while (LinkEtherType.isVlanTag(etherType)) {
            if (offset + VLAN_TAG_LENGTH > frame.length) {
                throw new IllegalArgumentException("VLAN 标签不完整");
            }
            int tci = readU16(frame, offset);
            tags.add(LinkVlanTag.fromTci(etherType, tci));
            etherType = readU16(frame, offset + 2);
            offset += VLAN_TAG_LENGTH;
        }
        byte[] payload = Arrays.copyOfRange(frame, offset, frame.length);
        return new LinkFrame(destination, source, etherType,
                tags.isEmpty() ? List.of() : List.copyOf(tags), payload);
    }

    /**
     * 读取大端 16 位无符号值。
     *
     * @param data   字节数组
     * @param offset 偏移
     * @return 0..65535
     */
    private static int readU16(byte[] data, int offset) {
        if (offset < 0 || offset + 2 > data.length) {
            throw new IllegalArgumentException("以太网帧头不完整");
        }
        return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof LinkFrame that)) {
            return false;
        }
        return etherType == that.etherType
                && destination.equals(that.destination)
                && source.equals(that.source)
                && vlanTags.equals(that.vlanTags)
                && Arrays.equals(payload, that.payload);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(destination, source, etherType, vlanTags);
        return 31 * result + Arrays.hashCode(payload);
    }

    @Override
    public String toString() {
        return "LinkFrame{" + destination + " <- " + source
                + ", type=" + LinkEtherType.name(etherType)
                + ", vlans=" + vlanTags
                + ", payload=" + payload.length + "B}";
    }
}
