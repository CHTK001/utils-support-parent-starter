package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

import java.security.KeyPair;

/**
 * ECIES 椭圆曲线集成加密接口（混合加密族的 ECIES 三级接口）。
 *
 * <p>基于 SPI 机制加载实现，支持 ECIES 混合加密方案（密钥封装 + 对称加密）。
 * 使用椭圆曲线生成共享密钥，通过 KDF 派生对称密钥后加密数据，
 * 加密输出包含临时公钥、IV、密文和认证标签。</p>
 *
 * <p>本接口<b>不实现 {@link HybridCipher}</b>：ECIES 在本仓的门面是
 * {@code encrypt/decrypt} 一步式（临时公钥随密文输出、解密时先验标签），
 * 不暴露 {@code encap/recoverKey/seal/open} 原语。需要 KEM 原语形态的混合加密
 * 请用 {@link HpkeHybridCipher}。两者同属混合加密族，但契约形态不同，
 * 不得为了凑标记接口而互相冒充。</p>
 *
 * <p>输出必须带认证标签：只用 AES/CBC 而不认证，攻击者改写 IV 或密文字节后解密会静默成功，
 * 既构成 padding oracle，也让密文可被位翻转定向篡改。实现方需在解密时先校验标签、校验失败即拒绝。</p>
 *
 * <h2>使用示例</h2>
 * <pre>{@code
 * EciesHybridCipher cipher = EciesHybridCipher.create("bc");
 * KeyPair keyPair = cipher.generateKeyPair();
 * byte[] ciphertext = cipher.encrypt(keyPair.getPublic().getEncoded(), plaintext);
 * byte[] decrypted = cipher.decrypt(keyPair.getPrivate().getEncoded(), ciphertext);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 * @see HybridCipher
 */
public interface EciesHybridCipher extends Cipher {

    /**
     * 创建指定提供者的 ECIES 加解密实例。
     *
     * @param provider 提供者名称，如 "bc"（BouncyCastle）
     * @return EciesHybridCipher 实例
     * @throws com.chua.common.support.spi.ExtensionNotFoundException 当指定提供者不存在时抛出
     */
    static EciesHybridCipher create(String provider) {
        return ServiceProvider.of(EciesHybridCipher.class).getNewExtension(provider);
    }

    /**
     * 生成椭圆曲线密钥对。
     *
     * @return 包含公钥和私钥的 KeyPair
     */
    KeyPair generateKeyPair();

    /**
     * ECIES 加密。
     *
     * @param publicKey 公钥编码字节
     * @param data      待加密的明文数据
     * @return 加密后的密文数据
     */
    byte[] encrypt(byte[] publicKey, byte[] data);

    /**
     * ECIES 解密。
     *
     * @param privateKey 私钥编码字节
     * @param ciphertext 待解密的密文数据
     * @return 解密后的明文数据
     */
    byte[] decrypt(byte[] privateKey, byte[] ciphertext);
}
