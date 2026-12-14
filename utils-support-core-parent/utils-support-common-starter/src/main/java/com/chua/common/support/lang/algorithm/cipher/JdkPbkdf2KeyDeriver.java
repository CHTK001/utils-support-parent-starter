package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.annotations.Spi;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.spec.KeySpec;
import java.util.Arrays;

/**
 * JDK 内置 PBKDF2 密钥派生实现（RFC 8018，五个 PRF 共用一类）。
 *
 * <p>一个实现类服务全部五个 PRF 别名：{@code PBKDF2WithHmacSHA1}、
 * {@code PBKDF2WithHmacSHA224}、{@code PBKDF2WithHmacSHA256}、
 * {@code PBKDF2WithHmacSHA384}、{@code PBKDF2WithHmacSHA512}，
 * 构造时按入参锁定算法；无参构造（SPI 默认形态）默认 SHA256 档。
 * SPI 索引须把本类分别登记到 {@link Pbkdf2KeyDeriver} 的五个算法别名下，
 * 实现类同时标五个 {@code @Spi} 别名以便按名扫描命中。
 * 本类不生成盐、不校验迭代强度（口令拉伸参数由调用方负责，
 * 强度口径见 {@link Pbkdf2KeyDeriver}）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"PBKDF2WithHmacSHA1", "PBKDF2WithHmacSHA224", "PBKDF2WithHmacSHA256",
        "PBKDF2WithHmacSHA384", "PBKDF2WithHmacSHA512"})
public class JdkPbkdf2KeyDeriver implements Pbkdf2KeyDeriver {

    /**
     * 默认算法（无参构造形态）
     */
    private static final String DEFAULT_ALGORITHM = "PBKDF2WithHmacSHA256";

    /**
     * 本实例锁定的 JCA 算法名
     */
    private final String algorithm;

    /**
     * 无参构造（SPI 默认形态，默认 SHA256 档）。
     */
    public JdkPbkdf2KeyDeriver() {
        this(DEFAULT_ALGORITHM);
    }

    /**
     * 按算法名构造。
     *
     * @param algorithm JCA 算法名，如 {@code PBKDF2WithHmacSHA256}
     */
    public JdkPbkdf2KeyDeriver(String algorithm) {
        this.algorithm = algorithm == null ? DEFAULT_ALGORITHM : algorithm;
    }

    @Override
    public String algorithm() {
        return algorithm;
    }

    @Override
    public byte[] deriveKey(char[] password, byte[] salt, int iterations, int keyLengthBits) {
        if (password == null || password.length == 0) {
            throw new IllegalArgumentException("口令不能为空");
        }
        if (salt == null || salt.length == 0) {
            throw new IllegalArgumentException("盐不能为空");
        }
        if (iterations <= 0) {
            throw new IllegalArgumentException("迭代次数必须为正数");
        }
        if (keyLengthBits <= 0) {
            throw new IllegalArgumentException("密钥长度必须为正数");
        }
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance(algorithm);
            KeySpec spec = new PBEKeySpec(password, salt, iterations, keyLengthBits);
            return factory.generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("PBKDF2 派生失败（" + algorithm + "）", e);
        } finally {
            Arrays.fill(password, '\0');
        }
    }
}
