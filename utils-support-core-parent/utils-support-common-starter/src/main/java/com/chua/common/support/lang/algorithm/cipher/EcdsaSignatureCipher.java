package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

import java.security.KeyPair;

/**
 * ECDSA 签名验签接口（椭圆曲线数字签名，ANSI X9.62 / FIPS 186-5）。
 *
 * <p><b>ECDSA 只能签名验签，不能加解密</b>：本接口只实现 {@link SignatureCipher}，
 * EC 密钥的加密请走 {@link EciesHybridCipher}（secp256r1 ECDH 混合加密）。
 * 默认曲线为 {@code secp256r1}（P-256），签名算法 {@code SHA256withECDSA}；
 * 其余曲线（secp384r1/secp521r1）经 {@link #generateKeyPair(String)} 按曲线名生成、
 * 摘要随曲线强度选 SHA384/SHA512，本接口默认方法仍以 SHA256withECDSA 签名，
 * 调用方选曲线时须与摘要匹配（P-384 配 SHA384、P-521 配 SHA512）。</p>
 *
 * <p>公私钥形态统一为 DER：私钥 PKCS#8、公钥 X.509。由私钥派生公钥走
 * {@link PublicKeyDeriver}（别名 {@code ecdsa}，解析 ECPrivateKeySpec 重组），
 * 导入导出与 PEM 转换走成对二级接口（别名均为 {@code ecdsa}）。</p>
 *
 * <h2>使用示例</h2>
 * <pre>{@code
 * EcdsaSignatureCipher cipher = EcdsaSignatureCipher.create("jdk");
 *
 * KeyPair keyPair = cipher.generateKeyPair();           // secp256r1 + SHA256withECDSA
 * byte[] signature = cipher.sign(keyPair.getPrivate().getEncoded(), data);
 * boolean ok = cipher.verify(keyPair.getPublic().getEncoded(), data, signature);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 * @see SignatureCipher
 */
public interface EcdsaSignatureCipher extends SignatureCipher {

    /**
     * 创建指定提供者的 ECDSA 实例。
     *
     * @param provider 提供者名称，如 {@code jdk}、{@code bc}
     * @return ECDSA 实例
     */
    static EcdsaSignatureCipher create(String provider) {
        return ServiceProvider.of(EcdsaSignatureCipher.class).getNewExtension(provider);
    }

    /**
     * 生成 ECDSA 密钥对（默认曲线 secp256r1）。
     *
     * @return 包含公钥和私钥的 KeyPair
     */
    @Override
    KeyPair generateKeyPair();

    /**
     * 按曲线名生成 ECDSA 密钥对。
     *
     * @param curveName 曲线名，如 {@code secp256r1}、{@code secp384r1}、{@code secp521r1}
     * @return 包含公钥和私钥的 KeyPair
     */
    KeyPair generateKeyPair(String curveName);

    /**
     * ECDSA 签名（默认摘要 SHA256withECDSA 与 secp256r1 匹配；其余曲线请用
     * {@link #sign(byte[], byte[], String)} 指定摘要）。
     *
     * @param privateKey 私钥编码字节（PKCS#8 DER）
     * @param data       待签名数据
     * @return 签名值字节（DER 编码的 (r, s)）
     */
    @Override
    byte[] sign(byte[] privateKey, byte[] data);

    /**
     * ECDSA 验签（默认摘要 SHA256withECDSA）。
     *
     * @param publicKey 公钥编码字节（X.509 DER）
     * @param data      原始数据
     * @param signature 待验证签名
     * @return true 表示验签通过
     */
    @Override
    boolean verify(byte[] publicKey, byte[] data, byte[] signature);

    /**
     * 按摘要算法签名（如 {@code SHA384withECDSA} 配 secp384r1）。
     *
     * @param privateKey      私钥编码字节（PKCS#8 DER）
     * @param data            待签名数据
     * @param signatureAlgorithm JCA 签名算法名，如 {@code SHA384withECDSA}
     * @return 签名值字节
     */
    byte[] sign(byte[] privateKey, byte[] data, String signatureAlgorithm);

    /**
     * 按摘要算法验签。
     *
     * @param publicKey           公钥编码字节（X.509 DER）
     * @param data                原始数据
     * @param signature           待验证签名
     * @param signatureAlgorithm  JCA 签名算法名，如 {@code SHA384withECDSA}
     * @return true 表示验签通过
     */
    boolean verify(byte[] publicKey, byte[] data, byte[] signature, String signatureAlgorithm);
}
