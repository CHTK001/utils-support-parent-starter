package com.chua.common.support.lang.algorithm.crypto;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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

    /**
     * 能力清单：方向/前缀/随机 IV/推荐口径按算法逐行可查，别名落同一行，未知类型返回 null。
     */
    @Test
    void capabilityRegistryDescribesEveryBuiltInAlgorithm() {
        CodecCapability gcm = CodecCapabilityRegistry.capability("AES-GCM");
        assertNotNull(gcm);
        assertEquals("aes-gcm", gcm.type());
        assertEquals("g1:", gcm.framePrefix());
        assertTrue(gcm.randomIv(), "GCM 必须随机 IV");
        assertTrue(gcm.authenticated(), "GCM 必须带认证标签");
        assertTrue(gcm.legacyRead(), "GCM 兼容只读历史 CBC 帧");
        assertTrue(gcm.stream(), "GCM 同时提供流式实现");
        assertEquals(CodecCapability.Recommendation.RECOMMENDED, gcm.recommended());

        CodecCapability aes = CodecCapabilityRegistry.capability("aes-cbc");
        assertNotNull(aes, "别名 aes-cbc 必须落到 aes 同一行");
        assertEquals("aes", aes.type());
        assertEquals(CodecCapability.Recommendation.LEGACY_ONLY, aes.recommended(),
                "CBC 确定性派生 IV 只作线协议兼容，新增业务不得推荐");
        assertFalse(aes.authenticated());

        CodecCapability keylog = CodecCapabilityRegistry.capability("hpke");
        assertNotNull(keylog, "hpke 必须与 keylog 同一行（同实现别名）");
        assertEquals("keylog", keylog.type());
        assertTrue(keylog.requiresHandshake(), "keylog 流式需要握手");
        assertEquals("k2:", keylog.framePrefix());

        CodecCapability hex = CodecCapabilityRegistry.capability("hex");
        assertNotNull(hex);
        assertEquals(CodecCapability.Direction.ENCODING_ONLY, hex.direction());

        CodecCapability sm4 = CodecCapabilityRegistry.capability("sm4-ecb");
        assertNotNull(sm4);
        assertEquals("bc", sm4.requiresProvider(), "SM4 必须标注必需的 bc 提供者");

        assertNull(CodecCapabilityRegistry.capability("not-exists-accept"), "未知类型无能力行");
        assertFalse(CodecCapabilityRegistry.supports("not-exists-accept"));
        assertTrue(CodecCapabilityRegistry.all().size() >= 6, "内置六行必须齐全");
    }

    /**
     * 预检：可用算法构建+往返通过；未知类型与缺提供者给出可区分状态与错误码。
     */
    @Test
    void precheckReportsAvailabilityWithoutThrowing() {
        assertTrue(CodecPrecheck.check("aes-gcm", "precheck-key").available());
        assertEquals(CodecPrecheckResult.Status.OK,
                CodecPrecheck.check("hex", null).status());

        CodecPrecheckResult unknown = CodecPrecheck.check("not-exists-accept", "k");
        assertEquals(CodecPrecheckResult.Status.UNKNOWN_TYPE, unknown.status());
        assertEquals(CodecErrorCode.UNKNOWN_TYPE, unknown.errorCode());
        assertFalse(unknown.available());

        // SM4 是否可用取决于类路径上的 bc 提供者：预检结论必须与真实编码能力一致，不预设方向
        boolean sm4Usable;
        try {
            sm4Usable = Codec.build("sm4", "probe-key").encodeHex("probe") != null;
        } catch (RuntimeException e) {
            sm4Usable = false;
        }
        CodecPrecheckResult sm4 = CodecPrecheck.check("sm4", "probe-key");
        assertEquals(sm4Usable, sm4.available(),
                "SM4 预检可用性必须与真实编码能力一致，实际 status=" + sm4.status() + " detail=" + sm4.detail());
        if (!sm4Usable) {
            assertEquals(CodecErrorCode.PROVIDER_MISSING, sm4.errorCode());
        }

        // keylog 方向拆分：server-only 预检靠临时对侧现签验私钥路径
        String[] pair = KeyLogCodec.generateKeyPair();
        assertTrue(CodecPrecheck.check("keylog", "server:" + pair[1]).available(),
                "server 私钥路径预检必须通过");
        assertTrue(CodecPrecheck.check("keylog", "client:" + pair[0]).available(),
                "client 裸公钥默认可构建（钉死强制由 requirePin 开关控制）");
    }

    /**
     * 预检构建：不可用算法抛带错误码的 CodecException，可用算法返回可往返的实例。
     */
    @Test
    void buildCheckedFailsFastWithStableErrorCode() {
        CodecException unknown = assertThrows(CodecException.class,
                () -> CodecPrecheck.buildChecked("not-exists-accept", "k"));
        assertEquals(CodecErrorCode.UNKNOWN_TYPE, unknown.errorCode());
        assertEquals("CODEC_UNKNOWN_TYPE", unknown.code());
        assertTrue(unknown instanceof IllegalArgumentException, "CodecException 必须保持参数错误兼容");

        Codec ok = CodecPrecheck.buildChecked("aes-gcm", "checked-key");
        assertEquals("checked", ok.decodeHex(ok.encodeHex("checked")));
    }

    /**
     * 错误码：门户拒绝面带稳定码，宿主按码映射文案而不解析消息文本。
     */
    @Test
    void portalRejectionsCarryStableErrorCodes() {
        CodecException pin = assertThrows(CodecException.class, () -> {
            String[] pair = KeyLogCodec.generateKeyPair();
            Codec.build("keylog", "client:" + pair[0] + "#" + "00".repeat(32));
        });
        assertEquals(CodecErrorCode.PIN_MISMATCH, pin.errorCode());

        String[] pair = KeyLogCodec.generateKeyPair();
        Codec client = Codec.build("keylog", "client:" + pair[0]);
        CodecStateException role = assertThrows(CodecStateException.class,
                () -> client.decodeHex(client.encodeHex("x")));
        assertEquals(CodecErrorCode.ROLE_NOT_ALLOWED, role.errorCode());
        assertTrue(role instanceof IllegalStateException, "状态异常必须保持 IllegalStateException 兼容");
    }

    /**
     * 指纹强制（P0）：默认裸公钥可构建（兼容旧口径）；requirePin() 开启后裸公钥拒绝、带针放行，
     * 且 clientPinPresent 反映本次绑定钉死状态。
     */
    @Test
    void keylogPinGateRejectsBarePublicKeyOnlyWhenRequired() {
        String[] pair = KeyLogCodec.generateKeyPair();
        String pin = KeyLogCodec.fingerprint(pair[0]);

        KeyLogCodec bare = new KeyLogCodec();
        bare.key("client:" + pair[0]);
        assertFalse(bare.clientPinPresent(), "裸公钥绑定钉死状态必须为 false");

        CodecException required = assertThrows(CodecException.class,
                () -> new KeyLogCodec().requirePin().key("client:" + pair[0]));
        assertEquals(CodecErrorCode.PIN_REQUIRED, required.errorCode());
        assertEquals("CODEC_PIN_REQUIRED", required.code());

        KeyLogCodec pinned = new KeyLogCodec();
        pinned.requirePin().key("client:" + pair[0] + "#" + pin);
        assertTrue(pinned.clientPinPresent(), "带针绑定钉死状态必须为 true");
        assertEquals("pinned-ok", Codec.build("keylog", "server:" + pair[1])
                .decodeHex(pinned.encodeHex("pinned-ok")));
    }

    /**
     * 指纹门禁门户入口：普通调用方经 {@link CodecPrecheck#buildChecked(String, String, boolean)}
     * 与 {@link StreamCodec#buildStream(String, String, boolean)} 开门禁，不必 new 实现类。
     */
    @Test
    void keylogPinGateIsReachableFromPortalEntries() {
        String[] pair = KeyLogCodec.generateKeyPair();
        String pin = KeyLogCodec.fingerprint(pair[0]);

        // 预检门禁：裸公钥判 PIN_REQUIRED，带针判 OK
        CodecPrecheckResult bare = CodecPrecheck.check("keylog", "client:" + pair[0], true);
        assertEquals(CodecPrecheckResult.Status.INVALID_KEY, bare.status());
        assertEquals(CodecErrorCode.PIN_REQUIRED, bare.errorCode());
        assertTrue(CodecPrecheck.check("keylog", "client:" + pair[0] + "#" + pin, true).available(),
                "带针 client 预检必须通过");

        // 门户构建门禁：裸公钥抛带码异常，带针可往返
        CodecException portalRequired = assertThrows(CodecException.class,
                () -> CodecPrecheck.buildChecked("keylog", "client:" + pair[0], true));
        assertEquals(CodecErrorCode.PIN_REQUIRED, portalRequired.errorCode());
        Codec gated = CodecPrecheck.buildChecked("keylog", "client:" + pair[0] + "#" + pin, true);
        assertEquals("portal-ok", Codec.build("keylog", "server:" + pair[1])
                .decodeHex(gated.encodeHex("portal-ok")));

        // 流式门户同样受门禁：裸公钥拒绝、带针放行握手
        assertThrows(CodecException.class,
                () -> StreamCodec.buildStream("keylog", "client:" + pair[0], true));
        assertNotNull(StreamCodec.buildStream("keylog", "client:" + pair[0] + "#" + pin, true));
    }
}
