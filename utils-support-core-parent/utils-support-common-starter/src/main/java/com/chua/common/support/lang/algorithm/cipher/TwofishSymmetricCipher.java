package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

/**
 * Twofish 对称加解密接口（能力层 {@link SymmetricCipher} 的 Twofish 三级接口）。
 *
 * <p>基于 SPI 机制加载实现，支持 Twofish/CBC/PKCS7Padding 模式的加密与解密。
 * Twofish 是 AES 评选入围算法之一，密钥长度支持 128、192 和 256 位。</p>
 *
 * <h2>使用示例</h2>
 * <pre>{@code
 * TwofishSymmetricCipher cipher = TwofishSymmetricCipher.create("bc");
 * byte[] ciphertext = cipher.encrypt(key, plaintext);
 * byte[] decrypted = cipher.decrypt(key, ciphertext);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface TwofishSymmetricCipher extends SymmetricCipher {

    /**
     * 创建指定提供者的 Twofish 加解密实例。
     *
     * @param provider 提供者名称，如 "bc"（BouncyCastle）
     * @return TwofishSymmetricCipher 实例
     * @throws com.chua.common.support.spi.ExtensionNotFoundException 当指定提供者不存在时抛出
     */
    static TwofishSymmetricCipher create(String provider) {
        return ServiceProvider.of(TwofishSymmetricCipher.class).getNewExtension(provider);
    }
}
