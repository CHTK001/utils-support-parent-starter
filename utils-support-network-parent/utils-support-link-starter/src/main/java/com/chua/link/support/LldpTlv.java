package com.chua.link.support;

import com.chua.common.support.network.link.LinkAddress;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * LLDP（Link Layer Discovery Protocol，IEEE 802.1AB）TLV 编解码。
 *
 * <p>LLDPDU 是一串 TLV：每个 TLV 以 2 字节头（type 高 7 位 + length 低 9 位）开头，
 * 后跟 length 字节值。结束标志是 type=0、length=0 的 2 字节 End TLV。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public record LldpTlv(int type, byte[] value) {

    /**
     * End of LLDPDU
     */
    public static final int TYPE_END = 0;
    /**
     * Chassis ID
     */
    public static final int TYPE_CHASSIS_ID = 1;
    /**
     * Port ID
     */
    public static final int TYPE_PORT_ID = 2;
    /**
     * Time To Live
     */
    public static final int TYPE_TTL = 3;
    /**
     * Port Description
     */
    public static final int TYPE_PORT_DESCRIPTION = 4;
    /**
     * System Name
     */
    public static final int TYPE_SYSTEM_NAME = 5;
    /**
     * System Description
     */
    public static final int TYPE_SYSTEM_DESCRIPTION = 6;
    /**
     * System Capabilities
     */
    public static final int TYPE_SYSTEM_CAPABILITIES = 7;
    /**
     * Management Address
     */
    public static final int TYPE_MANAGEMENT_ADDRESS = 8;

    /**
     * 紧凑构造器：值防御性拷贝。
     */
    public LldpTlv {
        value = value == null ? new byte[0] : value.clone();
    }

    /**
     * 读取值副本。
     *
     * @return 值字节副本
     */
    @Override
    public byte[] value() {
        return value.clone();
    }

    /**
     * 解码为 UTF-8 字符串。
     *
     * @return 文本
     */
    public String asText() {
        return new String(value, StandardCharsets.UTF_8);
    }

    /**
     * 解码 ID 型 TLV（Chassis ID / Port ID / Management Address）为可读文本。
     *
     * <p>第一个字节是 subtype：4=MAC、5=接口名、1=IPv4；其余按 subtype 解释。
     * 仅用于展示，不丢字节信息。</p>
     *
     * @return 可读文本
     */
    public String subAddressText() {
        if (value.length == 0) {
            return "";
        }
        int subtype = value[0] & 0xFF;
        byte[] body = Arrays.copyOfRange(value, 1, value.length);
        return switch (subtype) {
            case 4 -> {
                LinkAddress address = body.length == LinkAddress.LENGTH ? LinkAddress.of(body) : null;
                yield address == null ? bytesToHex(body) : address.toString();
            }
            case 5, 3 -> new String(body, StandardCharsets.UTF_8);
            case 1 -> body.length == 4
                    ? (body[0] & 0xFF) + "." + (body[1] & 0xFF) + "." + (body[2] & 0xFF) + "." + (body[3] & 0xFF)
                    : bytesToHex(body);
            default -> bytesToHex(body);
        };
    }

    /**
     * 字节转小写十六进制。
     *
     * @param bytes 字节
     * @return 十六进制文本
     */
    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }

    /**
     * 编码为 wire 字节。
     *
     * @return TLV 字节
     */
    public byte[] toBytes() {
        byte[] out = new byte[2 + value.length];
        int header = ((type & 0x7F) << 9) | (value.length & 0x1FF);
        out[0] = (byte) (header >>> 8);
        out[1] = (byte) header;
        System.arraycopy(value, 0, out, 2, value.length);
        return out;
    }

    /**
     * 创建文本 TLV。
     *
     * @param type TLV 类型
     * @param text 文本
     * @return TLV
     */
    public static LldpTlv text(int type, String text) {
        return new LldpTlv(type, text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 创建 End TLV。
     *
     * @return End TLV
     */
    public static LldpTlv end() {
        return new LldpTlv(TYPE_END, new byte[0]);
    }

    /**
     * 解析 LLDPDU 载荷为 TLV 列表（保留 End TLV 之前的所有 TLV）。
     *
     * @param payload LLDPDU 载荷
     * @return TLV 列表
     * @throws IllegalArgumentException TLV 不完整或越界时
     */
    public static List<LldpTlv> parse(byte[] payload) {
        Objects.requireNonNull(payload, "payload");
        List<LldpTlv> tlvs = new ArrayList<>();
        int offset = 0;
        while (offset + 2 <= payload.length) {
            int header = LinkProtocolBytes.u16(payload, offset);
            int type = (header >>> 9) & 0x7F;
            int length = header & 0x1FF;
            offset += 2;
            if (type == TYPE_END) {
                break;
            }
            LinkProtocolBytes.checkRange(payload, offset, length);
            tlvs.add(new LldpTlv(type, Arrays.copyOfRange(payload, offset, offset + length)));
            offset += length;
        }
        return List.copyOf(tlvs);
    }

    /**
     * 把 TLV 列表编码为 LLDPDU 载荷（自动追加 End TLV）。
     *
     * @param tlvs TLV 列表
     * @return LLDPDU 字节
     */
    public static byte[] encode(List<LldpTlv> tlvs) {
        Objects.requireNonNull(tlvs, "tlvs");
        int size = 2;
        for (LldpTlv tlv : tlvs) {
            size += 2 + tlv.value.length;
        }
        byte[] out = new byte[size];
        int offset = 0;
        for (LldpTlv tlv : tlvs) {
            byte[] encoded = tlv.toBytes();
            System.arraycopy(encoded, 0, out, offset, encoded.length);
            offset += encoded.length;
        }
        out[offset] = 0;
        out[offset + 1] = 0;
        return out;
    }
}
