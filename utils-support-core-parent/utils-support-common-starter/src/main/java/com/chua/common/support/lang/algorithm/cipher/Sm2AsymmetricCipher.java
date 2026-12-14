package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

/**
 * SM2 非对称加解密接口（能力层 {@link AsymmetricCipher} + {@link SignatureCipher}）。
 *
 * <p>基于 SPI 机制加载实现，支持国密 SM2 算法的密钥生成、加密、解密、签名和验签操作。
 * SM2 是国家密码管理局发布的椭圆曲线公钥密码算法（GM/T 0003-2012），
 * 适用于商用密码应用中的数字签名、密钥协商和数据加密。加密采用 C1C3C2 模式的
 * SM2Engine，签名为 SM2Signer（默认标识 {@code 1234567812345678}）。</p>
 *
 * <p>公私钥派生、导入导出与 PEM 转换走成对二级接口（{@link PublicKeyDeriver} 等），
 * 当前 BC 实现未登记 {@code sm2} 别名时按名取派生会显式失败，不得静默假装。</p>
 *
 * <h2>使用示例</h2>
 * <pre>{@code
 * Sm2AsymmetricCipher sm2 = Sm2AsymmetricCipher.create("bc");
 * KeyPair keyPair = sm2.generateKeyPair();
 * byte[] ciphertext = sm2.encrypt(keyPair.getPublic().getEncoded(), plaintext);
 * byte[] decrypted = sm2.decrypt(keyPair.getPrivate().getEncoded(), ciphertext);
 * byte[] signature = sm2.sign(keyPair.getPrivate().getEncoded(), data);
 * boolean ok = sm2.verify(keyPair.getPublic().getEncoded(), data, signature);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 * @see Sm4SymmetricCipher
 * @see Cipher
 */
public interface Sm2AsymmetricCipher extends AsymmetricCipher, SignatureCipher {

    /**
     * 创建指定提供者的 SM2 加解密实例。
     *
     * <p>通过 SPI 机制根据提供者名称加载对应的 SM2 实现。
     * 当前内置支持 BouncyCastle 实现，提供者名称为 "bc"。</p>
     *
     * @param provider 提供者名称，如 "bc"（BouncyCastle）
     * @return Sm2AsymmetricCipher 实例
     * @throws com.chua.common.support.spi.ExtensionNotFoundException 当指定提供者不存在时抛出
     */
    static Sm2AsymmetricCipher create(String provider) {
        return ServiceProvider.of(Sm2AsymmetricCipher.class).getNewExtension(provider);
    }
}
