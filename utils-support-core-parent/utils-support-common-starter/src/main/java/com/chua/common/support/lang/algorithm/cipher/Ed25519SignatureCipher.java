package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

import java.security.KeyPair;

/**
 * Ed25519 签名验签接口（EdDSA，RFC 8032）。
 *
 * <p><b>Ed25519 只能签名验签，不能加解密</b>：本接口只实现 {@link SignatureCipher}，
 * 不提供 encrypt/decrypt。需要「公钥加密」时用 {@code RsaAsymmetricCipher} /
 * {@code Sm2AsymmetricCipher} 或 {@code EciesHybridCipher} / {@code HpkeHybridCipher}，
 * 密钥协商用 X25519（{@code HpkeHybridCipher} 的 KEM）。</p>
 *
 * <p>公私钥形态：私钥 PKCS#8 (48 字节，末尾 32 字节为种子)、公钥 X.509 (44 字节，
 * 末尾 32 字节为原始公钥)。由私钥派生公钥走 {@link PublicKeyDeriver}（别名
 * {@code ed25519}），由种子派生私钥走 {@link PrivateKeyDeriver}，
 * PEM 文本转换走 {@link PemPublicKeyConverter} / {@link PemPrivateKeyConverter}。</p>
 *
 * <h2>使用示例</h2>
 * <pre>{@code
 * Ed25519SignatureCipher cipher = Ed25519SignatureCipher.create("jdk");
 *
 * KeyPair keyPair = cipher.generateKeyPair();
 * byte[] signature = cipher.sign(keyPair.getPrivate().getEncoded(), data);
 * boolean ok = cipher.verify(keyPair.getPublic().getEncoded(), data, signature);
 *
 * // 由私钥重新派生公钥（Ed25519 必须走曲线运算，不能套 RSA 的重组方式）
 * byte[] derivedPublic = PublicKeyDeriver.create("ed25519")
 *         .derivePublicKey(keyPair.getPrivate().getEncoded());
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 * @see SignatureCipher
 */
public interface Ed25519SignatureCipher extends SignatureCipher {

    /**
     * 创建指定提供者的 Ed25519 实例。
     *
     * @param provider 提供者名称，如 {@code jdk}、{@code bc}
     * @return Ed25519 实例
     */
    static Ed25519SignatureCipher create(String provider) {
        return ServiceProvider.of(Ed25519SignatureCipher.class).getNewExtension(provider);
    }

    /**
     * 生成 Ed25519 密钥对。
     *
     * @return 包含公钥和私钥的 KeyPair
     */
    @Override
    KeyPair generateKeyPair();

    /**
     * Ed25519 签名（PureEdDSA，无预哈希）。
     *
     * @param privateKey 私钥编码字节（PKCS#8 DER）
     * @param data       待签名数据
     * @return 64 字节签名值
     */
    @Override
    byte[] sign(byte[] privateKey, byte[] data);

    /**
     * Ed25519 验签。
     *
     * @param publicKey 公钥编码字节（X.509 DER）
     * @param data      原始数据
     * @param signature 待验证签名（64 字节）
     * @return true 表示验签通过
     */
    @Override
    boolean verify(byte[] publicKey, byte[] data, byte[] signature);
}
