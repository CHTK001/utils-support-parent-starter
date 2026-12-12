package com.chua.common.support.lang.algorithm.crypto;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Codec} 门户异常分支测试：与 {@code CodecTest}（往返成功面）分工，
 * 本类只断言拒绝面——缺前缀、截断、错密钥、AAD 篡改、空密钥、非法格式。
 *
 * <p>断言口径：一律落在「抛了什么异常 + 消息」上，不接受静默返回明文/空值。
 * {@code AesGcmCodec} 无前缀密文走历史 CBC，只读不写；{@code KeyLogCodec}
 * 缺 {@code k2:} 前缀直接拒绝，两者口径不同但都显式失败。</p>
 */
class CodecNegativeTest {

    // ---------- aes-gcm ----------

    @Test
    void aesGcmWithoutPrefixFallsToLegacyCbcAndFails() {
        Codec gcm = Codec.build("aes-gcm", "k1");
        String frame = gcm.encodeHex("data-123");
        // 去掉 g1: 前缀后被当作历史 CBC 密文：长度不是 16 的倍数或填充非法，必须抛错而不是返回明文
        assertThrows(IllegalStateException.class, () -> gcm.decodeHex(frame.substring(3)),
                "无前缀的 GCM 密文不得被当作明文返回");
    }

    @Test
    void aesGcmTruncatedBadHexAndWrongKeyFail() {
        Codec gcm = Codec.build("aes-gcm", "k1");
        String frame = gcm.encodeHex("data-123");

        assertThrows(IllegalStateException.class, () -> gcm.decodeHex("g1:abcd"),
                "过短的 GCM 密文必须抛错");
        assertThrows(IllegalStateException.class, () -> gcm.decodeHex("g1:zz"),
                "非法十六进制必须抛错");
        assertThrows(IllegalStateException.class,
                () -> Codec.build("aes-gcm", "another-key").decodeHex(frame),
                "错密钥必须 tag 不匹配抛错");
    }

    @Test
    void aesGcmNullOrEmptyKeyRejectedAtEncode() {
        assertThrows(IllegalStateException.class, () -> Codec.build("aes-gcm", null).encodeHex("x"),
                "空密钥编码必须显式拒绝");
        assertThrows(IllegalStateException.class, () -> Codec.build("aes-gcm", "").encodeHex("x"),
                "变换：空串密钥与 null 同口径拒绝");
    }

    // ---------- keylog ----------

    @Test
    void keylogMalformedFramesRejected() {
        String[] pair = KeyLogCodec.generateKeyPair();
        Codec client = Codec.build("keylog", "client:" + pair[0]);
        Codec both = Codec.build("keylog", "pair:" + pair[0] + ":" + pair[1]);
        String frame = client.encodeHex("resp-test");

        assertThrows(IllegalArgumentException.class, () -> both.decodeHex(frame.substring(3)),
                "缺 k2: 前缀必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> both.decodeHex("k2:0011"),
                "过短帧必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> Codec.build("keylog", "bogus:x"),
                "未知角色必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> Codec.build("keylog", "client:"),
                "缺公钥段必须拒绝");
    }

    @Test
    void keylogTamperedFrameFailsAuthentication() {
        String[] pair = KeyLogCodec.generateKeyPair();
        Codec client = Codec.build("keylog", "client:" + pair[0]);
        Codec server = Codec.build("keylog", "server:" + pair[1]);
        String frame = client.encodeHex("integrity");

        StringBuilder tampered = new StringBuilder(frame);
        int i = frame.length() - 3;
        tampered.setCharAt(i, tampered.charAt(i) == 'a' ? 'b' : 'a');
        assertThrows(SecurityException.class, () -> server.decodeHex(tampered.toString()),
                "AAD/标签被篡改必须认证失败");
    }

    @Test
    void keylogExtractEphemeralPublicKeyContract() {
        String[] pair = KeyLogCodec.generateKeyPair();
        Codec client = Codec.build("keylog", "client:" + pair[0]);
        String frame = client.encodeHex("resp-test");

        String ephemeral = KeyLogCodec.extractEphemeralPublicKey(frame);
        assertNotNull(ephemeral, "合法帧必须能提取临时公钥（回包复用）");
        assertFalse(ephemeral.isBlank());
        // 兼容纯 hex 载荷（无 k2: 前缀）
        assertEquals(ephemeral, KeyLogCodec.extractEphemeralPublicKey(frame.substring(3)));

        assertNull(KeyLogCodec.extractEphemeralPublicKey("garbage"), "非法帧返回 null 而不是抛错");
        assertNull(KeyLogCodec.extractEphemeralPublicKey("  "), "空白返回 null");
        assertNull(KeyLogCodec.extractEphemeralPublicKey(null), "null 返回 null");
        assertTrue(KeyLogCodec.extractEphemeralPublicKey(frame).length() > 0);
    }
}
