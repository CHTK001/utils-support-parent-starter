// A20/A30/A31: 含 Ed448 等协议常量，属非业务魔法值场景。
package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.annotations.Spi;

import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.NamedParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

/**
 * JDK 内置 Ed448 签名验签实现（RFC 8032，PureEdDSA，Edwards448）。
 *
 * <p>三件事的落点：生成走 {@code KeyPairGenerator("Ed448")} 初始化
 * {@code NamedParameterSpec("Ed448")}；签名/验签走 {@code Signature("Ed448")}；
 * 私钥派公钥走 {@link Ed448Support} 的曲线标量乘（JDK 的 EdEC 私钥不暴露
 * 派生公钥入口，与 Ed25519 同口径）。公私钥导入导出与 PEM 转换由
 * {@code JdkEd448KeySupport} 提供（{@code @Spi("ed448")}，
 * 登记到六个二级接口的扩展索引）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"jdk", "default"})
public class JdkEd448SignatureCipher implements Ed448SignatureCipher, PublicKeyDeriver, PrivateKeyDeriver {

    /**
     * 算法名称
     */
    private static final String KEY_ALGORITHM = "Ed448";

    /**
     * 签名算法名称（PureEdDSA，无预哈希）
     */
    private static final String SIGNATURE_ALGORITHM = "Ed448";

    /**
     * 随机数发生器
     */
    private static final SecureRandom RANDOM = new SecureRandom();

    @Override
    public KeyPair generateKeyPair() {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance(KEY_ALGORITHM);
            gen.initialize(new NamedParameterSpec(KEY_ALGORITHM), RANDOM);
            return gen.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException("Ed448 密钥对生成失败", e);
        }
    }

    @Override
    public byte[] sign(byte[] privateKey, byte[] data) {
        try {
            PrivateKey key = KeyFactory.getInstance(KEY_ALGORITHM)
                    .generatePrivate(new PKCS8EncodedKeySpec(privateKey));
            Signature signature = Signature.getInstance(SIGNATURE_ALGORITHM);
            signature.initSign(key);
            signature.update(data);
            return signature.sign();
        } catch (Exception e) {
            throw new IllegalStateException("Ed448 签名失败", e);
        }
    }

    @Override
    public boolean verify(byte[] publicKey, byte[] data, byte[] signature) {
        try {
            PublicKey key = KeyFactory.getInstance(KEY_ALGORITHM)
                    .generatePublic(new X509EncodedKeySpec(publicKey));
            Signature verifier = Signature.getInstance(SIGNATURE_ALGORITHM);
            verifier.initVerify(key);
            verifier.update(data);
            return verifier.verify(signature);
        } catch (Exception e) {
            throw new IllegalStateException("Ed448 验签失败", e);
        }
    }

    @Override
    public byte[] derivePublicKey(byte[] privateKey) {
        return Ed448Support.x509FromPkcs8(privateKey);
    }

    @Override
    public byte[] derivePrivateKey(byte[] seed) {
        return Ed448Support.pkcs8FromSeed(seed);
    }
}
