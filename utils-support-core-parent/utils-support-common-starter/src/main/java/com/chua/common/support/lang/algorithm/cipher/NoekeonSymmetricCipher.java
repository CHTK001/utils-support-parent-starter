package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

/**
 * Noekeon 对称加解密接口（能力层 {@link SymmetricCipher} 的 Noekeon 三级接口）。
 *
 * <p>基于 SPI 机制加载实现，支持 Noekeon/ECB/PKCS7Padding 模式的加密与解密
 * （不能用 ZeroBytePadding，它会把明文自身的尾部 {@code 0x00} 当填充删掉）。
 * Noekeon 是一种轻量级分组密码，密钥长度固定为 16 字节（128 位）。</p>
 *
 * <h2>使用示例</h2>
 * <pre>{@code
 * NoekeonSymmetricCipher cipher = NoekeonSymmetricCipher.create("bc");
 * byte[] ciphertext = cipher.encrypt(key, plaintext);
 * byte[] decrypted = cipher.decrypt(key, ciphertext);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface NoekeonSymmetricCipher extends SymmetricCipher {

    /**
     * 创建指定提供者的 Noekeon 加解密实例。
     *
     * @param provider 提供者名称，如 "bc"（BouncyCastle）
     * @return NoekeonSymmetricCipher 实例
     * @throws com.chua.common.support.spi.ExtensionNotFoundException 当指定提供者不存在时抛出
     */
    static NoekeonSymmetricCipher create(String provider) {
        return ServiceProvider.of(NoekeonSymmetricCipher.class).getNewExtension(provider);
    }
}
