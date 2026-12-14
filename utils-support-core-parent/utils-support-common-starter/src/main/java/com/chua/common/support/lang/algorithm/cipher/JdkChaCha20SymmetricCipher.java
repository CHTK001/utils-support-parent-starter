// A20/A30/A31: 含 ChaCha20 等协议常量，属非业务魔法值场景。
package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.annotations.Spi;

import javax.crypto.spec.ChaCha20ParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.SecureRandom;

/**
 * 基于 JDK 内置实现的 ChaCha20 流密码（纯流密码，无认证）。
 *
 * <p>变换 {@code ChaCha20}，密钥固定 32 字节、nonce 固定 12 字节，
 * 每次加密生成随机 nonce 并置于密文头部（布局 {@code nonce(12) || 密文}）。
 * 纯 ChaCha20 没有认证标签，密文可被位翻转篡改；需要认证时请用
 * {@link JdkChaCha20Poly1305SymmetricCipher}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"jdk", "default"})
public class JdkChaCha20SymmetricCipher implements ChaCha20SymmetricCipher {

    /**
     * 算法名称
     */
    private static final String ALGORITHM = "ChaCha20";

    /**
     * IV 长度（字节，RFC 8439 IETF 变体）
     */
    private static final int IV_LENGTH = 12;

    /**
     * 密钥长度（字节）
     */
    private static final int KEY_LENGTH = 32;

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
                    new SecretKeySpec(key, ALGORITHM), new ChaCha20ParameterSpec(iv, 0));
            byte[] encrypted = cipher.doFinal(data);
            byte[] result = new byte[IV_LENGTH + encrypted.length];
            System.arraycopy(iv, 0, result, 0, IV_LENGTH);
            System.arraycopy(encrypted, 0, result, IV_LENGTH, encrypted.length);
            return result;
        } catch (Exception e) {
            throw new IllegalStateException("ChaCha20 加密失败", e);
        }
    }

    @Override
    public byte[] decrypt(byte[] key, byte[] ciphertext) {
        validateKey(key);
        try {
            if (ciphertext == null || ciphertext.length <= IV_LENGTH) {
                throw new IllegalArgumentException("ChaCha20 密文长度不足");
            }
            byte[] iv = new byte[IV_LENGTH];
            System.arraycopy(ciphertext, 0, iv, 0, IV_LENGTH);
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance(ALGORITHM);
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key, ALGORITHM), new ChaCha20ParameterSpec(iv, 0));
            return cipher.doFinal(ciphertext, IV_LENGTH, ciphertext.length - IV_LENGTH);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("ChaCha20 解密失败", e);
        }
    }

    private static void validateKey(byte[] key) {
        if (key == null || key.length != KEY_LENGTH) {
            throw new IllegalArgumentException("ChaCha20 密钥必须为 32 字节");
        }
    }
}
