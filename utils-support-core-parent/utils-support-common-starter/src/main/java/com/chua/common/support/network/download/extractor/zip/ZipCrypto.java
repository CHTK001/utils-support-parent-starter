package com.chua.common.support.network.download.extractor.zip;

import java.util.Arrays;

/**
 * 传统 ZIP 加密（ZipCrypto / PKZIP 流式加密）。
 *
 * <p>算法是公开的：三个 32 位密钥由密码逐字节更新，解密字节 = 密文字节 XOR 由 k2 派生的密钥流字节，
 * 再用解出的明文字节更新密钥。数据前有 12 字节加密头（11 字节随机 + 1 字节校验）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
final class ZipCrypto {

    /** 头部长度 */
    static final int HEADER_SIZE = 12;

    private static final int[] CRC_TABLE = new int[256];

    static {
        for (int i = 0; i < 256; i++) {
            int c = i;
            for (int k = 0; k < 8; k++) {
                c = (c & 1) != 0 ? (c >>> 1) ^ 0xEDB88320 : c >>> 1;
            }
            CRC_TABLE[i] = c;
        }
    }

    private int key0;
    private int key1;
    private int key2;

    /**
     * 用密码初始化三个密钥。
     */
    ZipCrypto(byte[] password) {
        key0 = 0x12345678;
        key1 = 0x23456789;
        key2 = 0x34567890;
        for (byte b : password) {
            updateKeys(b);
        }
    }

    private static int crc32(int crc, byte value) {
        return (crc >>> 8) ^ CRC_TABLE[(crc ^ value) & 0xFF];
    }

    private void updateKeys(byte plain) {
        key0 = crc32(key0, plain);
        key1 = (key1 + (key0 & 0xFF)) * 134775813 + 1;
        key2 = crc32(key2, (byte) (key1 >>> 24));
    }

    private byte keystreamByte() {
        int temp = (key2 | 2) & 0xFFFF;
        return (byte) ((temp * (temp ^ 1)) >>> 8);
    }

    /**
     * 解密一个字节。
     */
    byte decrypt(byte cipher) {
        byte plain = (byte) (cipher ^ keystreamByte());
        updateKeys(plain);
        return plain;
    }

    /**
     * 加密一个字节。
     */
    byte encrypt(byte plain) {
        byte cipher = (byte) (plain ^ keystreamByte());
        updateKeys(plain);
        return cipher;
    }

    /**
     * 校验字节：data descriptor 场景下用 DOS 时间高字节，否则用 CRC 高字节。
     */
    byte expectedCheckByte(long crc, int dosTime, boolean hasDescriptor) {
        return hasDescriptor ? (byte) (dosTime >>> 8) : (byte) (crc >>> 24);
    }

    /**
     * 生成 12 字节加密头（11 随机 + 1 校验），已按密钥流加密。
     */
    byte[] header(byte checkByte) {
        byte[] header = new byte[HEADER_SIZE];
        java.util.Random random = new java.util.Random();
        for (int i = 0; i < HEADER_SIZE - 1; i++) {
            header[i] = randomByte(random);
        }
        header[HEADER_SIZE - 1] = checkByte;
        for (int i = 0; i < HEADER_SIZE; i++) {
            header[i] = encrypt(header[i]);
        }
        return header;
    }

    /**
     * 用 11 个随机明文字节 + 校验字节构造（先加密再写成密文）。
     */
    private static byte randomByte(java.util.Random random) {
        return (byte) random.nextInt(256);
    }

    /**
     * 密码字节化（ZIP 传统加密对密码按字节处理）。
     */
    static byte[] passwordBytes(char[] password) {
        byte[] raw = new byte[password.length];
        for (int i = 0; i < password.length; i++) {
            raw[i] = (byte) password[i];
        }
        return raw;
    }

    /**
     * 调试/测试用：是否需要擦除密码副本。
     */
    static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }
}
