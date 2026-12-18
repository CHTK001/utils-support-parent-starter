package com.chua.common.support.network.download.extractor.zip;

/**
 * ZIP 中央目录条目（只保留解压/校验需要的字段）。
 *
 * @param name             条目名（已按 UTF-8 标志或 ISO-8859-1 解码）
 * @param flags            通用标志位
 * @param method           压缩方法（AES 条目是 99，真实算法见 {@code aesActualMethod}）
 * @param crc              未压缩数据的 CRC32
 * @param compressedSize   压缩后长度（加密时含加密头/尾部）
 * @param size             未压缩长度
 * @param dosTime          DOS 时间戳（加密条目在 data descriptor 场景下用它做校验字节）
 * @param localHeaderOffset 本地文件头在逻辑流里的绝对偏移
 * @param aesStrength      WinZip AES 强度（1=128/8B salt，2=192/12B，3=256/16B；0 表示非 AES）
 * @param aesActualMethod  AES 条目的真实压缩方法
 * @param diskNumber       条目起始分卷号（分卷归档的本地头偏移是「相对该卷」的）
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
                           int diskNumber) {

    /**
     * 目录条目（名字以 / 结尾）。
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
}
