// A20/A30/A31: 含 RSA/ECB/PKCS1Padding、SHA256withRSA 等协议常量，属非业务魔法值场景。
package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.annotations.Spi;

import java.math.BigInteger;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPrivateCrtKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;

/**
 * JDK 内置 RSA 加解密 / 签名验签实现（2048 / 4096 位）。
 *
 * <p>加密变换 {@code RSA/ECB/PKCS1Padding}、签名 {@code SHA256withRSA}；
 * 密钥长度只收 2048 与 4096（1024 位已废弃）。本类同时实现公钥派生二级接口
 * （{@link PublicKeyDeriver}，别名 {@code rsa}）：由 PKCS#8 私钥解析出 CRT 参数
 * (n, e) 后重组 X.509 公钥 DER，无随机数、可重复调用；
 * 公私钥导入导出与 PEM 转换由 {@code JdkRsaKeySupport} 提供
 * （{@code @Spi("rsa")}，登记到六个二级接口的扩展索引）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"jdk", "default"})
public class JdkRsaCipher implements RsaAsymmetricCipher, PublicKeyDeriver {

    /**
     * 密钥算法名称
     */
    private static final String KEY_ALGORITHM = "RSA";

    /**
     * 加密转换算法
     */
    private static final String CIPHER_ALGORITHM = "RSA/ECB/PKCS1Padding";

    /**
     * 签名算法名称
     */
    private static final String SIGNATURE_ALGORITHM = "SHA256withRSA";

    /**
     * 支持的密钥长度（位）：2048 与 4096
     */
    private static final int[] SUPPORTED_KEY_SIZES = {2048, 4096};

    /**
     * 随机数发生器
     */
    private static final SecureRandom RANDOM = new SecureRandom();

    @Override
    public KeyPair generateKeyPair(int keySize) {
        if (!isSupported(keySize)) {
            throw new IllegalArgumentException("RSA 密钥长度仅支持 2048 与 4096 位，收到：" + keySize);
        }
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance(KEY_ALGORITHM);
            gen.initialize(keySize, RANDOM);
            return gen.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException("RSA 密钥对生成失败", e);
        }
    }

    @Override
    public byte[] encrypt(byte[] publicKey, byte[] data) {
        try {
            PublicKey key = KeyFactory.getInstance(KEY_ALGORITHM)
                    .generatePublic(new X509EncodedKeySpec(publicKey));
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance(CIPHER_ALGORITHM);
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key);
            return cipher.doFinal(data);
        } catch (Exception e) {
            throw new IllegalStateException("RSA 加密失败", e);
        }
    }

    @Override
    public byte[] decrypt(byte[] privateKey, byte[] ciphertext) {
        try {
            PrivateKey key = KeyFactory.getInstance(KEY_ALGORITHM)
                    .generatePrivate(new PKCS8EncodedKeySpec(privateKey));
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance(CIPHER_ALGORITHM);
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, key);
            return cipher.doFinal(ciphertext);
        } catch (Exception e) {
            throw new IllegalStateException("RSA 解密失败", e);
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
            throw new IllegalStateException("RSA 签名失败", e);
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
            throw new IllegalStateException("RSA 验签失败", e);
        }
    }

    @Override
    public byte[] derivePublicKey(byte[] privateKey) {
        try {
            PrivateKey key = KeyFactory.getInstance(KEY_ALGORITHM)
                    .generatePrivate(new PKCS8EncodedKeySpec(privateKey));
            if (!(key instanceof java.security.interfaces.RSAPrivateCrtKey crt)) {
                throw new IllegalArgumentException("非 RSA CRT 私钥，无法派生公钥");
            }
            BigInteger modulus = crt.getModulus();
            BigInteger exponent = crt.getPublicExponent();
            PublicKey publicKey = KeyFactory.getInstance(KEY_ALGORITHM)
                    .generatePublic(new RSAPublicKeySpec(modulus, exponent));
            return publicKey.getEncoded();
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("RSA 公钥派生失败", e);
        }
    }

    private static boolean isSupported(int keySize) {
        for (int size : SUPPORTED_KEY_SIZES) {
            if (size == keySize) {
                return true;
            }
        }
        return false;
    }
}
