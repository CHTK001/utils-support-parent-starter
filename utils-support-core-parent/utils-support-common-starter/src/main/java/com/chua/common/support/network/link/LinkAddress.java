package com.chua.common.support.network.link;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;

/**
 * 链路层地址（Ethernet MAC，6 字节）。
 *
 * <p>不可变值对象，提供解析、格式化、广播/组播/本地管理位判断与字节拷贝。
 * 实例可安全跨线程共享；{@link #toBytes()} 返回副本。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class LinkAddress implements Comparable<LinkAddress> {

    /**
     * 地址字节长度（Ethernet MAC）
     */
    public static final int LENGTH = 6;

    /**
     * 广播地址 {@code ff:ff:ff:ff:ff:ff}
     */
    public static final LinkAddress BROADCAST = new LinkAddress(new byte[]{
            (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff});

    /**
     * 全零地址 {@code 00:00:00:00:00:00}
     */
    public static final LinkAddress ZERO = new LinkAddress(new byte[LENGTH]);

    /**
     * 地址字节（内部持有，只读）
     */
    private final byte[] bytes;

    /**
     * 内部构造（调用方已保证 6 字节且已拷贝）。
     *
     * @param bytes 6 字节地址
     */
    private LinkAddress(byte[] bytes) {
        this.bytes = bytes;
    }

    /**
     * 从字节数组创建地址（防御性拷贝）。
     *
     * @param bytes 6 字节 MAC
     * @return 地址对象
     * @throws IllegalArgumentException 长度不是 6 时
     */
    public static LinkAddress of(byte[] bytes) {
        if (bytes == null || bytes.length != LENGTH) {
            throw new IllegalArgumentException("MAC 地址必须为 " + LENGTH + " 字节");
        }
        return new LinkAddress(bytes.clone());
    }

    /**
     * 解析 MAC 地址文本。
     *
     * <p>支持 {@code aa:bb:cc:dd:ee:ff}、{@code aa-bb-cc-dd-ee-ff}、
     * {@code aabb.ccdd.eeff} 与 {@code aabbccddeeff} 四种写法。</p>
     *
     * @param text MAC 文本
     * @return 地址对象
     * @throws IllegalArgumentException 文本格式非法时
     */
    public static LinkAddress parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("MAC 地址不能为空");
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("MAC 地址不能为空");
        }
        String hexOnly = trimmed.replace(":", "").replace("-", "").replace(".", "");
        if (hexOnly.length() != LENGTH * 2) {
            throw new IllegalArgumentException("非法 MAC 地址: " + text);
        }
        byte[] out;
        try {
            out = HexFormat.of().parseHex(hexOnly.toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("非法 MAC 地址: " + text, e);
        }
        return new LinkAddress(out);
    }

    /**
     * 拷贝地址字节。
     *
     * @return 6 字节副本
     */
    public byte[] toBytes() {
        return bytes.clone();
    }

    /**
     * 是否广播地址。
     *
     * @return 全 FF 时返回 true
     */
    public boolean isBroadcast() {
        return Arrays.equals(bytes, BROADCAST.bytes);
    }

    /**
     * 是否组播地址（首字节最低位为 1）。
     *
     * @return 组播地址返回 true
     */
    public boolean isMulticast() {
        return (bytes[0] & 0x01) != 0;
    }

    /**
     * 是否本地管理地址（U/L 位，首字节次低位为 1）。
     *
     * @return 本地管理地址返回 true
     */
    public boolean isLocallyAdministered() {
        return (bytes[0] & 0x02) != 0;
    }

    /**
     * 是否全零地址。
     *
     * @return 全零时返回 true
     */
    public boolean isZero() {
        for (byte b : bytes) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int compareTo(LinkAddress other) {
        byte[] right = Objects.requireNonNull(other, "other").bytes;
        for (int i = 0; i < LENGTH; i++) {
            int diff = Byte.toUnsignedInt(bytes[i]) - Byte.toUnsignedInt(right[i]);
            if (diff != 0) {
                return diff;
            }
        }
        return 0;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof LinkAddress that)) {
            return false;
        }
        return Arrays.equals(bytes, that.bytes);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(bytes);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder(17);
        for (int i = 0; i < LENGTH; i++) {
            if (i > 0) {
                sb.append(':');
            }
            sb.append(String.format("%02x", Byte.toUnsignedInt(bytes[i])));
        }
        return sb.toString();
    }
}
