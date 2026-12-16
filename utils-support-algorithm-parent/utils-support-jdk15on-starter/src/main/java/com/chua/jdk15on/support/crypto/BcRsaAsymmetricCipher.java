package com.chua.jdk15on.support.crypto;

import com.chua.common.support.lang.algorithm.cipher.PublicKeyDeriver;
import com.chua.common.support.lang.algorithm.cipher.RsaAsymmetricCipher;
import com.chua.common.support.spi.annotations.Spi;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Security;
import java.security.Signature;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;

/**
 * 基于 bouncycastle 的 RSA 非对称加解密实现
 *
 * <p>通过 SPI 机制以 "bc" 名称注册，使用 BouncyCastle 提供者
 * 实现 RSA 密钥生成、加密、解密、签名和验签。
 * 密钥长度只收 2048 与 4096 位（1024 位已废弃），签名算法采用 SHA256withrsa。
 *
 * <p>本类同时实现公钥派生（{@link PublicKeyDeriver}，别名 {@code rsa}）：
 * 由 PKCS#8 私钥解析 CRT 参数 (n, e) 后重组 X.509 公钥，与 JDK 实现行为一致。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"bc", "bouncycastle"})
public class BcRsaAsymmetricCipher implements RsaAsymmetricCipher, PublicKeyDeriver {

    /**
     * 提供者
     */
    private static final String PROVIDER = "BC";
    /**
     * 键_algorithm
     */
    private static final String KEY_ALGORITHM = "RSA";
    /**
     * Cipher_algorithm
     */
    private static final String CIPHER_ALGORITHM = "RSA/ECB/PKCS1Padding";
    /**
     * 签名_algorithm
     */
    private static final String SIGNATURE_ALGORITHM = "SHA256withRSA";

    static {
        if (Security.getProvider(PROVIDER) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    /**
     * generate键pair
     */
    @Override
    public KeyPair generateKeyPair(int keySize) {
        if (keySize != 2048 && keySize != 4096) {
            throw new IllegalArgumentException("RSA 密钥长度仅支持 2048 与 4096 位，收到：" + keySize);
        }
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance(KEY_ALGORITHM, PROVIDER);
            gen.initialize(keySize, new SecureRandom());
            return gen.generateKeyPair();
        } catch (Exception e) {
            throw new RuntimeException("RSA 密钥对生成失败", e);
        }
    }

    /**
     * Encrypt
     */
    @Override
    public byte[] encrypt(byte[] publicKey, byte[] data) {
        try {
            KeyFactory keyFactory = KeyFactory.getInstance(KEY_ALGORITHM, PROVIDER);
            PublicKey pubKey = keyFactory.generatePublic(new X509EncodedKeySpec(publicKey));
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance(CIPHER_ALGORITHM, PROVIDER);
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, pubKey);
            return cipher.doFinal(data);
        } catch (Exception e) {
            throw new RuntimeException("RSA 加密失败", e);
        }
    }

    /**
     * Decrypt
     */
    @Override
    public byte[] decrypt(byte[] privateKey, byte[] ciphertext) {
        try {
            KeyFactory keyFactory = KeyFactory.getInstance(KEY_ALGORITHM, PROVIDER);
            PrivateKey privKey = keyFactory.generatePrivate(new PKCS8EncodedKeySpec(privateKey));
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance(CIPHER_ALGORITHM, PROVIDER);
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, privKey);
            return cipher.doFinal(ciphertext);
        } catch (Exception e) {
            throw new RuntimeException("RSA 解密失败", e);
        }
    }

    /**
     * 标志
     */
    @Override
    public byte[] sign(byte[] privateKey, byte[] data) {
        try {
            KeyFactory keyFactory = KeyFactory.getInstance(KEY_ALGORITHM, PROVIDER);
            PrivateKey privKey = keyFactory.generatePrivate(new PKCS8EncodedKeySpec(privateKey));
            Signature signature = Signature.getInstance(SIGNATURE_ALGORITHM, PROVIDER);
            signature.initSign(privKey);
            signature.update(data);
            return signature.sign();
        } catch (Exception e) {
            throw new RuntimeException("RSA 签名失败", e);
        }
    }

    /**
     * 验证
     */
    @Override
    public boolean verify(byte[] publicKey, byte[] data, byte[] signature) {
        try {
            KeyFactory keyFactory = KeyFactory.getInstance(KEY_ALGORITHM, PROVIDER);
            PublicKey pubKey = keyFactory.generatePublic(new X509EncodedKeySpec(publicKey));
            Signature sig = Signature.getInstance(SIGNATURE_ALGORITHM, PROVIDER);
            sig.initVerify(pubKey);
            sig.update(data);
            return sig.verify(signature);
        } catch (Exception e) {
            throw new RuntimeException("RSA 验签失败", e);
        }
    }

    @Override
    public byte[] derivePublicKey(byte[] privateKey) {
        try {
            KeyFactory keyFactory = KeyFactory.getInstance(KEY_ALGORITHM, PROVIDER);
            PrivateKey key = keyFactory.generatePrivate(new PKCS8EncodedKeySpec(privateKey));
            if (!(key instanceof RSAPrivateCrtKey crt)) {
                throw new IllegalArgumentException("非 RSA CRT 私钥，无法派生公钥");
            }
            PublicKey publicKey = keyFactory.generatePublic(
                    new RSAPublicKeySpec(crt.getModulus(), crt.getPublicExponent()));
            return publicKey.getEncoded();
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("RSA 公钥派生失败", e);
        }
    }
}
