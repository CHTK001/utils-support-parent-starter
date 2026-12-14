package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.utils.StringUtils;

/**
 * 加解密算法统一门面，支持链式调用。
 *
 * <p>遵循项目 {@code XxxFlow} 家风，作为<b>所有加解密算法的统一入口</b>：按算法名绑定，
 * 再按提供者经 SPI 解析实现（JDK 内置实现别名 {@code jdk}，BouncyCastle 别名 {@code bc}）。
 * 本门面只做「算法名 → 三级接口」的解析与链式配置，不承载算法本身；
 * 公私钥派生/导入导出/PEM 转换按算法名直接取对应二级接口
 * （{@link PublicKeyDeriver#create(String)} 等），不在本门面里转发。</p>
 *
 * <h2>使用示例</h2>
 * <pre>{@code
 * // 按算法名 + 提供者统一入口
 * byte[] enc = CipherFlow.of("sm2").provider("bc").sm2().encrypt(publicKey, data);
 * byte[] dec = CipherFlow.of("aes").aes().encrypt(key, data);
 *
 * // 具体算法直接链式（按算法名解析出对应类型）
 * byte[] rsaCt = CipherFlow.of("rsa").rsa().encrypt(publicKey, data);
 *
 * // Ed25519 签名验签（仅签名，不能加解密）
 * byte[] sig = CipherFlow.of("ed25519").ed25519().sign(privateKey, data);
 * boolean ok = CipherFlow.of("ed25519").ed25519().verify(publicKey, data, sig);
 *
 * // HPKE 混合加密（委托 HpkeFlow 门面）
 * HpkeFlow hpke = CipherFlow.of("hpke").hpkeFlow();
 * HpkeFlow.SealedMessage msg = hpke.receiverPk(receiverPub).aad(aad).seal(plain);
 * byte[] out = hpke.secretKey(receiverPriv).enc(msg.enc()).aad(aad).open(msg.ciphertext());
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
public final class CipherFlow {

    /**
     * 默认提供者（BouncyCastle）
     */
    private static final String DEFAULT_PROVIDER = "bc";

    /**
     * JDK 内置提供者
     */
    private static final String JDK_PROVIDER = "jdk";

    /**
     * ED25519 提供者：JDK 原生签名；BC 提供者经 {@link Ed25519SignatureCipher} 的
     * {@code bc} 别名在 jdk15on 模块登记时可用，未登记则显式失败。
     */
    private static final String ED25519_PROVIDER = "jdk";

    /**
     * 算法名
     */
    private String algorithm;

    /**
     * 提供者名称，默认 "bc"
     */
    private String provider = DEFAULT_PROVIDER;

    /**
     * 构造函数
     * @param algorithm 方法入参 algorithm
     */
    private CipherFlow(String algorithm) {
        this.algorithm = algorithm;
    }

    // ==================== 工厂 ====================

    /**
     * 按算法名创建门面（默认提供者 "bc"）。
     *
     * @param algorithm 算法名，如 "sm2"、"sm4"、"aes"、"hpke"、"ed25519"
     * @return 门面实例
     */
    public static CipherFlow of(String algorithm) {
        return new CipherFlow(algorithm);
    }

    /**
     * 按算法名 + 提供者创建门面。
     *
     * @param algorithm 算法名
     * @param provider  提供者名称，如 "bc"
     * @return 门面实例
     */
    public static CipherFlow of(String algorithm, String provider) {
        var flow = new CipherFlow(algorithm);
        if (StringUtils.isNotEmpty(provider)) {
            flow.provider = provider;
        }
        return flow;
    }

    // ==================== 配置（链式，返回 this） ====================

    /**
     * 切换算法名。
     *
     * @param algorithm 算法名
     * @return 当前门面
     */
    public CipherFlow algorithm(String algorithm) {
        this.algorithm = algorithm;
        return this;
    }

    /**
     * 切换提供者。
     *
     * @param provider 提供者名称，如 "bc"
     * @return 当前门面
     */
    public CipherFlow provider(String provider) {
        this.provider = provider;
        return this;
    }

    /**
     * 获取当前算法名。
     *
     * @return 算法名
     */
    public String algorithm() {
        return algorithm;
    }

    /**
     * 获取当前提供者。
     *
     * @return 提供者名称
     */
    public String provider() {
        return provider;
    }

    // ==================== 解析具体算法 ====================

    /**
     * 按绑定的算法名解析出对应 {@link Cipher} 实现（统一入口）。
     *
     * <p>{@code ed25519} 在此解析为 {@link Ed25519SignatureCipher}；
    * {@code sm2} / {@code rsa} 的解析结果同时实现 {@link AsymmetricCipher}
     * 与 {@link SignatureCipher}，调用方按窄类型使用。</p>
     *
     * @return 对应的 Cipher 实现
     * @throws IllegalArgumentException 未知算法名时
     */
    public Cipher resolve() {
        String name = algorithm == null ? "" : algorithm.toLowerCase();
        return switch (name) {
            case "aes" -> aes();
            case "des" -> des();
            case "rsa" -> rsa();
            case "sm2" -> sm2();
            case "sm4" -> sm4();
            case "ecies" -> ecies();
            case "hpke" -> hpke();
            case "ed25519" -> ed25519();
            case "ed448" -> ed448();
            case "ecdsa" -> ecdsa();
            case "chacha20" -> chacha20();
            case "chacha20-poly1305" -> chacha20Poly1305();
            case "blowfish" -> blowfish();
            case "pbkdf2" -> pbkdf2();
            case "twofish" -> twofish();
            case "noekeon" -> noekeon();
            case "desede", "3des" -> desede();
            default -> throw new IllegalArgumentException("未知算法: " + algorithm);
        };
    }

    /**
     * AES（JDK 内置实现，经 SPI 解析）
     * @return AesSymmetricCipher 对象
     */
    public AesSymmetricCipher aes() {
        return AesSymmetricCipher.create(JDK_PROVIDER);
    }

    /**
     * DES（JDK 内置实现，经 SPI 解析）
     * @return DesSymmetricCipher 对象
     */
    public DesSymmetricCipher des() {
        return DesSymmetricCipher.create(JDK_PROVIDER);
    }

    /**
     * RSA 非对称加解密 / 签名验签
     *
     * <p>门面默认提供者为 {@code bc}；本模块（common-starter）的 JDK RSA 实现
     * 只登记 {@code jdk}/{@code default} 别名，调用方在本模块内解析时须显式
     * {@code .provider("jdk")}，或在装配了 jdk15on 模块后用默认 {@code bc}。</p>
     *
     * @return RsaAsymmetricCipher 对象
     */
    public RsaAsymmetricCipher rsa() {
        return RsaAsymmetricCipher.create(provider);
    }

    /**
     * JDK RSA 非对称加解密 / 签名验签（显式 JDK 提供者）。
     *
     * @return RsaAsymmetricCipher 对象
     */
    public RsaAsymmetricCipher rsaJdk() {
        return RsaAsymmetricCipher.create(JDK_PROVIDER);
    }

    /**
     * SM2 非对称加解密 / 签名验签
     * @return Sm2AsymmetricCipher 对象
     */
    public Sm2AsymmetricCipher sm2() {
        return Sm2AsymmetricCipher.create(provider);
    }

    /**
     * SM4 对称加解密
     * @return Sm4SymmetricCipher 对象
     */
    public Sm4SymmetricCipher sm4() {
        return Sm4SymmetricCipher.create(provider);
    }

    /**
     * ECIES 椭圆曲线集成加密
     * @return EciesHybridCipher 对象
     */
    public EciesHybridCipher ecies() {
        return EciesHybridCipher.create(provider);
    }

    /**
     * HPKE（RFC 9180）混合公钥加密
     * @return HpkeHybridCipher 对象
     */
    public HpkeHybridCipher hpke() {
        return HpkeHybridCipher.create(provider);
    }

    /**
     * Ed25519 签名验签（仅签名，不能加解密）
     *
     * <p>Ed25519 在本仓只有 JDK 实现落在 common-starter（别名 {@code jdk}/
     * {@code default}），门面默认提供者为 {@code bc} 时调本方法会取不到实例。
     * 因此本方法<b>固定走 JDK 提供者</b>，不读取门面 provider；
     * 需要显式提供者时请调 {@link Ed25519SignatureCipher#create(String)}
     * 直接传 {@code "jdk"}。取不到时显式失败，不静默回落别的算法。</p>
     *
     * @return Ed25519SignatureCipher 对象
     */
    public Ed25519SignatureCipher ed25519() {
        return Ed25519SignatureCipher.create(ED25519_PROVIDER);
    }

    /**
     * JDK Ed25519 签名验签（显式 JDK 提供者）。
     *
     * @return Ed25519SignatureCipher 对象
     */
    public Ed25519SignatureCipher ed25519Jdk() {
        return Ed25519SignatureCipher.create(ED25519_PROVIDER);
    }

    /**
     * Ed448 签名验签（仅签名，不能加解密；固定走 JDK 提供者，与 ed25519() 同口径）
     *
     * @return Ed448SignatureCipher 对象
     */
    public Ed448SignatureCipher ed448() {
        return Ed448SignatureCipher.create(JDK_PROVIDER);
    }

    /**
     * ECDSA 签名验签（仅签名，不能加解密；固定走 JDK 提供者）
     *
     * @return EcdsaSignatureCipher 对象
     */
    public EcdsaSignatureCipher ecdsa() {
        return EcdsaSignatureCipher.create(JDK_PROVIDER);
    }

    /**
     * ChaCha20 流密码（纯流密码无认证；固定走 JDK 提供者）
     *
     * @return ChaCha20SymmetricCipher 对象
     */
    public ChaCha20SymmetricCipher chacha20() {
        return ChaCha20SymmetricCipher.create(JDK_PROVIDER);
    }

    /**
     * ChaCha20-Poly1305 AEAD（固定走 JDK 提供者）
     *
     * @return ChaCha20Poly1305SymmetricCipher 对象
     */
    public ChaCha20Poly1305SymmetricCipher chacha20Poly1305() {
        return ChaCha20Poly1305SymmetricCipher.create(JDK_PROVIDER);
    }

    /**
     * Blowfish 对称加解密（遗留兼容；固定走 JDK 提供者）
     *
     * @return BlowfishSymmetricCipher 对象
     */
    public BlowfishSymmetricCipher blowfish() {
        return BlowfishSymmetricCipher.create(JDK_PROVIDER);
    }

    /**
     * PBKDF2 密钥派生（默认 SHA256 档；其余档经
     * {@link Pbkdf2KeyDeriver#create(String)} 按算法名取）
     *
     * @return Pbkdf2KeyDeriver 对象
     */
    public Pbkdf2KeyDeriver pbkdf2() {
        return Pbkdf2KeyDeriver.create("PBKDF2WithHmacSHA256");
    }

    /**
     * Twofish 对称加解密
     * @return TwofishSymmetricCipher 对象
     */
    public TwofishSymmetricCipher twofish() {
        return TwofishSymmetricCipher.create(provider);
    }

    /**
     * Noekeon 对称加解密
     * @return NoekeonSymmetricCipher 对象
     */
    public NoekeonSymmetricCipher noekeon() {
        return NoekeonSymmetricCipher.create(provider);
    }

    /**
     * 3DES 对称加解密
     * @return DesedeSymmetricCipher 对象
     */
    public DesedeSymmetricCipher desede() {
        return DesedeSymmetricCipher.create(provider);
    }

    /**
     * HPKE 链式门面（委托 {@link HpkeFlow}）
     * @return HpkeFlow 对象
     */
    public HpkeFlow hpkeFlow() {
        return HpkeFlow.of(provider);
    }
}
