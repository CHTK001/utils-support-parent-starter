package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

/**
 * DES 对称加解密接口（能力层 {@link SymmetricCipher} 的 DES 三级接口）。
 *
 * <p>默认实现由 SPI 提供者 {@code jdk} 承担（{@code DES/CBC/PKCS5Padding}），
 * 密文前 8 字节为随机 IV，字符串模式使用 Base64。</p>
 *
 * <p><b>DES 密钥空间过小，新项目请用 AES 或 SM4</b>；本接口保留只为兼容历史链路。</p>
 *
 * @author CH
 * @since 4.0.0.51
 * @deprecated 请改用 {@link AesSymmetricCipher} 或 {@link Sm4SymmetricCipher}
 */
@Deprecated(since = "4.0.0.50", forRemoval = false)
public interface DesSymmetricCipher extends SymmetricCipher {

    /**
     * 创建指定提供者的 DES 实例。
     *
     * @param provider 提供者名称，如 {@code jdk}
     * @return DES 实例
     */
    static DesSymmetricCipher create(String provider) {
        return ServiceProvider.of(DesSymmetricCipher.class).getNewExtension(provider);
    }
}
