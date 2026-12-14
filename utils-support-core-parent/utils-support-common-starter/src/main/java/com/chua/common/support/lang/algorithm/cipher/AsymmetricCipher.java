package com.chua.common.support.lang.algorithm.cipher;

import java.security.KeyPair;

/**
 * 非对称加解密能力接口 —— 公钥加密、私钥解密的算法族标记。
 *
 * <p>二级接口（按能力分层）：一级为 {@link Cipher} 顶级标记，本接口为非对称能力层，
 * 三级为具体算法接口（如 {@code RsaAsymmetricCipher}）。公私钥的派生、导入导出与
 * PEM 转换不在本接口内，分别由成对的二级接口 {@link PublicKeyDeriver} /
 * {@link PrivateKeyDeriver}、{@link PublicKeyExporter} / {@link PrivateKeyExporter} /
 * {@link PublicKeyImporter} / {@link PrivateKeyImporter}、
 * {@link PemPublicKeyConverter} / {@link PemPrivateKeyConverter} 提供，
 * 具体算法接口按需组合实现。</p>
 *
 * <p>密钥形态统一为编码字节：公钥 X.509 SubjectPublicKeyInfo (DER)、
 * 私钥 PKCS#8 (DER)；签名算法另实现 {@link SignatureCipher}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface AsymmetricCipher extends Cipher {

    /**
     * 生成密钥对。
     *
     * @return 包含公钥和私钥的 KeyPair（JDK {@link KeyPair}，可直接取 DER 编码）
     */
    KeyPair generateKeyPair();

    /**
     * 公钥加密。
     *
     * @param publicKey 公钥编码字节（X.509 DER）
     * @param data      明文
     * @return 密文
     */
    byte[] encrypt(byte[] publicKey, byte[] data);

    /**
     * 私钥解密。
     *
     * @param privateKey 私钥编码字节（PKCS#8 DER）
     * @param ciphertext 密文
     * @return 明文
     */
    byte[] decrypt(byte[] privateKey, byte[] ciphertext);
}
