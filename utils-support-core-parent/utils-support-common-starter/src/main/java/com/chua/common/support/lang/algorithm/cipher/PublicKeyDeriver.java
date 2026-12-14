package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

/**
 * 公钥派生二级接口（成对接口之公钥侧）—— 由私钥单向派生公钥。
 *
 * <p>派生是单向计算：给定私钥编码字节，算出与其配对的公钥编码字节，
 * 不生成新随机数、不改变私钥。Ed25519 由种子标量乘基点得到公钥；
 * RSA 由 PKCS#8 私钥中的模数与公钥指数重组 X.509 公钥。</p>
 *
 * <p>按算法名经 SPI 取实现：别名为算法名（如 {@code ed25519}、{@code rsa}），
 * 实现类同时标 {@code @Spi} 并登记到本接口的扩展索引；
 * 实现须无参构造（带参构造的算法另走带参取用路径）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface PublicKeyDeriver {

    /**
     * 由私钥派生公钥。
     *
     * @param privateKey 私钥编码字节（PKCS#8 DER）
     * @return 公钥编码字节（X.509 DER），与私钥配对
     */
    byte[] derivePublicKey(byte[] privateKey);

    /**
     * 按算法名创建公钥派生器。
     *
     * @param algorithm 算法名，如 {@code ed25519}、{@code rsa}
     * @return 派生器实例
     * @throws com.chua.common.support.spi.ExtensionNotFoundException 当算法未注册时抛出
     */
    static PublicKeyDeriver create(String algorithm) {
        return ServiceProvider.of(PublicKeyDeriver.class).getNewExtension(algorithm);
    }
}
