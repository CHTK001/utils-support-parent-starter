package com.chua.common.support.lang.algorithm.crypto;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Codec} 门户测试：覆盖全部已注册加解密协议的真实往返语义。
 *
 * <p>门户口径：调用方只通过 {@link Codec#build(String, String)} 与 {@link ServiceProvider}
 * 取实现，因此断言全部落在门户入口上，不单独为各实现类建测试。</p>
 *
 * <p>覆盖：hex（非加密，纯编码）、aes / aes-cbc（确定性 CBC）、aes-gcm（随机 IV + 认证）、
 * des（JDK 提供者）、keylog（临时 ECDH + HKDF + GCM，含指纹、重放与过期窗口），
 * 以及协议选择与错误分支。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class CodecTest {

    /**
     * hex 不是加密：编码结果可被任何实现还原，且与已知向量一致；空值原样返回。
     */
    @Test
    void hexCodecIsReversibleEncodingOnly() {
        Codec codec = Codec.build("hex", null);
        assertEquals("616263", codec.encodeHex("abc"));
        assertEquals("abc", codec.decodeHex("616263"));

        String chinese = "中文数据";
        assertEquals(chinese, codec.decodeHex(codec.encodeHex(chinese)),
                "hex 必须严格往返，包括多字节字符");

        assertNull(codec.encodeHex(null));
        assertNull(codec.decodeHex(null));
    }

    /**
     * AES-CBC 由密钥派生固定 IV，因此同密钥同明文必须得到相同密文（前端同口径），
     * 换密钥必须换密文；别名 {@code aes-cbc} 与 {@code aes} 同实现。
     */
    @Test
    void aesCbcIsDeterministicAndAliasIsSameImplementation() {
        Codec aes = Codec.build("aes", "secret-key");
        Codec alias = Codec.build("aes-cbc", "secret-key");

        String plain = "请求体明文 12345";
        String cipher = aes.encodeHex(plain);
        assertEquals(cipher, aes.encodeHex(plain), "同密钥同明文必须得到相同密文");
        assertEquals(cipher, alias.encodeHex(plain), "aes 与 aes-cbc 必须同实现");
        assertEquals(plain, aes.decodeHex(cipher));

        Codec other = Codec.build("aes", "another-key");
        assertNotEquals(cipher, other.encodeHex(plain), "换密钥必须换密文");
        assertEquals(plain, other.decodeHex(other.encodeHex(plain)));
    }

    /**
     * AES-GCM 每次随机 IV：密文带 {@code g1:} 前缀、两次加密不同、但都能还原；
     * 任何一位被篡改都必须失败而不是返回错误明文。
     */
    @Test
    void aesGcmUsesRandomIvAndDetectsTampering() {
        Codec gcm = Codec.build("aes-gcm", "gcm-key");

        String plain = "凭证数据";
        String first = gcm.encodeHex(plain);
        String second = gcm.encodeHex(plain);

        assertTrue(first.startsWith("g1:"), "AES-GCM 密文必须带 g1: 前缀");
        assertNotEquals(first, second, "随机 IV 必须让两次密文不同");
        assertEquals(plain, gcm.decodeHex(first));
        assertEquals(plain, gcm.decodeHex(second));

        StringBuilder tampered = new StringBuilder(first);
        int index = first.length() - 5;
        tampered.setCharAt(index, first.charAt(index) == 'a' ? 'b' : 'a');
        assertThrows(IllegalStateException.class, () -> gcm.decodeHex(tampered.toString()),
                "认证标签失败必须抛异常");
    }

    /**
     * DES 用 JDK 提供者可正常往返；密钥为空时编码必须显式报错，不能静默出错误密文。
     */
    @Test
    void desCodecRoundTripsAndRejectsBlankKey() {
        Codec des = Codec.build("des", "legacy-key");
        String plain = "旧协议数据";
        assertEquals(plain, des.decodeHex(des.encodeHex(plain)));

        Codec blank = Codec.build("des", "");
        assertThrows(IllegalArgumentException.class, () -> blank.encodeHex(plain),
                "空密钥必须在编码时拒绝");
    }

    /**
     * keylog：客户端公钥加密、服务端私钥解密，明文必须一致；指纹防止公钥被替换。
     *
     * <p>这是「一次性会话密钥」协议——客户端只持公钥，服务端只持私钥，
     * 因此客户端解密、服务端加密都必须显式拒绝。</p>
     */
    @Test
    void keylogClientEncryptsServerDecrypts() {
        String[] pair = KeyLogCodec.generateKeyPair();
        String publicKey = pair[0];
        String privateKey = pair[1];
        String pin = KeyLogCodec.fingerprint(publicKey);

        Codec client = Codec.build("keylog", "client:" + publicKey + "#" + pin);
        Codec server = Codec.build("keylog", "server:" + privateKey);

        String plain = "hello keylog";
        String frame = client.encodeHex(plain);
        assertTrue(frame.startsWith("k2:"), "keylog 密文必须带 k2: 前缀");
        assertEquals(plain, server.decodeHex(frame));

        assertThrows(IllegalStateException.class, () -> client.decodeHex(frame),
                "客户端只有公钥，不能解密");
        assertThrows(IllegalStateException.class, () -> server.encodeHex(plain),
                "服务端只有私钥，不能加密");

        assertThrows(IllegalArgumentException.class,
                () -> Codec.build("keylog", "client:" + publicKey + "#" + "00".repeat(32)),
                "公钥指纹不匹配必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> Codec.build("keylog", "unknown:abc"),
                "未知角色必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> Codec.build("keylog", "  "),
                "空密钥必须拒绝");
    }

    /**
     * keylog 的重放与时间窗：同一帧第二次解密必须被拒；超出窗口的旧时间戳必须被拒。
     */
    @Test
    void keylogRejectsReplayAndExpiredFrames() {
        String[] pair = KeyLogCodec.generateKeyPair();
        String pin = KeyLogCodec.fingerprint(pair[0]);
        Codec client = Codec.build("keylog", "client:" + pair[0] + "#" + pin);
        Codec server = Codec.build("keylog", "server:" + pair[1]);

        String frame = client.encodeHex("一次性");
        assertEquals("一次性", server.decodeHex(frame));
        assertThrows(SecurityException.class, () -> server.decodeHex(frame), "重放必须被拒绝");

        KeyLogCodec encoder = (KeyLogCodec) client;
        String expired = encoder.encodeHex("过期", System.currentTimeMillis() - 10 * 60 * 1000L, 20250101L);
        assertThrows(SecurityException.class, () -> server.decodeHex(expired), "超窗旧消息必须被拒绝");
    }

    /**
     * 协议选择：空类型回落 aes、未知类型显式报错、注册表包含全部已知协议。
     */
    @Test
    void buildSelectsProtocolAndRegistersAllKnownCodecs() {
        assertTrue(Codec.build(null, "k") instanceof AesCbcCodec, "空类型必须回落 aes");
        assertTrue(Codec.build("  ", "k") instanceof AesCbcCodec, "空白类型必须回落 aes");
        assertTrue(Codec.build("AES-GCM", "k") instanceof AesGcmCodec, "类型名必须大小写不敏感");

        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
                () -> Codec.build("not-exists", "k"));
        assertTrue(unknown.getMessage().contains("not-exists"), "错误信息必须带出未知类型名");

        Set<String> names = ServiceProvider.of(Codec.class).getExtensions();
        for (String expected : new String[]{"HEX", "AES", "AES-CBC", "AES-GCM", "DES", "SM4", "KEYLOG"}) {
            assertTrue(names.contains(expected), "SPI 注册表必须包含 " + expected + "，实际 " + names);
        }
        assertFalse(names.isEmpty());
    }

    /**
     * 编码入口必须统一走 UTF-8：同样的字符串在不同编码环境下密文/明文都应一致。
     */
    @Test
    void codecUsesUtf8ForTextPayload() {
        Codec hex = Codec.build("hex", null);
        String text = "ÆØÅ 中文 🙂";
        assertEquals(text, hex.decodeHex(hex.encodeHex(text)));

        byte[] expected = text.getBytes(StandardCharsets.UTF_8);
        assertEquals(Hex.encodeHexString(expected), hex.encodeHex(text), "必须按 UTF-8 编码");
    }
}
