package com.chua.common.support.lang.algorithm.cipher;

/**
 * 签名验签能力接口 —— 私钥签名、公钥验签的算法族标记。
 *
 * <p>二级接口（按能力分层）：DSA 类算法与 RSA / SM2 等可同时实现
 * {@link AsymmetricCipher}（加解密）与本接口（签名验签）；Ed25519 只能签名验签，
 * 不实现加解密（见 {@code Ed25519SignatureCipher}）。公私钥的派生、导入导出与
 * PEM 转换由成对二级接口提供，见 {@link PublicKeyDeriver} 等。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface SignatureCipher extends Cipher {

    /**
     * 生成密钥对（签名方私钥 + 验签方公钥）。
     *
     * @return 包含公钥和私钥的 KeyPair
     */
    java.security.KeyPair generateKeyPair();

    /**
     * 签名。
     *
     * @param privateKey 私钥编码字节（PKCS#8 DER）
     * @param data       待签名数据
     * @return 签名值字节
     */
    byte[] sign(byte[] privateKey, byte[] data);

    /**
     * 验签。
     *
     * @param publicKey 公钥编码字节（X.509 DER）
     * @param data      原始数据
     * @param signature 待验证签名
     * @return true 表示验签通过
     */
    boolean verify(byte[] publicKey, byte[] data, byte[] signature);
}
