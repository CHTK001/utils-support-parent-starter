package com.chua.link.support;

import java.util.Objects;

/**
 * 链路层协议共用的字节工具。
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class LinkProtocolBytes {

    private LinkProtocolBytes() {
    }

    /**
     * 计算 Internet Checksum（RFC 1071）：16 位反码求和的反码，用于 ICMPv6 等。
     *
     * @param data 数据
     * @return 16 位校验和（无符号）
     */
    public static int internetChecksum(byte[] data) {
        Objects.requireNonNull(data, "data");
        long sum = 0;
        int i = 0;
        for (; i + 1 < data.length; i += 2) {
            sum += ((data[i] & 0xFF) << 8) | (data[i + 1] & 0xFF);
        }
        if (i < data.length) {
            sum += (data[i] & 0xFF) << 8;
        }
        while ((sum >>> 16) != 0) {
            sum = (sum & 0xFFFF) + (sum >>> 16);
        }
        return ~((int) sum) & 0xFFFF;
    }

    /**
     * 读取大端 16 位无符号值。
     *
     * @param data   字节数组
     * @param offset 偏移
     * @return 0..65535
     */
    public static int u16(byte[] data, int offset) {
        checkRange(data, offset, 2);
        return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
    }

    /**
     * 读取大端 32 位无符号值。
     *
     * @param data   字节数组
     * @param offset 偏移
     * @return 0..0xFFFFFFFF
     */
    public static long u32(byte[] data, int offset) {
        checkRange(data, offset, 4);
        return ((long) (data[offset] & 0xFF) << 24)
                | ((long) (data[offset + 1] & 0xFF) << 16)
                | ((long) (data[offset + 2] & 0xFF) << 8)
                | (data[offset + 3] & 0xFFL);
    }

    /**
     * 校验范围。
     *
     * @param data   字节数组
     * @param offset 偏移
     * @param length 长度
     */
    public static void checkRange(byte[] data, int offset, int length) {
        if (data == null || offset < 0 || length < 0 || offset + length > data.length) {
            throw new IllegalArgumentException("数据长度不足: offset=" + offset + ", length=" + length);
        }
    }
}
