package com.chua.link.support;

import com.chua.common.support.network.link.LinkAddress;
import com.chua.common.support.network.link.LinkFrame;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * CDP（Cisco Discovery Protocol）被动解析门户。
 *
 * <p>CDP 帧走 SNAP：目的 MAC {@code 01:00:0C:CC:CC:CC}，EtherType 字段实际是 802.3 长度，
 * 之后是 LLC {@code AA AA 03} + SNAP OUI {@code 00 00 0C} + PID {@code 20 00}，
 * 再后面是 CDP 消息（版本 + TTL + checksum + 一串 TLV）。</p>
 *
 * <p>本门户只做被动解析（发现邻居），不构造 CDP 帧。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class Cdp {

    /**
     * CDP 目的组播 MAC
     */
    public static final LinkAddress DESTINATION = LinkAddress.parse("01:00:0C:CC:CC:CC");
    /**
     * CDP SNAP PID
     */
    public static final int SNAP_PID = 0x2000;

    /**
     * Device ID
     */
    public static final int TLV_DEVICE_ID = 0x0001;
    /**
     * Address
     */
    public static final int TLV_ADDRESS = 0x0002;
    /**
     * Port ID
     */
    public static final int TLV_PORT_ID = 0x0003;
    /**
     * Capabilities
     */
    public static final int TLV_CAPABILITIES = 0x0004;
    /**
     * Platform
     */
    public static final int TLV_PLATFORM = 0x0006;

    Cdp() {
    }

    /**
     * 判断帧是否是 CDP 帧（SNAP 头匹配）。
     *
     * @param frame 帧
     * @return 是 CDP 返回 true
     */
    public static boolean isCdp(LinkFrame frame) {
        if (frame == null || !frame.destination().equals(DESTINATION)) {
            return false;
        }
        byte[] payload = frame.payload();
        return payload.length >= 8
                && (payload[0] & 0xFF) == 0xAA && (payload[1] & 0xFF) == 0xAA
                && (payload[2] & 0xFF) == 0x03
                && (payload[3] & 0xFF) == 0x00 && (payload[4] & 0xFF) == 0x00
                && (payload[5] & 0xFF) == 0x0C
                && (payload[6] & 0xFF) == 0x20 && (payload[7] & 0xFF) == 0x00;
    }

    /**
     * CDP TLV：type + value（value 已去掉 4 字节头）。
     *
     * @param type  TLV 类型
     * @param value TLV 值
     */
    public record Tlv(int type, byte[] value) {
        /**
         * 紧凑构造器：值防御性拷贝。
         */
        public Tlv {
            value = value == null ? new byte[0] : value.clone();
        }

        /**
         * 读取值副本。
         *
         * @return 值
         */
        @Override
        public byte[] value() {
            return value.clone();
        }
    }

    /**
     * 解析 CDP TLV。
     *
     * <p>CDP TLV 格式：2 字节 type + 2 字节 length（含 4 字节头）+ value。</p>
     *
     * @param frame CDP 帧
     * @return TLV 列表；非 CDP 帧返回空列表
     */
    public static List<Tlv> parseTlvs(LinkFrame frame) {
        if (!isCdp(frame)) {
            return List.of();
        }
        byte[] payload = frame.payload();
        // 跳过版本(1)+TTL(1)+checksum(2) = 4 字节
        int offset = 8 + 4;
        List<Tlv> tlvs = new ArrayList<>();
        while (offset + 4 <= payload.length) {
            int type = LinkProtocolBytes.u16(payload, offset);
            int length = LinkProtocolBytes.u16(payload, offset + 2);
            if (length < 4 || offset + length > payload.length) {
                break;
            }
            byte[] value = Arrays.copyOfRange(payload, offset + 4, offset + length);
            tlvs.add(new Tlv(type, value));
            offset += length;
        }
        return List.copyOf(tlvs);
    }

    /**
     * 解析 CDP 帧为可读字段（Device ID / Platform / Port ID）。
     *
     * @param frame CDP 帧
     * @return 字段映射；非 CDP 帧返回空映射
     */
    public static Map<Integer, String> parse(LinkFrame frame) {
        Map<Integer, String> result = new LinkedHashMap<>();
        if (!isCdp(frame)) {
            return result;
        }
        for (Tlv tlv : parseTlvs(frame)) {
            int type = tlv.type();
            if (type == TLV_DEVICE_ID || type == TLV_PLATFORM || type == TLV_PORT_ID) {
                result.put(type, new String(tlv.value(), StandardCharsets.UTF_8));
            }
        }
        return result;
    }
}
