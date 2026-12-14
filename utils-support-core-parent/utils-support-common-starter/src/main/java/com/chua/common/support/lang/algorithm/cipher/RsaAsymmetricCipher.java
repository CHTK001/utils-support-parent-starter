package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

import java.security.KeyPair;

/**
 * RSA 非对称加解密接口（2048 / 4096 位，含签名验签与私钥派公钥）。
 *
 * <p>组合 {@link AsymmetricCipher}（公钥加密/私钥解密）与 {@link SignatureCipher}
 * （私钥签名/公钥验签）；公私钥派生、导入导出与 PEM 转换走成对二级接口
 * （{@link PublicKeyDeriver} 等，别名 {@code rsa}）。密钥形态：公钥 X.509 DER、
 * 私钥 PKCS#8 DER；加密变换为 {@code RSA/ECB/PKCS1Padding}，签名为
 * {@code SHA256withRSA}。明文长度上限由密钥长度决定
 * （2048 位 ≤ 245 字节、4096 位 ≤ 501 字节），需要加密任意长度数据时请用
 * {@code EciesHybridCipher} / {@code HpkeHybridCipher}。</p>
 *
 * <h2>使用示例</h2>
 * <pre>{@code
 * RsaAsymmetricCipher rsa = RsaAsymmetricCipher.create("jdk");
 *
 * KeyPair keyPair = rsa.generateKeyPair(2048);   // 或 4096
 * byte[] ciphertext = rsa.encrypt(keyPair.getPublic().getEncoded(), plaintext);
 * byte[] plain = rsa.decrypt(keyPair.getPrivate().getEncoded(), ciphertext);
 *
 * // 由私钥重新派生公钥
 * byte[] derived = PublicKeyDeriver.create("rsa")
 *         .derivePublicKey(keyPair.getPrivate().getEncoded());
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 * @see AsymmetricCipher
 * @see SignatureCipher
 */
public interface RsaAsymmetricCipher extends AsymmetricCipher, SignatureCipher {

    /**
     * 创建指定提供者的 RSA 实例。
     *
     * @param provider 提供者名称，如 {@code jdk}、{@code bc}
     * @return RSA 实例
     */
    static RsaAsymmetricCipher create(String provider) {
        return ServiceProvider.of(RsaAsymmetricCipher.class).getNewExtension(provider);
    }

    /**
     * 生成 RSA 密钥对。
     *
     * @param keySize 密钥长度（位数），支持 2048 与 4096（1024 已废弃不收）
     * @return 包含公钥和私钥的 KeyPair
     */
    KeyPair generateKeyPair(int keySize);

    /**
     * 生成默认长度（2048 位）的 RSA 密钥对。
     *
     * @return 包含公钥和私钥的 KeyPair
     */
    default KeyPair generateKeyPair() {
        return generateKeyPair(2048);
    }

    /**
     * 生成 4096 位 RSA 密钥对。
     *
     * @return 包含公钥和私钥的 KeyPair
     */
    default KeyPair generateKeyPair4096() {
        return generateKeyPair(4096);
    }
}
