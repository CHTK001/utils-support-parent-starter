package com.chua.datasource.support.engine.cipher;

import com.chua.common.support.lang.datasource.engine.cipher.SegmentCipher;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.spi.annotations.SpiDefault;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * 默认段加解密实现：AES-256-GCM。
 *
 * <p>与仓内既有 {@code AesGcmCodec} 同口径：SHA-256 派生 256 位密钥、每条消息 12 字节随机 IV、
 * 16 字节认证标签；密文布局为 {@code IV(12) || ciphertext || tag(16)}，
 * Base64Url（无填充）由调用方负责（行文本与文件名都属于文本载体）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("aes-gcm")
@SpiDefault
public class AesGcmSegmentCipher implements SegmentCipher {

    /**
     * GCM 认证标签长度（字节）
     */
    private static final int TAG_BYTES = 16;

    /**
     * GCM IV 长度（字节）
     */
    private static final int IV_BYTES = 12;

    /**
     * 随机数发生器（每条消息一个新 IV，绝不重用）
     */
    private static final SecureRandom RANDOM = new SecureRandom();

    @Override
    public String name() {
        return "aes-gcm";
    }

    @Override
    public byte[] encrypt(byte[] plain, byte[] keyMaterial) {
        if (plain == null) {
            return null;
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, derivedKey(keyMaterial), new GCMParameterSpec(TAG_BYTES * 8, iv));
            byte[] sealed = cipher.doFinal(plain);
            byte[] combined = new byte[iv.length + sealed.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(sealed, 0, combined, iv.length, sealed.length);
            return combined;
        } catch (Exception e) {
            throw new IllegalStateException("段加密失败", e);
        }
    }

    @Override
    public byte[] decrypt(byte[] sealed, byte[] keyMaterial) {
        if (sealed == null) {
            return null;
        }
        if (sealed.length <= IV_BYTES) {
            throw new IllegalStateException("段密文长度不足（缺少 IV 或认证标签）");
        }
        try {
            byte[] iv = Arrays.copyOfRange(sealed, 0, IV_BYTES);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, derivedKey(keyMaterial), new GCMParameterSpec(TAG_BYTES * 8, iv));
            return cipher.doFinal(sealed, IV_BYTES, sealed.length - IV_BYTES);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("段解密失败（密钥不匹配或数据被篡改）", e);
        }
    }

    /**
     * 由密钥材料派生 AES-256 密钥（SHA-256）。
     *
     * @param keyMaterial 口令字节
     * @return AES 密钥
     */
    private static SecretKeySpec derivedKey(byte[] keyMaterial) {
        if (keyMaterial == null || keyMaterial.length == 0) {
            throw new IllegalStateException("段密钥材料为空");
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(keyMaterial);
            return new SecretKeySpec(hash, "AES");
        } catch (Exception e) {
            throw new IllegalStateException("段密钥派生失败", e);
        }
    }

    /**
     * 便捷方法：把字符串按 UTF-8 加密后编码成 Base64Url（无填充），供文件名与行文本使用。
     *
     * @param plain       明文
     * @param keyMaterial 密钥材料
     * @return Base64Url 文本
     */
    public static String encryptText(String plain, byte[] keyMaterial) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(INSTANCE.encrypt(plain.getBytes(StandardCharsets.UTF_8), keyMaterial));
    }

    /**
     * 便捷方法：Base64Url 文本解密为字符串。
     *
     * @param body        Base64Url 文本
     * @param keyMaterial 密钥材料
     * @return 明文
     */
    public static String decryptText(String body, byte[] keyMaterial) {
        byte[] sealed = Base64.getUrlDecoder().decode(body);
        return new String(INSTANCE.decrypt(sealed, keyMaterial), StandardCharsets.UTF_8);
    }

    /**
     * 静态单例（供工具方法复用；实现本身无状态）
     */
    private static final AesGcmSegmentCipher INSTANCE = new AesGcmSegmentCipher();
}
