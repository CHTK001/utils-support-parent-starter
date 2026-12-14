package com.chua.common.support.lang.algorithm.cipher;

import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/**
 * Ed25519 曲线运算的共享实现 —— 种子钳制、基点标量乘与点编码。
 *
 * <p>JDK 的 {@code EdEC} 接口只暴露密钥生成与签名原语，不能由私钥直接推出公钥，
 * 因此公钥派生须在此用 RFC 8032 的 Edwards25519 曲线运算完成：
 * 从 32 字节种子经 SHA-512 钳制得到标量 {@code a}，计算 {@code A = a·B}
 * （B 为基点），再编码为 32 字节公钥（小端序 y 坐标 + 最高位为 x 的奇偶标志）。
 * DER 容器（PKCS#8 / X.509）是固定前缀拼原始字节，解析时取末尾 32 字节。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
final class Ed25519Support {

    /** 字段素数 p = 2^255 - 19。 */
    private static final BigInteger P =
            BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));

    /** 曲线系数 d = -121665/121666 mod p。 */
    private static final BigInteger D = BigInteger.valueOf(-121665)
            .multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P);

    /** 基点 y 坐标 = 4/5 mod p。 */
    private static final BigInteger BASE_Y = BigInteger.valueOf(4)
            .multiply(BigInteger.valueOf(5).modInverse(P)).mod(P);

    /** 基点 x 坐标（恢复自曲线方程；RFC 8032 规定基点 x 为偶数根，即 bit0 = 0）。 */
    private static final BigInteger BASE_X = recoverBaseX(BASE_Y);

    /** 种子长度（字节）。 */
    static final int SEED_LENGTH = 32;

    /** 原始公钥长度（字节）。 */
    static final int PUBLIC_KEY_LENGTH = 32;

    /** PKCS#8 Ed25519 私钥 DER 前缀（48 字节容器中，种子位于末尾 32 字节）。 */
    static final byte[] PKCS8_PREFIX = hex(
            "302e020100300506032b657004220420");

    /** X.509 Ed25519 公钥 DER 前缀（44 字节容器中，原始公钥位于末尾 32 字节）。 */
    static final byte[] X509_PREFIX = hex(
            "302a300506032b6570032100");

    private Ed25519Support() {
    }

    /**
     * 由 32 字节种子派生 PKCS#8 私钥 DER。
     *
     * @param seed 32 字节种子
     * @return PKCS#8 DER（48 字节）
     * @throws IllegalArgumentException 种子为空或非 32 字节时
     */
    static byte[] pkcs8FromSeed(byte[] seed) {
        if (seed == null || seed.length != SEED_LENGTH) {
            throw new IllegalArgumentException("Ed25519 种子必须为 32 字节");
        }
        byte[] out = new byte[PKCS8_PREFIX.length + SEED_LENGTH];
        System.arraycopy(PKCS8_PREFIX, 0, out, 0, PKCS8_PREFIX.length);
        System.arraycopy(seed, 0, out, PKCS8_PREFIX.length, SEED_LENGTH);
        return out;
    }

    /**
     * 由 PKCS#8 私钥 DER 派生 X.509 公钥 DER（经种子钳制与基点标量乘）。
     *
     * @param pkcs8 PKCS#8 DER，须以 Ed25519 前缀开头
     * @return X.509 DER（44 字节）
     * @throws IllegalArgumentException 编码为空或非 Ed25519 PKCS#8 时
     */
    static byte[] x509FromPkcs8(byte[] pkcs8) {
        byte[] seed = seedFromPkcs8(pkcs8);
        byte[] raw = rawPublicKey(seed);
        byte[] out = new byte[X509_PREFIX.length + PUBLIC_KEY_LENGTH];
        System.arraycopy(X509_PREFIX, 0, out, 0, X509_PREFIX.length);
        System.arraycopy(raw, 0, out, X509_PREFIX.length, PUBLIC_KEY_LENGTH);
        return out;
    }

    /**
     * 由 32 字节种子计算原始公钥（Ed25519 点编码）。
     *
     * @param seed 32 字节种子
     * @return 原始公钥 32 字节
     */
    static byte[] rawPublicKey(byte[] seed) {
        BigInteger scalar = clampedScalar(seed);
        BigInteger[] point = scalarMult(BASE_X, BASE_Y, scalar);
        return encodePoint(point[0], point[1]);
    }

    /**
     * 从 PKCS#8 DER 中取出种子（末尾 32 字节）。
     *
     * @param pkcs8 PKCS#8 DER
     * @return 种子 32 字节
     * @throws IllegalArgumentException 编码非法时
     */
    static byte[] seedFromPkcs8(byte[] pkcs8) {
        if (pkcs8 == null || pkcs8.length != PKCS8_PREFIX.length + SEED_LENGTH
                || !startsWith(pkcs8, PKCS8_PREFIX)) {
            throw new IllegalArgumentException("非 Ed25519 PKCS#8 私钥编码");
        }
        return Arrays.copyOfRange(pkcs8, PKCS8_PREFIX.length, pkcs8.length);
    }

    /**
     * 从 X.509 DER 中取出原始公钥（末尾 32 字节）。
     *
     * @param x509 X.509 DER
     * @return 原始公钥 32 字节
     * @throws IllegalArgumentException 编码非法时
     */
    static byte[] rawFromX509(byte[] x509) {
        if (x509 == null || x509.length != X509_PREFIX.length + PUBLIC_KEY_LENGTH
                || !startsWith(x509, X509_PREFIX)) {
            throw new IllegalArgumentException("非 Ed25519 X.509 公钥编码");
        }
        return Arrays.copyOfRange(x509, X509_PREFIX.length, x509.length);
    }

    /**
     * SHA-512 种子钳制得到标量 a（RFC 8032 §5.1.5）：h[0] 清最低 3 位与最高位、
     * h[31] 清最高位并置次高位，避免小子群与全零标量。
     *
     * @param seed 32 字节种子
     * @return 钳制后的标量（小端解释为整数后直接使用）
     */
    private static BigInteger clampedScalar(byte[] seed) {
        byte[] hash = sha512(seed);
        hash[0] &= (byte) 248;
        hash[31] &= (byte) 63;
        hash[31] |= (byte) 64;
        return littleEndian(hash, 32);
    }

    /**
     * 标量乘（双倍-加，仿射坐标）。Ed25519 点加公式在仿射坐标下无分母为零问题，
     * 运算量足够小（带参派生为一次性计算），不做常数时间承诺。
     *
     * @param x 基点 x
     * @param y 基点 y
     * @param scalar 标量
     * @return {@code [x, y]}
     */
    private static BigInteger[] scalarMult(BigInteger x, BigInteger y, BigInteger scalar) {
        BigInteger rx = BigInteger.ZERO;
        BigInteger ry = BigInteger.ONE;
        BigInteger qx = x;
        BigInteger qy = y;
        for (int i = 0; i < scalar.bitLength(); i++) {
            if (scalar.testBit(i)) {
                BigInteger[] sum = add(rx, ry, qx, qy);
                rx = sum[0];
                ry = sum[1];
            }
            BigInteger[] doubled = add(qx, qy, qx, qy);
            qx = doubled[0];
            qy = doubled[1];
        }
        return new BigInteger[]{rx, ry};
    }

    /**
     * Edwards 曲线点加（仿射坐标，a = -1）：x3 = (x1y2 + x2y1) / (1 + d·x1x2y1y2)，
     * y3 = (y1y2 + x1x2) / (1 - d·x1x2y1y2)（因 a = -1，y 分子为 y1y2 - a·x1x2 = y1y2 + x1x2）。
     *
     * @param x1 第一点 x
     * @param y1 第一点 y
     * @param x2 第二点 x
     * @param y2 第二点 y
     * @return {@code [x3, y3]}
     */
    private static BigInteger[] add(BigInteger x1, BigInteger y1, BigInteger x2, BigInteger y2) {
        BigInteger t = D.multiply(x1).multiply(x2).multiply(y1).multiply(y2).mod(P);
        BigInteger x3 = x1.multiply(y2).add(x2.multiply(y1)).mod(P)
                .multiply(BigInteger.ONE.add(t).modInverse(P)).mod(P);
        BigInteger y3 = y1.multiply(y2).add(x1.multiply(x2)).mod(P)
                .multiply(BigInteger.ONE.subtract(t).mod(P).modInverse(P)).mod(P);
        return new BigInteger[]{x3, y3};
    }

    /**
     * 由 y 恢复基点 x（曲线方程 -x² + y² = 1 + d·x²y² → x² = (y²-1) / (d·y²+1)），
     * 再开方（p ≡ 5 mod 8 时用 (p+3)/8 次幂修正），最后固定取偶数根
     * （RFC 8032 第 5.1 节基点编码的最高位为 0，即 x 的 bit0 = 0）。
     *
     * @param y y 坐标
     * @return 偶数根 x 坐标
     */
    private static BigInteger recoverBaseX(BigInteger y) {
        BigInteger y2 = y.multiply(y).mod(P);
        BigInteger xx = y2.subtract(BigInteger.ONE).mod(P)
                .multiply(D.multiply(y2).add(BigInteger.ONE).mod(P).modInverse(P)).mod(P);
        BigInteger x = xx.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P);
        if (!x.multiply(x).subtract(xx).mod(P).equals(BigInteger.ZERO)) {
            BigInteger sqrtM1 = BigInteger.valueOf(2)
                    .modPow(P.subtract(BigInteger.ONE).shiftRight(2), P);
            x = x.multiply(sqrtM1).mod(P);
        }
        if (x.testBit(0)) {
            x = P.subtract(x);
        }
        return x;
    }

    /**
     * 点编码：小端序 y 坐标，最高位（第 255 位）写 x 的奇偶（bit0）。
     *
     * @param x x 坐标
     * @param y y 坐标
     * @return 32 字节编码
     */
    private static byte[] encodePoint(BigInteger x, BigInteger y) {
        byte[] out = new byte[32];
        byte[] yBytes = y.toByteArray();
        // BigInteger 为大端补码：取末尾 32 字节并翻转为小端
        int copy = Math.min(yBytes.length, 32);
        for (int i = 0; i < copy; i++) {
            out[i] = yBytes[yBytes.length - 1 - i];
        }
        if (x.testBit(0)) {
            out[31] |= (byte) 0x80;
        }
        return out;
    }

    private static BigInteger littleEndian(byte[] bytes, int length) {
        byte[] bigEndian = new byte[length];
        for (int i = 0; i < length; i++) {
            bigEndian[i] = bytes[length - 1 - i];
        }
        return new BigInteger(1, bigEndian);
    }

    private static byte[] sha512(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-512").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-512 不可用", e);
        }
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        if (data.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static byte[] hex(String text) {
        byte[] out = new byte[text.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(text.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
