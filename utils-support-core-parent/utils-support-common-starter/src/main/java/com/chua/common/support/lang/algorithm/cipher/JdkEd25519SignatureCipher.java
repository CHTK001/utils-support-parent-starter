// A20/A30/A31: 含 Ed25519/Signature 等协议常量，属非业务魔法值场景。
package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.annotations.Spi;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.security.KeyFactory;

/**
 * JDK 内置 Ed25519 签名验签实现（RFC 8032，PureEdDSA）。
 *
 * <p>三件事的落点：生成走 {@code KeyPairGenerator("Ed25519")}；
 * 签名/验签走 {@code Signature("Ed25519")}；私钥派公钥走 {@link Ed25519Support}
 * 的曲线标量乘（JDK 的 EdEC 私钥不暴露派生公钥的入口）。</p>
 *
 * <p>本类同时实现公钥/私钥派生二级接口（{@link PublicKeyDeriver} /
 * {@link PrivateKeyDeriver}），别名同为 {@code ed25519}、提供者别名 {@code jdk}/
 * {@code default}，以便按二级接口按名取用时拿到同一实现；
 * 公私钥导入导出与 PEM 转换由 {@code JdkEd25519KeySupport} 提供
 * （{@code @Spi("ed25519")}，登记到四个二级接口的扩展索引）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"jdk", "default"})
public class JdkEd25519SignatureCipher implements Ed25519SignatureCipher, PublicKeyDeriver, PrivateKeyDeriver {

    /**
     * 算法名称
     */
    private static final String KEY_ALGORITHM = "Ed25519";

    /**
     * 签名算法名称（PureEdDSA，无预哈希）
     */
    private static final String SIGNATURE_ALGORITHM = "Ed25519";

    /**
     * 随机数发生器
     */
    private static final SecureRandom RANDOM = new SecureRandom();

    @Override
    public KeyPair generateKeyPair() {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance(KEY_ALGORITHM);
            gen.initialize(new java.security.spec.NamedParameterSpec(KEY_ALGORITHM), RANDOM);
            return gen.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException("Ed25519 密钥对生成失败", e);
        }
    }

    @Override
    public byte[] sign(byte[] privateKey, byte[] data) {
        try {
            PrivateKey key = privateKey(privateKey);
            Signature signature = Signature.getInstance(SIGNATURE_ALGORITHM);
            signature.initSign(key);
            signature.update(data);
            return signature.sign();
        } catch (Exception e) {
            throw new IllegalStateException("Ed25519 签名失败", e);
        }
    }

    @Override
    public boolean verify(byte[] publicKey, byte[] data, byte[] signature) {
        try {
            PublicKey key = publicKey(publicKey);
            Signature verifier = Signature.getInstance(SIGNATURE_ALGORITHM);
            verifier.initVerify(key);
            verifier.update(data);
            return verifier.verify(signature);
        } catch (Exception e) {
            throw new IllegalStateException("Ed25519 验签失败", e);
        }
    }

    @Override
    public byte[] derivePublicKey(byte[] privateKey) {
        return Ed25519Support.x509FromPkcs8(privateKey);
    }

    @Override
    public byte[] derivePrivateKey(byte[] seed) {
        return Ed25519Support.pkcs8FromSeed(seed);
    }

    private static PrivateKey privateKey(byte[] encoded) throws Exception {
        return KeyFactory.getInstance(KEY_ALGORITHM)
                .generatePrivate(new PKCS8EncodedKeySpec(encoded));
    }

    private static PublicKey publicKey(byte[] encoded) throws Exception {
        return KeyFactory.getInstance(KEY_ALGORITHM)
                .generatePublic(new X509EncodedKeySpec(encoded));
    }
}
