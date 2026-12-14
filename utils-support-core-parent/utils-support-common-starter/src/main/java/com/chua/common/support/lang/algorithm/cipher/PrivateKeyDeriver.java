package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

/**
 * 私钥派生二级接口（成对接口之私钥侧）—— 由种子或密钥材料派生私钥。
 *
 * <p>与 {@link PublicKeyDeriver} 成对：本接口回答「私钥从哪来」，
 * 公钥派生接口回答「由私钥如何算出公钥」。派生须确定性：同一输入永远得到同一私钥，
 * 不得引入随机数（需要随机密钥对的算法走 {@code generateKeyPair}，不在本接口范畴）。</p>
 *
 * <p>按算法名经 SPI 取实现：别名为算法名（如 {@code ed25519}），
 * 实现类须无参构造并登记到本接口的扩展索引。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface PrivateKeyDeriver {

    /**
     * 由种子派生私钥。
     *
     * @param seed 种子字节（Ed25519 为 32 字节种子），长度由具体算法规定
     * @return 私钥编码字节（PKCS#8 DER）
     */
    byte[] derivePrivateKey(byte[] seed);

    /**
     * 按算法名创建私钥派生器。
     *
     * @param algorithm 算法名，如 {@code ed25519}
     * @return 派生器实例
     * @throws com.chua.common.support.spi.ExtensionNotFoundException 当算法未注册时抛出
     */
    static PrivateKeyDeriver create(String algorithm) {
        return ServiceProvider.of(PrivateKeyDeriver.class).getNewExtension(algorithm);
    }
}
