package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

/**
 * DESede（3DES）对称加解密接口（能力层 {@link SymmetricCipher} 的 3DES 三级接口）。
 *
 * <p>基于 SPI 机制加载实现，支持 DESede/CBC/PKCS7Padding 模式的加密与解密。
 * 3DES（Triple DES）是 DES 的增强版本，通过对同一数据块进行三次 DES 加密来提升安全性，
 * 密钥长度为 24 字节（192 位，含奇偶校验位）。</p>
 *
 * <h2>使用示例</h2>
 * <pre>{@code
 * DesedeSymmetricCipher cipher = DesedeSymmetricCipher.create("bc");
 * byte[] ciphertext = cipher.encrypt(key, plaintext);
 * byte[] decrypted = cipher.decrypt(key, ciphertext);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 * @see Sm4SymmetricCipher
 * @see Cipher
 */
public interface DesedeSymmetricCipher extends SymmetricCipher {

    /**
     * 创建指定提供者的 3DES 加解密实例。
     *
     * @param provider 提供者名称，如 "bc"（BouncyCastle）
     * @return DesedeSymmetricCipher 实例
     * @throws com.chua.common.support.spi.ExtensionNotFoundException 当指定提供者不存在时抛出
     */
    static DesedeSymmetricCipher create(String provider) {
        return ServiceProvider.of(DesedeSymmetricCipher.class).getNewExtension(provider);
    }
}
