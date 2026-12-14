package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

/**
 * HPKE（Hybrid Public Key Encryption，RFC 9180）混合公钥加密接口。
 *
 * <p>基于 SPI 机制加载实现，将 <b>密钥封装机制（KEM）</b> 与 <b>认证加密（AEAD）</b> 结合：
 * 先通过椭圆曲线密钥协商封装/派生出一把对称密钥，再用该对称密钥对数据进行 AEAD 加密。
 * 相比纯非对称加密（RSA/SM2）性能更高、更适合加密大数据；相比纯对称加密具备密钥协商能力、
 * 无需预先共享对称密钥。</p>
 *
 * <p>默认实现基于 X25519 + HKDF-SHA256 + AES-256-GCM（RFC 9180 base 模式，无 PSK）。</p>
 *
 * <h2>原语</h2>
 * 本接口提供 RFC 9180 base 模式的五个原语（能力层 {@link HybridCipher}）：
 * {@link #generateKeyPair}、{@link #encap}、{@link #recoverKey}、{@link #seal}、{@link #open}。
 *
 * <h2>门面链式调用</h2>
 * 需要把「封装 + 加密」「开包 + 解密」串成一条链时，请使用 {@link HpkeFlow} 门面：
 * <pre>{@code
 * byte[][] keys = HpkeFlow.of().keys();
 *
 * HpkeFlow.SealedMessage msg = HpkeFlow.of()
 *         .receiverPk(keys[0]).aad(aad).seal(plain);      // 发送方
 * byte[] out = HpkeFlow.of()
 *         .secretKey(keys[1]).enc(msg.enc()).aad(aad).open(msg.ciphertext()); // 接收方
 * }</pre>
 *
 * <p>说明：{@code ikm}（输入密钥材料，如共享口令）与 {@code aad}（附加认证数据）均可为 null，
 * 发送方与接收方必须使用完全相同的 {@code ikm} 与 {@code aad} 才能成功解密。</p>
 *
 * @author CH
 * @since 4.0.0.51
 * @see HpkeFlow
 * @see EciesHybridCipher
 * @see RsaAsymmetricCipher
 * @see Cipher
 */
public interface HpkeHybridCipher extends HybridCipher {

    /**
     * 创建指定提供者的 HPKE 加解密实例。
     *
     * <p>通过 SPI 机制根据提供者名称加载对应的 HPKE 实现。
     * 当前内置基于 BouncyCastle 原语的实现，提供者名称为 "bc"。</p>
     *
     * @param provider 提供者名称，如 "bc"
     * @return HpkeHybridCipher 实例
     * @throws com.chua.common.support.spi.ExtensionNotFoundException 当指定提供者不存在时抛出
     */
    static HpkeHybridCipher create(String provider) {
        return ServiceProvider.of(HpkeHybridCipher.class).getNewExtension(provider);
    }
}
