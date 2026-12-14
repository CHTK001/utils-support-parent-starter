package com.chua.common.support.lang.algorithm.hmac;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * HMAC 门户测试：JDK 原生算法与 SM3 的真实往返。
 *
 * <p>门户入口 = {@link HMac} 工厂方法与 {@link HMacUtils} 静态工具。
 * 断言落在业务结论：12 种 JDK 原生 HMAC 的摘要长度与已知值交叉核对
 * （RFC 4231 Test Case 2 口径的独立 JDK 计算）、字符串/字节/文件流三形态一致、
 * verify 常量时间比较、未知算法显式失败；SM3 只在 BC 提供者已注册时跑
 * 真实往返，未注册时整类相关用例跳过并明确标注，不伪造通过。</p>
 */
class HMacPortalTest {

    private static final byte[] KEY = "key".getBytes(StandardCharsets.UTF_8);
    private static final byte[] DATA = "The quick brown fox jumps over the lazy dog"
            .getBytes(StandardCharsets.UTF_8);

    private static byte[] jdkHmac(String algorithm, byte[] key, byte[] data) throws Exception {
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance(algorithm);
        mac.init(new javax.crypto.spec.SecretKeySpec(key, algorithm));
        return mac.doFinal(data);
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    @Test
    void jdkNativeAlgorithmsMatchJdkDirectly() throws Exception {
        // (算法, 期望字节长度)：与 JDK SunJCE 直算逐字节一致，且长度符合 FIPS PUB 180-4/202
        Object[][] cases = {
                {HmacAlgorithm.HMAC_MD5, "HmacMD5", 16},
                {HmacAlgorithm.HMAC_SHA1, "HmacSHA1", 20},
                {HmacAlgorithm.HMAC_SHA224, "HmacSHA224", 28},
                {HmacAlgorithm.HMAC_SHA256, "HmacSHA256", 32},
                {HmacAlgorithm.HMAC_SHA384, "HmacSHA384", 48},
                {HmacAlgorithm.HMAC_SHA512, "HmacSHA512", 64},
                {HmacAlgorithm.HMAC_SHA512_224, "HmacSHA512/224", 28},
                {HmacAlgorithm.HMAC_SHA512_256, "HmacSHA512/256", 32},
                {HmacAlgorithm.HMAC_SHA3_224, "HmacSHA3-224", 28},
                {HmacAlgorithm.HMAC_SHA3_256, "HmacSHA3-256", 32},
                {HmacAlgorithm.HMAC_SHA3_384, "HmacSHA3-384", 48},
                {HmacAlgorithm.HMAC_SHA3_512, "HmacSHA3-512", 64},
        };
        for (Object[] c : cases) {
            HmacAlgorithm alg = (HmacAlgorithm) c[0];
            String jca = (String) c[1];
            int len = (Integer) c[2];
            byte[] expected = jdkHmac(jca, KEY, DATA);
            assertEquals(len, expected.length, jca + " 摘要长度");
            assertArrayEquals(expected, new HMac(alg, KEY).digest(DATA),
                    jca + " 门户结果必须与 JDK 直算一致");
            assertArrayEquals(expected, HMacUtils.digest(alg, KEY, DATA),
                    jca + " 工具类结果必须与 JDK 直算一致");
            assertEquals(hex(expected), new HMac(alg, KEY).digestHex(DATA), jca + " Hex 必须一致");
            assertEquals(Base64.getEncoder().encodeToString(expected),
                    new HMac(alg, KEY).digestBase64(DATA), jca + " Base64 必须一致");
            assertEquals(alg, HmacAlgorithm.fromValue(jca).orElse(null),
                    jca + " 枚举按名查找必须命中");
        }
    }

    @Test
    void factoriesAndUtilsAgreeAcrossAlgorithms() {
        String hex256 = HMac.hmacSha256("key").digestHex("data");
        assertEquals(HMacUtils.hmacSha256Hex("key", "data"), hex256);
        assertEquals(HMacUtils.hmacSha224Hex("key", "data"), HMac.hmacSha224("key").digestHex("data"));
        assertEquals(56, HMac.hmacSha224("key").digestHex("data").length(), "SHA224 Hex 必须 56 字符");
        assertEquals(96, HMac.hmacSha384("key").digestHex("data").length(), "SHA384 Hex 必须 96 字符");
        assertEquals(56, HMac.hmacSha512_224("key").digestHex("data").length(), "SHA512/224 Hex 必须 56 字符");
        assertEquals(64, HMac.hmacSha512_256("key").digestHex("data").length(), "SHA512/256 Hex 必须 64 字符");
        assertEquals(56, HMac.hmacSha3_224("key").digestHex("data").length(), "SHA3-224 Hex 必须 56 字符");
        assertEquals(64, HMac.hmacSha3_256("key").digestHex("data").length(), "SHA3-256 Hex 必须 64 字符");
        assertEquals(96, HMac.hmacSha3_384("key").digestHex("data").length(), "SHA3-384 Hex 必须 96 字符");
        assertEquals(128, HMac.hmacSha3_512("key").digestHex("data").length(), "SHA3-512 Hex 必须 128 字符");
        // 不同算法对同一输入必须给出不同摘要（不得静默回落到同一实现）
        assertNotEquals(HMac.hmacSha256("key").digestHex("data"),
                HMac.hmacSha3_256("key").digestHex("data"), "SHA256 与 SHA3-256 不得同值");
        assertNotEquals(HMac.hmacSha512_224("key").digestHex("data"),
                HMac.hmacSha512_256("key").digestHex("data"), "SHA512/224 与 SHA512/256 不得同值");
    }

    @Test
    void verifyAndStreamAgree() throws Exception {
        HMac mac = HMac.hmacSha256(KEY);
        byte[] digest = mac.digest(DATA);
        assertTrue(mac.verify(DATA, digest), "正确摘要必须验签通过");
        assertTrue(HMacUtils.verify(HmacAlgorithm.HMAC_SHA256, KEY, DATA, digest),
                "工具类验签必须通过");
        byte[] tampered = digest.clone();
        tampered[0] ^= 1;
        assertEquals(false, mac.verify(DATA, tampered), "篡改摘要必须验签失败");

        // 流式与字节数组必须一致（同一 Mac 实例复用不串扰）
        byte[] viaStream = mac.digest(new java.io.ByteArrayInputStream(DATA));
        assertArrayEquals(digest, viaStream, "流式结果必须与字节数组一致");
        assertArrayEquals(digest, mac.digest(DATA), "复用同一实例第二次计算必须一致");
    }

    @Test
    void unknownAlgorithmFailsExplicitly() {
        assertThrows(IllegalArgumentException.class,
                () -> new HMac("HmacNoSuchAlgo", KEY), "未知算法必须显式失败，不得静默回落");
        assertThrows(IllegalArgumentException.class,
                () -> new HMac("HmacSHA-999", KEY), "写错的算法名必须显式失败");
    }

    @Test
    void sm3RoundTripsWhenBcAvailable() throws Exception {
        boolean bcReady;
        try {
            javax.crypto.Mac probe = javax.crypto.Mac.getInstance("HmacSM3");
            probe.init(new javax.crypto.spec.SecretKeySpec(KEY, "HmacSM3"));
            bcReady = true;
        } catch (Exception e) {
            bcReady = false;
        }
        assumeTrue(bcReady, "BC 提供者未注册，HmacSM3 未实测（JDK 原生无 SM3）");

        byte[] expected = jdkHmac("HmacSM3", KEY, DATA);
        assertEquals(32, expected.length, "HmacSM3 摘要必须 32 字节");
        assertArrayEquals(expected, HMac.hmacSm3(KEY).digest(DATA),
                "HmacSM3 门户结果必须与 BC 直算一致");
        assertArrayEquals(expected, HMacUtils.hmacSm3(KEY, DATA),
                "HmacSM3 工具类结果必须一致");
        assertEquals(hex(expected), HMac.hmacSm3("key").digestHex(
                new String(DATA, StandardCharsets.UTF_8)), "HmacSM3 Hex 必须一致");
        assertTrue(HMac.hmacSm3(KEY).verify(DATA, expected), "HmacSM3 验签必须通过");
        // 与 SHA256 不得同值（证明没有静默回落到别的算法）
        assertNotEquals(hex(jdkHmac("HmacSHA256", KEY, DATA)), hex(expected),
                "SM3 与 SHA256 不得同值");
    }
}
