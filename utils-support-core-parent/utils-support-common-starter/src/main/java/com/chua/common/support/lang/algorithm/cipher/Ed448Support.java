package com.chua.common.support.lang.algorithm.cipher;

import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/**
 * Ed448 曲线运算的共享实现 —— 种子钳制、基点标量乘与点编码（RFC 8032 第 5.2 节）。
 *
 * <p>Ed448 与 Ed25519 同构、参数不同：字段素数 p = 2^448 - 2^224 - 1，
 * 曲线系数 d = -39081 mod p（RFC 8032 Table 2，整数取模，非分数），曲线形式为
 * a = 1（`x² + y² = 1 + d·x²y²`，与 Ed25519 的 a = -1 不同），
 * 种子 57 字节经 SHAKE256 输出 114 字节后钳制
 * 得到标量 a，计算 {@code A = a·B} 编码为 57 字节公钥（小端序 y + 最高位为 x 的奇偶）。
 * DER 容器（PKCS#8 / X.509）是固定前缀拼原始字节，解析时取末尾 57 字节。</p>
 *
 * <p>基点坐标取 RFC 8032 第 5.2.5 节给定常数（而非由 y 恢复 x），避免选根错误：
 * Bx 为偶数根，By 为其 y 坐标。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
final class Ed448Support {

    /** 字段素数 p = 2^448 - 2^224 - 1。 */
    private static final BigInteger P = BigInteger.ONE.shiftLeft(448)
            .subtract(BigInteger.ONE.shiftLeft(224)).subtract(BigInteger.ONE);

    /** 曲线系数 d = -39081 mod p（RFC 8032 Table 2：d 为整数 -39081 取模）。 */
    private static final BigInteger D = P.subtract(BigInteger.valueOf(39081));

    /** 基点 x 坐标（RFC 8032 Table 2 的 X(P)；与 BC 的 Ed448.B_x 按 28 位分段拼接交叉核对一致）。 */
    private static final BigInteger BASE_X = new BigInteger(
            "224580040295924300187604334099896036246789641632564134246125461686950415467406032909029192869357953282578032075146446173674602635247710");

    /** 基点 y 坐标（RFC 8032 Table 2 的 Y(P)；与 BC 的 Ed448.B_y 按 28 位分段拼接交叉核对一致）。 */
    private static final BigInteger BASE_Y = new BigInteger(
            "298819210078481492676017930443930673437544040154080242095928241372331506189835876003536878655418784733982303233503462500531545062832660");

    /** 种子长度（字节）。 */
    static final int SEED_LENGTH = 57;

    /** 原始公钥长度（字节）。 */
    static final int PUBLIC_KEY_LENGTH = 57;

    /** PKCS#8 Ed448 私钥 DER 前缀（73 字节容器中，种子位于末尾 57 字节；内层 OCTET STRING 嵌套）。 */
    static final byte[] PKCS8_PREFIX = hex(
            "3047020100300506032b6571043b0439");

    /** X.509 Ed448 公钥 DER 前缀（69 字节容器中，原始公钥位于末尾 57 字节）。 */
    static final byte[] X509_PREFIX = hex(
            "3043300506032b6571033a00");

    private Ed448Support() {
    }

    /**
     * 由 y 恢复基点 x（曲线方程 x² + y² = 1 + d·x²y² → x² = (1-y²) / (1-d·y²)，a = 1），
     * 再开方并取偶数根（RFC 8032 第 5.2.5 节基点编码的最高位为 0，即 x 的 bit0 = 0）。
     *
     * @param y y 坐标
     * @return 偶数根 x 坐标
     */
    private static BigInteger recoverBaseX(BigInteger y) {
        BigInteger y2 = y.multiply(y).mod(P);
        BigInteger xx = BigInteger.ONE.subtract(y2).mod(P)
                .multiply(BigInteger.ONE.subtract(D.multiply(y2)).mod(P).modInverse(P)).mod(P);
        BigInteger x = tonelli(xx, P);
        if (x == null) {
            throw new IllegalStateException("Ed448 基点 y 不在曲线上（x 无平方根）");
        }
        if (x.testBit(0)) {
            x = P.subtract(x);
        }
        return x;
    }

    /**
     * Tonelli-Shanks 平方根（p ≡ 1 mod 4 的一般情形，Ed448 素数即此形）。
     *
     * @param n 被开方数
     * @param p 素数模
     * @return 平方根，无解返回 null
     */
    private static BigInteger tonelli(BigInteger n, BigInteger p) {
        BigInteger nMod = n.mod(p);
        if (nMod.equals(BigInteger.ZERO)) {
            return BigInteger.ZERO;
        }
        BigInteger pm1 = p.subtract(BigInteger.ONE);
        if (!nMod.modPow(pm1.shiftRight(1), p).equals(BigInteger.ONE)) {
            return null;
        }
        BigInteger q = pm1;
        int s = 0;
        while (!q.testBit(0)) {
            q = q.shiftRight(1);
            s++;
        }
        if (s == 1) {
            return nMod.modPow(p.add(BigInteger.ONE).shiftRight(2), p);
        }
        BigInteger z = BigInteger.valueOf(2);
        while (nMod.modPow(pm1.shiftRight(1), p).equals(BigInteger.ONE)) {
            z = z.add(BigInteger.ONE);
        }
        BigInteger c = z.modPow(q, p);
        BigInteger x = nMod.modPow(q.add(BigInteger.ONE).shiftRight(1), p);
        BigInteger t = nMod.modPow(q, p);
        int m = s;
        while (!t.equals(BigInteger.ONE)) {
            BigInteger t2 = t.multiply(t).mod(p);
            int i = 1;
            while (!t2.equals(BigInteger.ONE) && i < m) {
                t2 = t2.multiply(t2).mod(p);
                i++;
            }
            BigInteger b = c;
            for (int j = 0; j < m - i - 1; j++) {
                b = b.multiply(b).mod(p);
            }
            x = x.multiply(b).mod(p);
            c = b.multiply(b).mod(p);
            t = t.multiply(c).mod(p);
            m = i;
        }
        return x;
    }

    /**
     * 由 57 字节种子派生 PKCS#8 私钥 DER。
     *
     * @param seed 57 字节种子
     * @return PKCS#8 DER（73 字节）
     * @throws IllegalArgumentException 种子为空或非 57 字节时
     */
    static byte[] pkcs8FromSeed(byte[] seed) {
        if (seed == null || seed.length != SEED_LENGTH) {
            throw new IllegalArgumentException("Ed448 种子必须为 57 字节");
        }
        byte[] out = new byte[PKCS8_PREFIX.length + SEED_LENGTH];
        System.arraycopy(PKCS8_PREFIX, 0, out, 0, PKCS8_PREFIX.length);
        System.arraycopy(seed, 0, out, PKCS8_PREFIX.length, SEED_LENGTH);
        return out;
    }

    /**
     * 由 PKCS#8 私钥 DER 派生 X.509 公钥 DER（经种子钳制与基点标量乘）。
     *
     * @param pkcs8 PKCS#8 DER，须以 Ed448 前缀开头
     * @return X.509 DER（69 字节）
     * @throws IllegalArgumentException 编码为空或非 Ed448 PKCS#8 时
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
     * 由 57 字节种子计算原始公钥（Ed448 点编码）。
     *
     * @param seed 57 字节种子
     * @return 原始公钥 57 字节
     */
    static byte[] rawPublicKey(byte[] seed) {
        BigInteger scalar = clampedScalar(seed);
        BigInteger[] point = scalarMult(BASE_X, BASE_Y, scalar);
        return encodePoint(point[0], point[1]);
    }

    /**
     * 从 PKCS#8 DER 中取出种子（末尾 57 字节）。
     *
     * @param pkcs8 PKCS#8 DER
     * @return 种子 57 字节
     * @throws IllegalArgumentException 编码非法时
     */
    static byte[] seedFromPkcs8(byte[] pkcs8) {
        if (pkcs8 == null || pkcs8.length != PKCS8_PREFIX.length + SEED_LENGTH
                || !startsWith(pkcs8, PKCS8_PREFIX)) {
            throw new IllegalArgumentException("非 Ed448 PKCS#8 私钥编码");
        }
        return Arrays.copyOfRange(pkcs8, PKCS8_PREFIX.length, pkcs8.length);
    }

    /**
     * 从 X.509 DER 中取出原始公钥（末尾 57 字节）。
     *
     * @param x509 X.509 DER
     * @return 原始公钥 57 字节
     * @throws IllegalArgumentException 编码非法时
     */
    static byte[] rawFromX509(byte[] x509) {
        if (x509 == null || x509.length != X509_PREFIX.length + PUBLIC_KEY_LENGTH
                || !startsWith(x509, X509_PREFIX)) {
            throw new IllegalArgumentException("非 Ed448 X.509 公钥编码");
        }
        return Arrays.copyOfRange(x509, X509_PREFIX.length, x509.length);
    }

    /**
     * SHAKE256 种子扩展与钳制得到标量 a（RFC 8032 第 5.2.5 节）：
     * 先对 57 字节种子做 SHAKE256 输出 114 字节 h，
     * 再对 h 的前 57 字节钳制：h[0] 清最低 2 位、h[56] 全部清零、h[55] 置最高位，
     * 避免小子群与全零标量。
     *
     * @param seed 57 字节种子
     * @return 钳制后的标量（小端解释为整数）
     */
    private static BigInteger clampedScalar(byte[] seed) {
        byte[] hash = shake256(seed, 114);
        hash[0] &= (byte) 252;
        hash[56] = 0;
        hash[55] |= (byte) 0x80;
        return littleEndian(hash, SEED_LENGTH);
    }

    /**
     * SHAKE256 可扩展输出（RFC 8032 Ed448 钳制需要 114 字节）。
     *
     * <p>JDK 的 {@code MessageDigest("SHAKE256")} 只有固定 64 字节输出且没有长度
     * 设置 API（实测 {@code md.setParameter} 不存在），够不到 114 字节。
     * 故经反射调 BouncyCastle 的 {@code SHAKEDigest(256).doFinal(out,0,len)}
     * 取任意长度扩展输出；BC 不在类路径时显式抛 {@code IllegalStateException}，
     * 不静默截断成 64 字节假装钳制正确。</p>
     *
     * @param data         输入字节
     * @param outputLength 输出字节数
     * @return 扩展输出
     */
    private static byte[] shake256(byte[] data, int outputLength) {
        return reflectiveShake256(data, outputLength);
    }

    private static byte[] reflectiveShake256(byte[] data, int outputLength) {
        try {
            Class<?> shakeClass = Class.forName("org.bouncycastle.crypto.digests.SHAKEDigest");
            java.lang.reflect.Constructor<?> ctor = shakeClass.getConstructor(int.class);
            Object digest = ctor.newInstance(256);
            shakeClass.getMethod("update", byte[].class, int.class, int.class)
                    .invoke(digest, data, 0, data.length);
            byte[] out = new byte[outputLength];
            shakeClass.getMethod("doFinal", byte[].class, int.class, int.class)
                    .invoke(digest, out, 0, outputLength);
            return out;
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(
                    "Ed448 钳制需要 BouncyCastle 的 SHAKEDigest（JDK SHAKE256 固定 64 字节不够 114 字节），"
                            + "请引入 utils-support-jdk15on-starter 或 bcprov 依赖", e);
        } catch (Exception e) {
            throw new IllegalStateException("SHAKE256 扩展输出失败", e);
        }
    }

    /**
     * 标量乘（双倍-加，仿射坐标，与 Ed25519 同构）。
     *
     * @param x      基点 x
     * @param y      基点 y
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
     * Edwards 曲线点加（仿射坐标，a = 1 即 Edwards448）：
     * x3 = (x1y2 + x2y1) / (1 + d·x1x2y1y2)，
     * y3 = (y1y2 - x1x2) / (1 - d·x1x2y1y2)（因 a = 1，y 分子为 y1y2 - a·x1x2）。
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
                .multiply(BigInteger.ONE.add(t).mod(P).modInverse(P)).mod(P);
        BigInteger y3 = y1.multiply(y2).subtract(x1.multiply(x2)).mod(P)
                .multiply(BigInteger.ONE.subtract(t).mod(P).modInverse(P)).mod(P);
        return new BigInteger[]{x3, y3};
    }

    /**
     * 点编码：小端序 y 坐标，最高位（第 455 位）写 x 的奇偶（bit0）。
     *
     * @param x x 坐标
     * @param y y 坐标
     * @return 57 字节编码
     */
    private static byte[] encodePoint(BigInteger x, BigInteger y) {
        byte[] out = new byte[PUBLIC_KEY_LENGTH];
        byte[] yBytes = y.toByteArray();
        int copy = Math.min(yBytes.length, PUBLIC_KEY_LENGTH);
        for (int i = 0; i < copy; i++) {
            out[i] = yBytes[yBytes.length - 1 - i];
        }
        if (x.testBit(0)) {
            out[PUBLIC_KEY_LENGTH - 1] |= (byte) 0x80;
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
