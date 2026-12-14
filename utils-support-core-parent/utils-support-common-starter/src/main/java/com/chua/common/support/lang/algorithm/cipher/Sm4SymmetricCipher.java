package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

/**
 * SM4 对称加解密接口（能力层 {@link SymmetricCipher} 的 SM4 三级接口）。
 *
 * <p>基于 SPI 机制加载实现，支持国密 SM4 算法的 ECB/CBC 模式加密与解密。
 * SM4 是国家密码管理局发布的无线局域网标准的分组密码算法（GM/T 0002-2012），
 * 密钥长度为 128 位（16 字节），分组长度为 128 位。</p>
 *
 * <h2>使用示例</h2>
 * <pre>{@code
 * Sm4SymmetricCipher sm4 = Sm4SymmetricCipher.create("bc");
 * byte[] key = "0123456789abcdef".getBytes(StandardCharsets.UTF_8);
 * byte[] ciphertext = sm4.encrypt(key, plaintext);
 * byte[] decrypted = sm4.decrypt(key, ciphertext);
 * String encryptedStr = sm4.encryptToString(key, "待加密的敏感数据");
 * }</pre>
 *
 * <h2>密钥要求</h2>
 * <p>SM4 算法要求密钥长度必须为 16 字节（128 位），
 * 传入不合法长度的密钥将抛出 {@link IllegalArgumentException}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 * @see Sm2AsymmetricCipher
 * @see Cipher
 */
public interface Sm4SymmetricCipher extends SymmetricCipher {

    /**
     * 创建指定提供者的 SM4 加解密实例。
     *
     * <p>通过 SPI 机制根据提供者名称加载对应的 SM4 实现。
     * 当前内置支持 BouncyCastle 实现，提供者名称为 "bc"。</p>
     *
     * @param provider 提供者名称，如 "bc"（BouncyCastle）
     * @return Sm4SymmetricCipher 实例
     * @throws com.chua.common.support.spi.ExtensionNotFoundException 当指定提供者不存在时抛出
     */
    static Sm4SymmetricCipher create(String provider) {
        return ServiceProvider.of(Sm4SymmetricCipher.class).getNewExtension(provider);
    }
}
