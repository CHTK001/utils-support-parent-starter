package com.chua.common.support.network.download.extractor.zip;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.util.Arrays;

/**
 * WinZip AES（method 99）加解密。
 *
 * <p>格式：{@code salt || passwordVerifier(2) || AES-CTR(ciphertext) || authCode(10)}；
 * 密钥材料 = {@code PBKDF2-HMAC-SHA1(password, salt, 1000)}，长度 {@code 2*keyLength}，
 * 前 {@code keyLength} 字节是 AES 密钥、后 {@code keyLength} 字节是 HMAC-SHA1 密钥；
 * 校验值取密钥材料前 2 字节。AE-1/2/3 对应 128/192/256 位，盐长 8/12/16。</p>
 *
 * <p>CTR 计数器是**小端 128 位、从 1 开始**，JCE 的 {@code AES/CTR} 按大端自增，所以这里用
 * {@code AES/ECB/NoPadding} 自己加密计数器块生成密钥流。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
final class ZipAes {

    /** AE-1：128 位密钥、8 字节盐 */
    static final int AE_1 = 1;
    /** AE-3：192 位密钥、12 字节盐 */
    static final int AE_3 = 2;
    /** AE-2：256 位密钥、16 字节盐 */
    static final int AE_2 = 3;

    /** 认证码长度 */
    static final int AUTH_LENGTH = 10;
    /** 密码校验长度 */
    static final int VERIFIER_LENGTH = 2;
    /** PBKDF2 迭代次数 */
    private static final int ITERATIONS = 1000;

    private ZipAes() {
    }

    /**
     * 强度 → 盐长度。
     */
    static int saltLength(int strength) {
        return strength == AE_1 ? 8 : strength == AE_3 ? 12 : 16;
    }

    /**
     * 强度 → 密钥长度（字节）。
     */
    static int keyLength(int strength) {
        return strength == AE_1 ? 16 : strength == AE_3 ? 24 : 32;
    }

    /**
     * 派生密钥材料。
     *
     * <p>长度 = {@code keyLength + macLength + 2}；布局是
     * {@code [AES 密钥][MAC 密钥][2 字节密码校验值]}——校验值在**末尾**，不是开头
     * （zip4j {@code AesCipherUtil#derivePasswordVerifier} 从 {@code keyLength + macLength} 处拷贝 2 字节）。</p>
     */
    static byte[] keyMaterial(char[] password, byte[] salt, int keyLength) throws GeneralSecurityException {
        int total = keyLength * 2 + VERIFIER_LENGTH;
        PBEKeySpec spec = new PBEKeySpec(password, salt, ITERATIONS, total * 8);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
        }
    }

    /**
     * AES 密钥（材料前 {@code keyLength} 字节）。
     */
    static byte[] encryptionKey(byte[] keyMaterial, int keyLength) {
        return Arrays.copyOfRange(keyMaterial, 0, keyLength);
    }

    /**
     * HMAC 密钥（材料中间 {@code keyLength} 字节）。
     */
    static byte[] macKey(byte[] keyMaterial, int keyLength) {
        return Arrays.copyOfRange(keyMaterial, keyLength, keyLength * 2);
    }

    /**
     * 密码校验值（材料末 2 字节）。
     */
    static byte[] verifier(byte[] keyMaterial, int keyLength) {
        return Arrays.copyOfRange(keyMaterial, keyLength * 2, keyLength * 2 + VERIFIER_LENGTH);
    }

    /**
     * HMAC-SHA1。
     */
    static Mac hmac(byte[] key) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(key, "HmacSHA1"));
        return mac;
    }

    /**
     * 小端计数器 CTR（WinZip AES 口径）。
     */
    static final class AesCtr {

        private final Cipher ecb;
        private final byte[] counter = new byte[16];
        private final byte[] keystream = new byte[16];
        private int position = 16;

        AesCtr(byte[] key) throws GeneralSecurityException {
            ecb = Cipher.getInstance("AES/ECB/NoPadding");
            ecb.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
            counter[0] = 1;
        }

        /**
         * 就地对 {@code data[offset, offset+length)} 做 XOR。
         */
        void xor(byte[] data, int offset, int length) throws GeneralSecurityException {
            for (int i = 0; i < length; i++) {
                if (position == 16) {
                    refill();
                }
                data[offset + i] ^= keystream[position++];
            }
        }

        private void refill() throws GeneralSecurityException {
            System.arraycopy(ecb.doFinal(counter), 0, keystream, 0, 16);
            for (int i = 0; i < 16; i++) {
                counter[i]++;
                if (counter[i] != 0) {
                    break;
                }
            }
            position = 0;
        }
    }
}
