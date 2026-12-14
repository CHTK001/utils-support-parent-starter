package com.chua.common.support.lang.algorithm.cipher;

/**
 * 加解密算法顶级接口 —— 一级标记，二级为能力层，三级为具体算法接口。
 *
 * <p>所有加解密算法的顶层标记接口，定义了密码算法的统一抽象类型。
 * 具体算法实现通过 SPI 机制加载，支持对称加密（如 SM4）、非对称加密（如 SM2/RSA）、
 * 签名验签（如 Ed25519）与混合公钥加密（如 HPKE/ECIES）四大家族。</p>
 *
 * <p>需要统一获取各算法实现并链式调用时，请使用 {@link CipherFlow}（统一门面）。</p>
 *
 * <h2>分层</h2>
 * <ul>
 *   <li><b>一级（本接口）</b>：{@code Cipher} —— 所有算法契约的根标记</li>
 *   <li><b>二级（能力层）</b>：{@link SymmetricCipher}（对称）、{@link AsymmetricCipher}（非对称加解密）、
 *       {@link SignatureCipher}（签名验签）、{@link HybridCipher}（KEM 原语形态的混合加密）；
 *       公私钥派生/导入导出/PEM 转换另有成对二级接口
 *       {@link PublicKeyDeriver}/{@link PrivateKeyDeriver}、
 *       {@link PublicKeyExporter}/{@link PrivateKeyExporter}、
 *       {@link PublicKeyImporter}/{@link PrivateKeyImporter}、
 *       {@link PemPublicKeyConverter}/{@link PemPrivateKeyConverter}</li>
 *   <li><b>三级（具体算法）</b>：{@link AesSymmetricCipher}、{@link Sm4SymmetricCipher}、{@link DesSymmetricCipher}（已废弃）、
 *       {@link DesedeSymmetricCipher}、{@link NoekeonSymmetricCipher}、{@link TwofishSymmetricCipher}、
 *       {@link RsaAsymmetricCipher}、{@link Sm2AsymmetricCipher}、
 *       {@link Ed25519SignatureCipher}、{@link EciesHybridCipher}、{@link HpkeHybridCipher}</li>
 * </ul>
 *
 * <p>实现类名口径：{@code Jdk} 前缀为 JDK 内置实现，{@code Bc} 前缀为 BouncyCastle 实现
 * （在 {@code utils-support-jdk15on-starter}）；{@code CipherFlow} 只做
 * 算法名→接口的解析与链式门面，不承载算法本身。</p>
 *
 * @author CH
 * @since 2026/07/16
 * @see CipherFlow
 */
public interface Cipher {
}
