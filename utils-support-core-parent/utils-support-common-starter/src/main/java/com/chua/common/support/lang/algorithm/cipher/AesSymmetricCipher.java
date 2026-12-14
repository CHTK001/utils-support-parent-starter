package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

/**
 * AES 对称加解密接口（能力层 {@link SymmetricCipher} 的 AES 三级接口）。
 *
 * <p>实现由 SPI 提供：默认提供者 {@code jdk} 基于 JDK 内置
 * {@code AES/CBC/PKCS5Padding}，密文前 16 字节为随机 IV，字符串模式使用 Base64。
 * 需要别的实现（如硬件加密卡）时，注册同名扩展即可替换。</p>
 *
 * <h2>使用示例</h2>
 * <pre>{@code
 * AesSymmetricCipher aes = AesSymmetricCipher.create("jdk");
 * byte[] key = "0123456789abcdef".getBytes(StandardCharsets.UTF_8);
 * byte[] ciphertext = aes.encrypt(key, plaintext);
 * byte[] plain = aes.decrypt(key, ciphertext);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface AesSymmetricCipher extends SymmetricCipher {

    /**
     * 创建指定提供者的 AES 实例。
     *
     * @param provider 提供者名称，如 {@code jdk}
     * @return AES 实例
     */
    static AesSymmetricCipher create(String provider) {
        return ServiceProvider.of(AesSymmetricCipher.class).getNewExtension(provider);
    }
}
