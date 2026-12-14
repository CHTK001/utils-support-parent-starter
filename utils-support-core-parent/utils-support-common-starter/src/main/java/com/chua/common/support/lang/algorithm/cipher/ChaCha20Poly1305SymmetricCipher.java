package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

/**
 * ChaCha20-Poly1305 AEAD 对称加解密接口（能力层 {@link SymmetricCipher} 的 AEAD 三级接口，RFC 8439）。
 *
 * <p>实现由 SPI 提供：默认提供者 {@code jdk} 基于 JDK 内置
 * {@code ChaCha20-Poly1305}，密钥固定 32 字节、nonce 固定 12 字节，
 * 密文尾部 16 字节为 Poly1305 认证标签，解密时标签校验失败即拒绝
 * （不得静默产出乱码）。字符串模式使用 Base64。</p>
 *
 * <h2>使用示例</h2>
 * <pre>{@code
 * ChaCha20Poly1305SymmetricCipher cipher = ChaCha20Poly1305SymmetricCipher.create("jdk");
 * byte[] key = new byte[32]; // 固定 32 字节
 * byte[] ciphertext = cipher.encrypt(key, plaintext); // nonce(12) || 密文 || 标签(16)
 * byte[] plain = cipher.decrypt(key, ciphertext);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface ChaCha20Poly1305SymmetricCipher extends SymmetricCipher {

    /**
     * 创建指定提供者的 ChaCha20-Poly1305 实例。
     *
     * @param provider 提供者名称，如 {@code jdk}
     * @return ChaCha20-Poly1305 实例
     */
    static ChaCha20Poly1305SymmetricCipher create(String provider) {
        return ServiceProvider.of(ChaCha20Poly1305SymmetricCipher.class).getNewExtension(provider);
    }
}
