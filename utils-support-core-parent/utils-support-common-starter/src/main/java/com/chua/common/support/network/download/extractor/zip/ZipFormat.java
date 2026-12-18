package com.chua.common.support.network.download.extractor.zip;

/**
 * ZIP 格式常量与 DOS 时间转换。
 *
 * <p>本包是 {@code Extractor} SPI 的 {@code zip} 实现内核：结构解析、ZipCrypto / WinZip AES
 * 加解密、压缩等级与分卷全部由 JDK 完成（deflate 仍用 {@code java.util.zip} 的
 * {@code Deflater}/{@code Inflater}），不引任何三方压缩库。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class ZipFormat {

    /** 本地文件头签名 */
    public static final int LOCAL_HEADER = 0x04034b50;
    /** 中央目录头签名 */
    public static final int CENTRAL_HEADER = 0x02014b50;
    /** 中央目录结束签名 */
    public static final int END_OF_CENTRAL = 0x06054b50;
    /** Zip64 中央目录结束签名 */
    public static final int ZIP64_END = 0x06064b50;
    /** Zip64 定位器签名 */
    public static final int ZIP64_LOCATOR = 0x07064b50;
    /** 数据描述符签名 */
    public static final int DATA_DESCRIPTOR = 0x08074b50;

    /** 存储（不压缩） */
    public static final int METHOD_STORE = 0;
    /** deflate */
    public static final int METHOD_DEFLATE = 8;
    /** WinZip AES 的 method 值（真实算法在 0x9901 extra 里） */
    public static final int METHOD_AES = 99;

    /** 通用标志位：加密 */
    public static final int FLAG_ENCRYPTED = 0x0001;
    /** 通用标志位：data descriptor */
    public static final int FLAG_DESCRIPTOR = 0x0008;
    /** 通用标志位：文件名 UTF-8 */
    public static final int FLAG_UTF8 = 0x0800;

    /** AES extra field id */
    public static final int EXTRA_AES = 0x9901;
    /** Zip64 extra field id */
    public static final int EXTRA_ZIP64 = 0x0001;

    private ZipFormat() {
    }

    /**
     * 就地写小端 16 位。
     */
    public static void putU16(byte[] buffer, int offset, int value) {
        buffer[offset] = (byte) value;
        buffer[offset + 1] = (byte) (value >>> 8);
    }

    /**
     * 就地写小端 32 位。
     */
    public static void putU32(byte[] buffer, int offset, long value) {
        buffer[offset] = (byte) value;
        buffer[offset + 1] = (byte) (value >>> 8);
        buffer[offset + 2] = (byte) (value >>> 16);
        buffer[offset + 3] = (byte) (value >>> 24);
    }

    /**
     * 就地写小端 64 位。
     */
    public static void putU64(byte[] buffer, int offset, long value) {
        putU32(buffer, offset, value & 0xFFFFFFFFL);
        putU32(buffer, offset + 4, value >>> 32);
    }

    /**
     * 读小端 16 位。
     */
    public static int u16(byte[] buffer, int offset) {
        return (buffer[offset] & 0xFF) | ((buffer[offset + 1] & 0xFF) << 8);
    }

    /**
     * 读小端 32 位（无符号）。
     */
    public static long u32(byte[] buffer, int offset) {
        return (buffer[offset] & 0xFFL)
                | ((buffer[offset + 1] & 0xFFL) << 8)
                | ((buffer[offset + 2] & 0xFFL) << 16)
                | ((buffer[offset + 3] & 0xFFL) << 24);
    }

    /**
     * 读小端 64 位。
     */
    public static long u64(byte[] buffer, int offset) {
        return u32(buffer, offset) | (u32(buffer, offset + 4) << 32);
    }

    /**
     * 读 4 字节签名。
     */
    public static int signature(byte[] buffer, int offset) {
        if (buffer == null || buffer.length < offset + 4) {
            return 0;
        }
        return (buffer[offset] & 0xFF)
                | ((buffer[offset + 1] & 0xFF) << 8)
                | ((buffer[offset + 2] & 0xFF) << 16)
                | ((buffer[offset + 3] & 0xFF) << 24);
    }

    /**
     * 生成 DOS 时间：低 16 位时间、高 16 位日期。
     */
    public static int dosDateTime(java.time.LocalDateTime time) {
        int dosTime = (time.getHour() << 11) | (time.getMinute() << 5) | (time.getSecond() / 2);
        int dosDate = ((time.getYear() - 1980) << 9) | (time.getMonthValue() << 5) | time.getDayOfMonth();
        return (dosDate << 16) | (dosTime & 0xFFFF);
    }

    /**
     * 当前时间的 DOS 时间戳。
     */
    public static int nowDosDateTime() {
        return dosDateTime(java.time.LocalDateTime.now());
    }
}
