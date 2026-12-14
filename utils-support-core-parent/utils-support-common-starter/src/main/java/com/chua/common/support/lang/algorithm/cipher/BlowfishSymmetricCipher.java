package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

/**
 * Blowfish 对称加解密接口（能力层 {@link SymmetricCipher} 的 Blowfish 三级接口）。
 *
 * <p>实现由 SPI 提供：默认提供者 {@code jdk} 基于 JDK 内置
 * {@code Blowfish/CBC/PKCS5Padding}，密钥 4–56 字节（常用 16 字节），
 * 每次加密生成 8 字节随机 IV 并置于密文头部，字符串模式使用 Base64。
 * Blowfish 分组仅 64 位、强度弱于 AES，保留只作遗留链路兼容，新项目请用
 * {@link AesSymmetricCipher} 或 {@link ChaCha20Poly1305SymmetricCipher}。</p>
 *
 * <h2>使用示例</h2>
 * <pre>{@code
 * BlowfishSymmetricCipher cipher = BlowfishSymmetricCipher.create("jdk");
 * byte[] ciphertext = cipher.encrypt(key, plaintext);
 * byte[] plain = cipher.decrypt(key, ciphertext);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface BlowfishSymmetricCipher extends SymmetricCipher {

    /**
     * 创建指定提供者的 Blowfish 实例。
     *
     * @param provider 提供者名称，如 {@code jdk}
     * @return Blowfish 实例
     */
    static BlowfishSymmetricCipher create(String provider) {
        return ServiceProvider.of(BlowfishSymmetricCipher.class).getNewExtension(provider);
    }
}
