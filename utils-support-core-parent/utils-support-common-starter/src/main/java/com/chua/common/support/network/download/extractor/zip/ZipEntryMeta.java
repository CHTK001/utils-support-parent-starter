package com.chua.common.support.network.download.extractor.zip;

import java.util.Arrays;

/**
 * ZIP 条目元数据（与 {@code java.util.zip.ZipEntry} 对齐的只读视图）。
 *
 * @param name               条目名（UTF-8 标志或 ISO-8859-1 回退解码）
 * @param flags              通用标志位
 * @param method             压缩方法（AES 条目是 99，真实算法见 {@code aesActualMethod}）
 * @param crc                未压缩数据的 CRC32
 * @param compressedSize     压缩后长度（加密时含加密头/尾部）
 * @param size               未压缩长度
 * @param dosTime            DOS 时间戳
 * @param localHeaderOffset  本地文件头在逻辑流里的偏移（分卷时相对起始卷）
 * @param aesStrength        WinZip AES 强度（0 表示非 AES）
 * @param aesActualMethod    AES 条目的真实压缩方法
 * @param diskNumber         条目起始分卷号
 * @param comment            条目注释
 * @param extra              extra field 原始字节
 * @param externalAttributes 外部属性（Unix 权限 / DOS 属性）
 * @param versionMadeBy      version made by
 * @param internalAttributes 内部属性
 */
public record ZipEntryMeta(String name,
                           int flags,
                           int method,
                           long crc,
                           long compressedSize,
                           long size,
                           int dosTime,
                           long localHeaderOffset,
                           int aesStrength,
                           int aesActualMethod,
                           int diskNumber,
                           String comment,
                           byte[] extra,
                           long externalAttributes,
                           int versionMadeBy,
                           int internalAttributes) {

    /**
     * 防御性拷贝：record 里的数组必须不可变。
     */
    public ZipEntryMeta {
        extra = extra == null ? new byte[0] : extra.clone();
    }

    @Override
    public byte[] extra() {
        return extra.clone();
    }

    /**
     * 目录条目（名字以 / 或 \ 结尾）。
     */
    public boolean directory() {
        return name.endsWith("/") || name.endsWith("\\");
    }

    /**
     * 是否加密。
     */
    public boolean encrypted() {
        return (flags & ZipFormat.FLAG_ENCRYPTED) != 0;
    }

    /**
     * 是否 WinZip AES。
     */
    public boolean aes() {
        return method == ZipFormat.METHOD_AES;
    }

    /**
     * 真实压缩方法（AES 条目取 extra 里的值）。
     */
    public int actualMethod() {
        return aes() ? aesActualMethod : method;
    }

    /**
     * 是否 Unix 符号链接条目（外部属性高 16 位的文件类型为 0xA000）。
     */
    public boolean symbolicLink() {
        return ((externalAttributes >>> 16) & 0xF000L) == 0xA000L;
    }

    /**
     * Unix 权限位（无属性时返回 0）。
     */
    public int unixMode() {
        return (int) (externalAttributes >>> 16);
    }

    @Override
    public String toString() {
        return "ZipEntryMeta[" + name + ", method=" + method + ", size=" + size + "]";
    }

    /**
     * 便于测试/调用的相等比较（数组按内容比）。
     */
    public boolean sameAs(ZipEntryMeta other) {
        return other != null
                && name.equals(other.name)
                && method == other.method
                && crc == other.crc
                && size == other.size
                && Arrays.equals(extra(), other.extra());
    }
}
