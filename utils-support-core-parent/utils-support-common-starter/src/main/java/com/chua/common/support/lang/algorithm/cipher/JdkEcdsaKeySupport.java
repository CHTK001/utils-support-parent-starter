package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.annotations.Spi;

import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

/**
 * JDK ECDSA 公私钥导入导出与 PEM 转换实现（二级接口的 ECDSA 侧）。
 *
 * <p>DER 形态即 JDK 的 PKCS#8 / X.509 编码；PEM 形态走成对接口的默认实现
 * （{@code BEGIN PUBLIC KEY} / {@code BEGIN PRIVATE KEY}）。
 * 六个二级接口共用本类一个实现，SPI 索引须把本类分别登记到
 * {@link PublicKeyExporter}、{@link PrivateKeyExporter}、
 * {@link PublicKeyImporter}、{@link PrivateKeyImporter}、
 * {@link PemPublicKeyConverter}、{@link PemPrivateKeyConverter} 六个索引中，
 * 别名均为 {@code ecdsa}。ECDSA 私钥派公钥走 {@code JdkEcdsaSignatureCipher} 的
 * {@link PublicKeyDeriver} 实现（同名别名登记到派生索引）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("ecdsa")
public class JdkEcdsaKeySupport implements PublicKeyExporter, PrivateKeyExporter,
        PublicKeyImporter, PrivateKeyImporter, PemPublicKeyConverter, PemPrivateKeyConverter {

    /**
     * JCA 密钥算法名称
     */
    private static final String KEY_ALGORITHM = "EC";

    /**
     * SPI / 门户算法别名
     */
    private static final String PORTAL_ALGORITHM = "ecdsa";

    @Override
    public byte[] exportPublicKey(PublicKey publicKey) {
        if (publicKey == null) {
            throw new IllegalArgumentException("公钥不能为空");
        }
        return publicKey.getEncoded();
    }

    @Override
    public byte[] exportPrivateKey(PrivateKey privateKey) {
        if (privateKey == null) {
            throw new IllegalArgumentException("私钥不能为空");
        }
        return privateKey.getEncoded();
    }

    @Override
    public PublicKey importPublicKey(byte[] encoded) {
        if (encoded == null || encoded.length == 0) {
            throw new IllegalArgumentException("公钥编码不能为空");
        }
        try {
            return KeyFactory.getInstance(KEY_ALGORITHM)
                    .generatePublic(new X509EncodedKeySpec(encoded));
        } catch (Exception e) {
            throw new IllegalStateException("ECDSA 公钥导入失败：" + e.getMessage(), e);
        }
    }

    @Override
    public PrivateKey importPrivateKey(byte[] encoded) {
        if (encoded == null || encoded.length == 0) {
            throw new IllegalArgumentException("私钥编码不能为空");
        }
        try {
            return KeyFactory.getInstance(KEY_ALGORITHM)
                    .generatePrivate(new PKCS8EncodedKeySpec(encoded));
        } catch (Exception e) {
            throw new IllegalStateException("ECDSA 私钥导入失败：" + e.getMessage(), e);
        }
    }

    @Override
    public String algorithm() {
        return PORTAL_ALGORITHM;
    }
}
