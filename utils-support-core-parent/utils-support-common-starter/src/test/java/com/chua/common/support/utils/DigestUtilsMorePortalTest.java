package com.chua.common.support.utils;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link DigestUtils} 新增摘要门户测试：SHA3 四种、SHA-512/224、SHA-512/256、SHAKE128/256。
 *
 * <p>断言落在业务结论：与 JDK 直算逐字节一致、输出长度符合 FIPS 口径、
 * SHAKE 按指定长度输出且同输入两次一致、不同算法不给同值、非法参数显式失败。
 * SHAKE 任意长度输出走本仓原生 ShakeXof（FIPS 202），与 JDK 固定长度前缀一致。</p>
 */
class DigestUtilsMorePortalTest {

    private static final byte[] DATA = "hello-digest".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    @Test
    void sha3FamilyMatchesJdkDirectly() throws Exception {
        Object[][] cases = {
                {"SHA3-224", DigestUtils.sha3_224Bytes(DATA), 28},
                {"SHA3-256", DigestUtils.sha3_256Bytes(DATA), 32},
                {"SHA3-384", DigestUtils.sha3_384Bytes(DATA), 48},
                {"SHA3-512", DigestUtils.sha3_512Bytes(DATA), 64},
        };
        for (Object[] c : cases) {
            String algo = (String) c[0];
            byte[] viaPortal = (byte[]) c[1];
            int len = (Integer) c[2];
            assertArrayEquals(java.security.MessageDigest.getInstance(algo).digest(DATA), viaPortal,
                    algo + " 必须与 JDK 直算一致");
            assertEquals(len, viaPortal.length, algo + " 长度");
        }
        assertEquals(64, DigestUtils.sha3_256("hello-digest").length(), "SHA3-256 Hex 必须 64 字符");
        assertEquals(StringUtils.bytes2string(DigestUtils.sha3_256Bytes(DATA)),
                DigestUtils.sha3_256("hello-digest"), "字符串与字节入口必须一致");
    }

    @Test
    void sha512TruncationsMatchJdkDirectly() throws Exception {
        assertArrayEquals(java.security.MessageDigest.getInstance("SHA-512/224").digest(DATA),
                DigestUtils.sha512_224Bytes(DATA), "SHA-512/224 必须一致");
        assertEquals(28, DigestUtils.sha512_224Bytes(DATA).length);
        assertArrayEquals(java.security.MessageDigest.getInstance("SHA-512/256").digest(DATA),
                DigestUtils.sha512_256Bytes(DATA), "SHA-512/256 必须一致");
        assertEquals(32, DigestUtils.sha512_256Bytes(DATA).length);
        byte[] full = java.security.MessageDigest.getInstance("SHA-512").digest(DATA);
        assertNotEquals(Arrays.toString(Arrays.copyOf(full, 28)),
                Arrays.toString(DigestUtils.sha512_224Bytes(DATA)), "SHA-512/224 不得等于 SHA-512 前缀");
    }

    @Test
    void shakeOutputsRequestedLengthDeterministically() throws Exception {
        byte[] a = DigestUtils.shake128(DATA, 32);
        byte[] b = DigestUtils.shake128(DATA, 32);
        assertEquals(32, a.length, "SHAKE128 输出长度必须按参数");
        assertArrayEquals(a, b, "同输入同长度必须确定性一致");

        byte[] jdk128 = java.security.MessageDigest.getInstance("SHAKE128").digest(DATA);
        assertArrayEquals(jdk128, a, "SHAKE128 前缀必须与 JDK 固定长度输出一致（原生 XOF）");

        byte[] longer = DigestUtils.shake128(DATA, 64);
        assertEquals(64, longer.length, "SHAKE128 长输出长度");
        assertArrayEquals(a, Arrays.copyOf(longer, 32), "SHAKE 前缀必须一致（XOF 性质）");

        byte[] c = DigestUtils.shake256(DATA, 48);
        assertEquals(48, c.length, "SHAKE256 输出长度必须按参数");
        assertArrayEquals(Arrays.copyOf(c, 48), c, "SHAKE256 输出自洽");
        byte[] jdk256 = java.security.MessageDigest.getInstance("SHAKE256").digest(DATA);
        assertArrayEquals(Arrays.copyOf(jdk256, 48), c, "SHAKE256 前缀必须与 JDK 固定长度输出一致（原生 XOF）");

        assertThrows(IllegalArgumentException.class, () -> DigestUtils.shake128(DATA, 0),
                "零长度输出必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> DigestUtils.shake256(DATA, -1),
                "负长度输出必须拒绝");
    }

    @Test
    void distinctAlgorithmsDiffer() {
        byte[] sha256 = DigestUtils.sha256Bytes(DATA);
        byte[] sha3 = DigestUtils.sha3_256Bytes(DATA);
        assertNotEquals(Arrays.toString(sha256), Arrays.toString(sha3),
                "SHA-256 与 SHA3-256 不得同值");
        assertNotEquals(Arrays.toString(DigestUtils.shake128(DATA, 32)),
                Arrays.toString(DigestUtils.shake256(DATA, 32)), "SHAKE128 与 SHAKE256 不得同值");
    }
}
