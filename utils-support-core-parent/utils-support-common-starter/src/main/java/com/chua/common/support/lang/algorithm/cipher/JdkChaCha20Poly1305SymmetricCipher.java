// A20/A30/A31: 含 ChaCha20-Poly1305 等协议常量，属非业务魔法值场景。
package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.annotations.Spi;

import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.SecureRandom;

/**
 * 基于 JDK 内置实现的 ChaCha20-Poly1305 AEAD（RFC 8439）。
 *
 * <p>变换 {@code ChaCha20-Poly1305}，密钥固定 32 字节、nonce 固定 12 字节，
 * 每次加密生成随机 nonce 并置于密文头部
 * （布局 {@code nonce(12) || 密文 || Poly1305 标签(16)}，标签由 JDK 附在
 * {@code doFinal} 输出尾部）；解密时标签校验失败即拒绝，
 * 不得静默产出乱码。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"jdk", "default"})
public class JdkChaCha20Poly1305SymmetricCipher implements ChaCha20Poly1305SymmetricCipher {

    /**
     * 算法名称
     */
    private static final String ALGORITHM = "ChaCha20-Poly1305";

    /**
     * IV 长度（字节，RFC 8439 IETF 变体）
     */
    private static final int IV_LENGTH = 12;

    /**
     * 密钥长度（字节）
     */
    private static final int KEY_LENGTH = 32;

    /**
     * Poly1305 认证标签长度（字节）
     */
    private static final int TAG_LENGTH = 16;

    /**
     * 随机数发生器
     */
    private static final SecureRandom RANDOM = new SecureRandom();

    @Override
    public byte[] encrypt(byte[] key, byte[] data) {
        validateKey(key);
        try {
            byte[] iv = new byte[IV_LENGTH];
            RANDOM.nextBytes(iv);
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance(ALGORITHM);
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,
                    new SecretKeySpec(key, ALGORITHM), new IvParameterSpec(iv));
            byte[] encrypted = cipher.doFinal(data);
            byte[] result = new byte[IV_LENGTH + encrypted.length];
            System.arraycopy(iv, 0, result, 0, IV_LENGTH);
            System.arraycopy(encrypted, 0, result, IV_LENGTH, encrypted.length);
            return result;
        } catch (Exception e) {
            throw new IllegalStateException("ChaCha20-Poly1305 加密失败", e);
        }
    }

    @Override
    public byte[] decrypt(byte[] key, byte[] ciphertext) {
        validateKey(key);
        try {
            if (ciphertext == null || ciphertext.length <= IV_LENGTH + TAG_LENGTH) {
                throw new IllegalArgumentException("ChaCha20-Poly1305 密文长度不足");
            }
            byte[] iv = new byte[IV_LENGTH];
            System.arraycopy(ciphertext, 0, iv, 0, IV_LENGTH);
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance(ALGORITHM);
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key, ALGORITHM), new IvParameterSpec(iv));
            return cipher.doFinal(ciphertext, IV_LENGTH, ciphertext.length - IV_LENGTH);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            // 标签校验失败（篡改/错密钥）统一收敛为显式失败，不得静默产出乱码明文
            throw new IllegalStateException("ChaCha20-Poly1305 解密失败（认证标签校验失败或密钥不符）", e);
        }
    }

    private static void validateKey(byte[] key) {
        if (key == null || key.length != KEY_LENGTH) {
            throw new IllegalArgumentException("ChaCha20-Poly1305 密钥必须为 32 字节");
        }
    }
}
