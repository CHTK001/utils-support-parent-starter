// A20/A30/A31: 含 Blowfish/CBC/PKCS5Padding 等协议常量，属非业务魔法值场景。
package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.annotations.Spi;

import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.SecureRandom;

/**
 * 基于 JDK 内置实现的 Blowfish 对称加解密（遗留兼容）。
 *
 * <p>算法为 {@code Blowfish/CBC/PKCS5Padding}，密钥 4–56 字节，
 * 每次加密生成 8 字节随机 IV 并置于密文头部。
 * Blowfish 分组仅 64 位、强度弱于 AES，新项目请用
 * {@link JdkAesSymmetricCipher} 或 {@link JdkChaCha20Poly1305SymmetricCipher}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"jdk", "default"})
public class JdkBlowfishSymmetricCipher implements BlowfishSymmetricCipher {

    /**
     * 算法名称
     */
    private static final String ALGORITHM = "Blowfish";

    /**
     * 加密转换算法
     */
    private static final String TRANSFORMATION = "Blowfish/CBC/PKCS5Padding";

    /**
     * IV 长度（字节，64 位分组）
     */
    private static final int IV_LENGTH = 8;

    /**
     * 随机数发生器
     */
    private static final SecureRandom RANDOM = new SecureRandom();

    @Override
    public byte[] encrypt(byte[] key, byte[] data) {
        try {
            byte[] iv = new byte[IV_LENGTH];
            RANDOM.nextBytes(iv);
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance(TRANSFORMATION);
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, new SecretKeySpec(key, ALGORITHM),
                    new IvParameterSpec(iv));
            byte[] encrypted = cipher.doFinal(data);
            byte[] result = new byte[IV_LENGTH + encrypted.length];
            System.arraycopy(iv, 0, result, 0, IV_LENGTH);
            System.arraycopy(encrypted, 0, result, IV_LENGTH, encrypted.length);
            return result;
        } catch (Exception e) {
            throw new IllegalStateException("Blowfish 加密失败", e);
        }
    }

    @Override
    public byte[] decrypt(byte[] key, byte[] ciphertext) {
        try {
            if (ciphertext == null || ciphertext.length <= IV_LENGTH) {
                throw new IllegalArgumentException("Blowfish 密文长度不足");
            }
            byte[] iv = new byte[IV_LENGTH];
            System.arraycopy(ciphertext, 0, iv, 0, IV_LENGTH);
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance(TRANSFORMATION);
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, new SecretKeySpec(key, ALGORITHM),
                    new IvParameterSpec(iv));
            return cipher.doFinal(ciphertext, IV_LENGTH, ciphertext.length - IV_LENGTH);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Blowfish 解密失败", e);
        }
    }
}
