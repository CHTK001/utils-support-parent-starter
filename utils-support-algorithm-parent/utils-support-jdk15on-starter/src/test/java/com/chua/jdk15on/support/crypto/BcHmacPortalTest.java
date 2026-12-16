package com.chua.jdk15on.support.crypto;

import com.chua.common.support.lang.algorithm.hmac.HMac;
import com.chua.common.support.lang.algorithm.hmac.HmacAlgorithm;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.Provider;
import java.security.Security;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * HMAC-SM3 门户测试（BC 提供者）：JDK 原生无 SM3，必须经 BC 注册后才可用。
 *
 * <p>门户入口 = {@link HMac#hmacSm3(byte[])} / {@link HmacAlgorithm#HMAC_SM3}。
 * 断言：注册 BC 后真实往返与 BC 直算逐字节一致、摘要 32 字节、
 * 与 SHA256 不得同值（不得静默回落）。</p>
 */
class BcHmacPortalTest {

    private static final byte[] KEY = "key".getBytes(StandardCharsets.UTF_8);
    private static final byte[] DATA = "The quick brown fox jumps over the lazy dog"
            .getBytes(StandardCharsets.UTF_8);

    static {
        if (Security.getProvider("BC") == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    @Test
    void hmacSm3RoundTripsWithBcProvider() throws Exception {
        Mac direct = Mac.getInstance("HmacSM3", "BC");
        direct.init(new SecretKeySpec(KEY, "HmacSM3"));
        byte[] expected = direct.doFinal(DATA);
        assertEquals(32, expected.length, "HmacSM3 摘要必须 32 字节");
        assertEquals("BC", direct.getProvider().getName(), "直算必须落到 BC 提供者");

        assertArrayEquals(expected, HMac.hmacSm3(KEY).digest(DATA),
                "HmacSM3 门户结果必须与 BC 直算一致");
        assertArrayEquals(expected, new HMac(HmacAlgorithm.HMAC_SM3, KEY).digest(DATA),
                "枚举入口必须一致");
        assertEquals(HmacAlgorithm.HMAC_SM3.getValue(), "HmacSM3");
        assertEquals(HmacAlgorithm.HMAC_SM3, HmacAlgorithm.fromValue("HmacSM3").orElse(null));

        Provider provider = Security.getProvider("BC");
        assertEquals("BC", provider.getName());
        assertArrayEquals(expected, HMac.hmacSm3("key").digest(DATA),
                "字符串密钥入口必须与字节密钥一致");
        assertNotEquals(hex(directSha256()), hex(expected), "SM3 与 SHA256 不得同值");
    }

    private static byte[] directSha256() throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(KEY, "HmacSHA256"));
        return mac.doFinal(DATA);
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }
}
