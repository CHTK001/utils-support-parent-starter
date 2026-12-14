// A20/A30/A31: 含 ECDSA/EC 等协议常量，属非业务魔法值场景。
package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.annotations.Spi;

import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.ECFieldFp;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

/**
 * JDK 内置 ECDSA 签名验签实现（SunEC，默认 secp256r1 + SHA256withECDSA）。
 *
 * <p>三件事的落点：生成走 {@code KeyPairGenerator("EC")} 初始化
 * {@code ECGenParameterSpec(curve)}；签名/验签走 {@code Signature("SHAxxxwithECDSA")}；
 * 私钥派公钥走本类的 {@link PublicKeyDeriver} 实现（解析 ECPrivateKey 取
 * (d, params) 后用椭圆曲线点加/倍乘算 {@code d·G} 重组公钥 —— JDK 的 SunEC
 * 私钥不直接暴露公钥点，须经 {@code ECPrivateKey} 的参数与标量自行算点）。
 * 公私钥导入导出与 PEM 转换由 {@code JdkEcdsaKeySupport} 提供
 * （{@code @Spi("ecdsa")}，登记到六个二级接口的扩展索引）。</p>
 *
 * <p>曲线与摘要的匹配：secp256r1→SHA256、secp384r1→SHA384、secp521r1→SHA512；
 * 默认三元组（secp256r1 + SHA256withECDSA）与 {@link #sign(byte[], byte[])} /
 * {@link #verify(byte[], byte[], byte[])} 对齐，其余曲线须显式传摘要算法名，
 * 错配时 JDK 会抛签名异常，本类统一收敛为显式失败。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"jdk", "default"})
public class JdkEcdsaSignatureCipher implements EcdsaSignatureCipher, PublicKeyDeriver {

    /**
     * 密钥算法名称
     */
    private static final String KEY_ALGORITHM = "EC";

    /**
     * 默认曲线
     */
    private static final String DEFAULT_CURVE = "secp256r1";

    /**
     * 默认签名算法（与默认曲线匹配）
     */
    private static final String DEFAULT_SIGNATURE = "SHA256withECDSA";

    /**
     * 随机数发生器
     */
    private static final SecureRandom RANDOM = new SecureRandom();

    @Override
    public KeyPair generateKeyPair() {
        return generateKeyPair(DEFAULT_CURVE);
    }

    @Override
    public KeyPair generateKeyPair(String curveName) {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance(KEY_ALGORITHM);
            gen.initialize(new ECGenParameterSpec(curveName), RANDOM);
            return gen.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException("ECDSA 密钥对生成失败（曲线：" + curveName + "）", e);
        }
    }

    @Override
    public byte[] sign(byte[] privateKey, byte[] data) {
        return sign(privateKey, data, DEFAULT_SIGNATURE);
    }

    @Override
    public byte[] sign(byte[] privateKey, byte[] data, String signatureAlgorithm) {
        try {
            PrivateKey key = KeyFactory.getInstance(KEY_ALGORITHM)
                    .generatePrivate(new PKCS8EncodedKeySpec(privateKey));
            Signature signature = Signature.getInstance(signatureAlgorithm);
            signature.initSign(key);
            signature.update(data);
            return signature.sign();
        } catch (Exception e) {
            throw new IllegalStateException("ECDSA 签名失败（" + signatureAlgorithm + "）", e);
        }
    }

    @Override
    public boolean verify(byte[] publicKey, byte[] data, byte[] signature) {
        return verify(publicKey, data, signature, DEFAULT_SIGNATURE);
    }

    @Override
    public boolean verify(byte[] publicKey, byte[] data, byte[] signature, String signatureAlgorithm) {
        try {
            PublicKey key = KeyFactory.getInstance(KEY_ALGORITHM)
                    .generatePublic(new X509EncodedKeySpec(publicKey));
            Signature verifier = Signature.getInstance(signatureAlgorithm);
            verifier.initVerify(key);
            verifier.update(data);
            return verifier.verify(signature);
        } catch (Exception e) {
            throw new IllegalStateException("ECDSA 验签失败（" + signatureAlgorithm + "）", e);
        }
    }

    @Override
    public byte[] derivePublicKey(byte[] privateKey) {
        try {
            PrivateKey key = KeyFactory.getInstance(KEY_ALGORITHM)
                    .generatePrivate(new PKCS8EncodedKeySpec(privateKey));
            if (!(key instanceof ECPrivateKey ecPrivate)) {
                throw new IllegalArgumentException("非 EC 私钥，无法派生公钥");
            }
            ECParameterSpec params = ecPrivate.getParams();
            ECPoint publicPoint = scalarMultiply(params, ecPrivate.getS());
            PublicKey publicKey = KeyFactory.getInstance(KEY_ALGORITHM)
                    .generatePublic(new ECPublicKeySpec(publicPoint, params));
            return publicKey.getEncoded();
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("ECDSA 公钥派生失败", e);
        }
    }

    /**
     * 标量乘基点生成点（双倍-加，仿射坐标）。ECPrivateKeySpec 的 {@code d} 经
     * {@link ECPrivateKey#getS()} 取标量；曲线参数由私钥自带，无需另传曲线名。
     *
     * @param params 曲线参数（含生成元 G 与阶 n）
     * @param scalar 私钥标量 d（1 ≤ d < n）
     * @return 公钥点 {@code d·G}
     */
    private static ECPoint scalarMultiply(ECParameterSpec params, java.math.BigInteger scalar) {
        ECPoint generator = params.getGenerator();
        ECPoint result = ECPoint.POINT_INFINITY;
        ECPoint addend = generator;
        java.math.BigInteger s = scalar.mod(params.getOrder());
        for (int i = 0; i < s.bitLength(); i++) {
            if (s.testBit(i)) {
                result = add(params, result, addend);
            }
            addend = add(params, addend, addend);
        }
        return result;
    }

    /**
     * 椭圆曲线点加（仿射坐标，短 Weierstrass y² = x³ + ax + b）。
     *
     * @param params 曲线参数
     * @param p      第一点（可为无穷远点）
     * @param q      第二点（可为无穷远点）
     * @return 和点
     */
    private static ECPoint add(ECParameterSpec params, ECPoint p, ECPoint q) {
        if (ECPoint.POINT_INFINITY.equals(p)) {
            return q;
        }
        if (ECPoint.POINT_INFINITY.equals(q)) {
            return p;
        }
        java.math.BigInteger prime = ((ECFieldFp) params.getCurve().getField()).getP();
        java.math.BigInteger x1 = p.getAffineX();
        java.math.BigInteger y1 = p.getAffineY();
        java.math.BigInteger x2 = q.getAffineX();
        java.math.BigInteger y2 = q.getAffineY();
        java.math.BigInteger lambda;
        if (x1.equals(x2) && y1.equals(y2)) {
            // 点倍乘：λ = (3x₁² + a) / 2y₁
            java.math.BigInteger numerator = x1.multiply(x1).multiply(java.math.BigInteger.valueOf(3))
                    .add(params.getCurve().getA()).mod(prime);
            java.math.BigInteger denominator = y1.shiftLeft(1).mod(prime);
            lambda = numerator.multiply(denominator.modInverse(prime)).mod(prime);
        } else {
            // 点加：λ = (y₂ - y₁) / (x₂ - x₁)
            java.math.BigInteger numerator = y2.subtract(y1).mod(prime);
            java.math.BigInteger denominator = x2.subtract(x1).mod(prime);
            lambda = numerator.multiply(denominator.modInverse(prime)).mod(prime);
        }
        java.math.BigInteger x3 = lambda.multiply(lambda).subtract(x1).subtract(x2).mod(prime);
        java.math.BigInteger y3 = lambda.multiply(x1.subtract(x3)).subtract(y1).mod(prime);
        return new ECPoint(x3, y3);
    }
}
