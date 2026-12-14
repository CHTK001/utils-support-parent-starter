package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;

import java.nio.charset.StandardCharsets;

/**
 * PBKDF2 密钥派生接口（RFC 8018，基于 HMAC 的口令派生）。
 *
 * <p>二级接口（按能力分层）：本接口是 {@code SecretKeyFactory} 家族的标记，
 * 五个三级接口对应 JDK 原生的五种 PRF：{@code PBKDF2WithHmacSHA1}、
 * {@code PBKDF2WithHmacSHA224}、{@code PBKDF2WithHmacSHA256}、
 * {@code PBKDF2WithHmacSHA384}、{@code PBKDF2WithHmacSHA512}，
 * 均经 SPI 按提供者 {@code jdk} 解析（{@code bc} 别名在 jdk15on 模块登记时同样可用）。
 * SHA1 档仅作遗留兼容，新项目请用 SHA256 以上档位且迭代次数 ≥ 600000
 * （OWASP 口径）；本接口的 {@link #deriveKey(char[], byte[], int, int)}
 * 只做确定性派生，不生成盐、不校验强度，盐与迭代次数由调用方负责。</p>
 *
 * <p>与现有 {@code network.crypto.Hkdf}（HKDF-SHA256，RFC 5869 手工实现）
 * 分工不同：HKDF 吃高熵输入密钥材料做扩展，PBKDF2 吃低熵口令做拉伸，
 * 两者不得互相冒充；口令场景禁止用 HKDF 顶替 PBKDF2。</p>
 *
 * <h2>使用示例</h2>
 * <pre>{@code
 * Pbkdf2Sha256KeyDeriver deriver = Pbkdf2Sha256KeyDeriver.create("jdk");
 * byte[] salt = randomBytes(16);
 * byte[] key = deriver.deriveKey(password.toCharArray(), salt, 600000, 256);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 * @see CipherFlow
 */
public interface Pbkdf2KeyDeriver extends Cipher {

    /**
     * JCA 算法名（如 {@code PBKDF2WithHmacSHA256}），同时是 SPI 别名来源。
     *
     * @return 算法名
     */
    String algorithm();

    /**
     * 由口令派生密钥。
     *
     * @param password     口令字符
     * @param salt         盐字节，不得为空
     * @param iterations   迭代次数，必须为正数
     * @param keyLengthBits 派生密钥长度（位），必须为正数
     * @return 派生密钥字节（长度 = {@code keyLengthBits / 8}）
     */
    byte[] deriveKey(char[] password, byte[] salt, int iterations, int keyLengthBits);

    /**
     * 由口令字符串派生密钥（UTF-8 转字符数组后委托字符重载）。
     *
     * @param password      口令字符串
     * @param salt          盐字节，不得为空
     * @param iterations    迭代次数，必须为正数
     * @param keyLengthBits 派生密钥长度（位）
     * @return 派生密钥字节
     */
    default byte[] deriveKey(String password, byte[] salt, int iterations, int keyLengthBits) {
        if (password == null) {
            throw new IllegalArgumentException("口令不能为空");
        }
        return deriveKey(password.toCharArray(), salt, iterations, keyLengthBits);
    }

    /**
     * 按算法名创建派生器（门户入口，只经 SPI 按名取实现）。
     *
     * @param algorithm 算法名，如 {@code PBKDF2WithHmacSHA256}
     * @return 派生器实例
     */
    static Pbkdf2KeyDeriver create(String algorithm) {
        if (algorithm == null) {
            return null;
        }
        Pbkdf2KeyDeriver deriver = ServiceProvider.of(Pbkdf2KeyDeriver.class)
                .getNewExtension(algorithm, algorithm);
        return deriver != null && algorithm.equals(deriver.algorithm()) ? deriver : null;
    }

    /**
     * 按提供者 + 算法名创建派生器（门户入口）。
     *
     * <p>SPI 别名维度即算法名：{@code provider} 参数只用于文档对齐，
     * 实际取用仍按 {@code algorithm} 命中实现（JDK 五个 PRF 共用同一实现类
     * {@code JdkPbkdf2KeyDeriver} 按构造入参区分算法）。提供的
     * {@code provider} 若为 {@code bc} 且 jdk15on 已登记对应别名同样可用；
     * 未命中返回 null，由调用方显式失败，不静默回落别的算法。</p>
     *
     * @param provider  提供者名称，如 {@code jdk}、{@code bc}（仅文档对齐，不参与别名匹配）
     * @param algorithm 算法名，如 {@code PBKDF2WithHmacSHA256}
     * @return 派生器实例，未命中返回 null
     */
    static Pbkdf2KeyDeriver create(String provider, String algorithm) {
        if (algorithm == null) {
            return null;
        }
        Pbkdf2KeyDeriver deriver = ServiceProvider.of(Pbkdf2KeyDeriver.class)
                .getNewExtension(algorithm, algorithm);
        return deriver != null && algorithm.equals(deriver.algorithm()) ? deriver : null;
    }
}
