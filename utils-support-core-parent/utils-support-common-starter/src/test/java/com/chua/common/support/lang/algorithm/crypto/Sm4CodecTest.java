package com.chua.common.support.lang.algorithm.crypto;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * SM4 门户测试：{@link Codec#build(String, String)} 的 {@code sm4} 协议真实往返。
 *
 * <p>实现链 = {@code Sm4Codec}（本模块）→ {@code Sm4SymmetricCipher.create("bc")} →
 * {@code BcSm4SymmetricCipher}（utils-support-jdk15on-starter，BouncyCastle SM4/ECB/PKCS7Padding）。
 * BC 提供者不在类路径时 {@code Sm4SymmetricCipher.create} 返回 null，
 * {@code Sm4Codec} 显式抛 {@code IllegalStateException}——本类用
 * {@code assumeTrue} 只在 BC 可用时跑往返，在无 BC 的环境整类跳过并明确标注，
 * 不伪造通过。</p>
 */
class Sm4CodecTest {

    private static boolean sm4Available() {
        try {
            return Codec.build("sm4", "probe-key").encodeHex("probe") != null;
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Test
    void sm4RoundTripsAndAliasIsSameImplementation() {
        assumeTrue(sm4Available(), "BC 提供者不可用（缺 utils-support-jdk15on-starter + bcprov），SM4 未实测");
        Codec sm4 = Codec.build("sm4", "sm4-secret-key");
        Codec alias = Codec.build("sm4-ecb", "sm4-secret-key");

        String plain = "国密SM4数据 12345";
        String cipher = sm4.encodeHex(plain);
        assertEquals(plain, sm4.decodeHex(cipher), "SM4 必须严格往返");
        assertEquals(cipher, alias.encodeHex(plain), "sm4 与 sm4-ecb 必须同实现（ECB 确定性）");
        assertEquals(plain, alias.decodeHex(cipher));

        assertNull(sm4.encodeHex(null));
        assertNull(sm4.decodeHex(null));
    }

    @Test
    void sm4WrongKeyFailsAndBlankKeyRejected() {
        assumeTrue(sm4Available(), "BC 提供者不可用，SM4 未实测");
        Codec sm4 = Codec.build("sm4", "right-key");
        String cipher = sm4.encodeHex("数据");

        Codec wrong = Codec.build("sm4", "wrong-key");
        assertThrows(RuntimeException.class, () -> wrong.decodeHex(cipher),
                "错密钥解密必须显式失败，不能静默产出乱码当明文");

        Codec blank = Codec.build("sm4", "");
        assertThrows(IllegalArgumentException.class, () -> blank.encodeHex("数据"),
                "空密钥必须在编码时拒绝");
    }

    @Test
    void sm4CipherTextIsNotPlaintextHex() {
        assumeTrue(sm4Available(), "BC 提供者不可用，SM4 未实测");
        Codec sm4 = Codec.build("sm4", "key-v1");
        String plain = "hello";
        String cipher = sm4.encodeHex(plain);
        assertNotEquals(Hex.encodeHexString(plain.getBytes(java.nio.charset.StandardCharsets.UTF_8)), cipher,
                "真实加密：密文不得等于 hex(明文)");
        assertEquals(plain, sm4.decodeHex(cipher));
    }
}
