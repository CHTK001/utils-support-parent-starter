package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

/**
 * ChaCha20 流密码对称加解密接口（能力层 {@link SymmetricCipher} 的 ChaCha20 三级接口，纯流密码无认证）。
 *
 * <p>实现由 SPI 提供：默认提供者 {@code jdk} 基于 JDK 内置 {@code ChaCha20}，
 * 密钥固定 32 字节、nonce 固定 12 字节（RFC 8439 IETF 变体），
 * 字符串模式使用 Base64。纯 ChaCha20 没有认证标签，密文可被位翻转篡改；
 * 需要认证时请用 {@link ChaCha20Poly1305SymmetricCipher}。</p>
 *
 * <h2>使用示例</h2>
 * <pre>{@code
 * ChaCha20SymmetricCipher cipher = ChaCha20SymmetricCipher.create("jdk");
 * byte[] key = new byte[32]; // 固定 32 字节
 * byte[] ciphertext = cipher.encrypt(key, plaintext);
 * byte[] plain = cipher.decrypt(key, ciphertext);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface ChaCha20SymmetricCipher extends SymmetricCipher {

    /**
     * 创建指定提供者的 ChaCha20 实例。
     *
     * @param provider 提供者名称，如 {@code jdk}
     * @return ChaCha20 实例
     */
    static ChaCha20SymmetricCipher create(String provider) {
        return ServiceProvider.of(ChaCha20SymmetricCipher.class).getNewExtension(provider);
    }
}
