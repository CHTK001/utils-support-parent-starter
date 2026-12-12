package com.chua.jdk15on.support.crypto;

import com.chua.common.support.lang.algorithm.cipher.CipherFlow;
import com.chua.common.support.lang.algorithm.cipher.DesedeCipher;
import com.chua.common.support.lang.algorithm.cipher.EciesCipher;
import com.chua.common.support.lang.algorithm.cipher.HpkeCipher;
import com.chua.common.support.lang.algorithm.cipher.HpkeFlow;
import com.chua.common.support.lang.algorithm.cipher.NoekeonCipher;
import com.chua.common.support.lang.algorithm.cipher.RsaCipher;
import com.chua.common.support.lang.algorithm.cipher.Sm2Cipher;
import com.chua.common.support.lang.algorithm.cipher.Sm4Cipher;
import com.chua.common.support.lang.algorithm.cipher.TwofishCipher;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.Arrays;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BC 密码门户测试：{@link DesedeCipher}、{@link NoekeonCipher}、{@link EciesCipher}、
 * {@link TwofishCipher}、{@link HpkeCipher}、{@link Sm2Cipher}、{@link Sm4Cipher}、
 * {@link RsaCipher} 的 bc 实现真实往返。
 *
 * <p>门户入口 = 各契约 {@code create("bc")}（SPI 按名取实现）与 {@link CipherFlow}
 * 的算法名解析。断言落在业务结论上：注册表、24/16 字节密钥往返与字符串模式、
 * ECIES 密钥对生成与混合加密往返、密文篡改被认证标签拒绝、CipherFlow 未知算法显式失败。
 * 不 mock 产品逻辑；密钥均为固定测试字节，真实性在「加解密算法本身」而非密钥来源。</p>
 */
class BcCipherPortalTest {

    private static final byte[] MESSAGE = "hello-cipher".getBytes(StandardCharsets.UTF_8);

    @Test
    void bcImplementationsAreRegistered() {
        assertTrue(ServiceProvider.of(DesedeCipher.class).getExtensions().contains("BC"),
                "DesedeCipher 注册表必须含 BC");
        assertTrue(ServiceProvider.of(NoekeonCipher.class).getExtensions().contains("BC"),
                "NoekeonCipher 注册表必须含 BC");
        assertTrue(ServiceProvider.of(EciesCipher.class).getExtensions().contains("BC"),
                "EciesCipher 注册表必须含 BC");
        assertTrue(ServiceProvider.of(TwofishCipher.class).getExtensions().contains("BC"),
                "TwofishCipher 注册表必须含 BC");
        assertTrue(ServiceProvider.of(HpkeCipher.class).getExtensions().contains("BC"),
                "HpkeCipher 注册表必须含 BC");
        assertTrue(ServiceProvider.of(Sm2Cipher.class).getExtensions().contains("BC"),
                "Sm2Cipher 注册表必须含 BC");
        assertTrue(ServiceProvider.of(Sm4Cipher.class).getExtensions().contains("BC"),
                "Sm4Cipher 注册表必须含 BC");
        assertTrue(ServiceProvider.of(RsaCipher.class).getExtensions().contains("BC"),
                "RsaCipher 注册表必须含 BC");
        assertEquals(BcDesedeCipher.class, DesedeCipher.create("bc").getClass());
        assertEquals(BcNoekeonCipher.class, NoekeonCipher.create("bc").getClass());
        assertEquals(BcEciesCipher.class, EciesCipher.create("bc").getClass());
        assertEquals(BcTwofishCipher.class, TwofishCipher.create("bc").getClass());
        assertEquals(BcHpkeCipher.class, HpkeCipher.create("bc").getClass());
        assertEquals(BcSm2Cipher.class, Sm2Cipher.create("bc").getClass());
        assertEquals(BcSm4Cipher.class, Sm4Cipher.create("bc").getClass());
        assertEquals(BcRsaCipher.class, RsaCipher.create("bc").getClass());
    }

    @Test
    void desedeRoundTripsWith24ByteKey() {
        DesedeCipher cipher = DesedeCipher.create("bc");
        byte[] key = new byte[24];
        Arrays.fill(key, (byte) 7);
        byte[] ciphertext = cipher.encrypt(key, MESSAGE);
        assertNotEquals(0, ciphertext.length);
        assertArrayEquals(MESSAGE, cipher.decrypt(key, ciphertext), "24 字节密钥必须真实往返");
        assertEquals("hello-cipher", cipher.decryptToString(key, cipher.encryptToString(key, "hello-cipher")),
                "字符串模式（Base64）必须往返");
    }

    @Test
    void seedsRejectWrongKeyLength() {
        // 密钥长度契约在实现层：错长度必须显式失败，不得静默截断/补零后假装成功
        DesedeCipher desede = DesedeCipher.create("bc");
        byte[] shortKey = new byte[8];
        assertThrows(RuntimeException.class, () -> desede.encrypt(shortKey, MESSAGE),
                "8 字节密钥不得通过 3DES（需 24 字节）");
        NoekeonCipher noekeon = NoekeonCipher.create("bc");
        byte[] longKey = new byte[32];
        assertThrows(RuntimeException.class, () -> noekeon.encrypt(longKey, MESSAGE),
                "32 字节密钥不得通过 Noekeon（需 16 字节）");
    }

    @Test
    void noekeonRoundTripsWith16ByteKey() {
        NoekeonCipher cipher = NoekeonCipher.create("bc");
        byte[] key = new byte[16];
        Arrays.fill(key, (byte) 3);
        byte[] ciphertext = cipher.encrypt(key, MESSAGE);
        assertArrayEquals(MESSAGE, cipher.decrypt(key, ciphertext), "16 字节密钥必须真实往返");
        assertEquals("hello-cipher", cipher.decryptToString(key, cipher.encryptToString(key, "hello-cipher")));
    }

    @Test
    void eciesRoundTripsAndRejectsTampering() {
        EciesCipher cipher = EciesCipher.create("bc");
        KeyPair keyPair = cipher.generateKeyPair();
        assertNotNull(keyPair.getPublic());
        assertNotNull(keyPair.getPrivate());
        byte[] ciphertext = cipher.encrypt(keyPair.getPublic().getEncoded(), MESSAGE);
        assertArrayEquals(MESSAGE, cipher.decrypt(keyPair.getPrivate().getEncoded(), ciphertext),
                "ECIES 混合加密必须真实往返");
        byte[] tampered = ciphertext.clone();
        tampered[tampered.length - 1] ^= 1;
        assertThrows(RuntimeException.class,
                () -> cipher.decrypt(keyPair.getPrivate().getEncoded(), tampered),
                "篡改密文必须被认证标签拒绝（不得静默解密成功）");
    }

    @Test
    void twofishRoundTripsWith16_24_32ByteKeys() {
        TwofishCipher cipher = TwofishCipher.create("bc");
        for (int length : new int[]{16, 24, 32}) {
            byte[] key = new byte[length];
            Arrays.fill(key, (byte) 5);
            byte[] ciphertext = cipher.encrypt(key, MESSAGE);
            assertArrayEquals(MESSAGE, cipher.decrypt(key, ciphertext),
                    length + " 字节密钥必须真实往返");
        }
        byte[] key16 = new byte[16];
        Arrays.fill(key16, (byte) 5);
        assertEquals("hello-cipher",
                cipher.decryptToString(key16, cipher.encryptToString(key16, "hello-cipher")),
                "字符串模式（Base64）必须往返");
        byte[] shortKey = new byte[8];
        assertThrows(RuntimeException.class, () -> cipher.encrypt(shortKey, MESSAGE),
                "8 字节密钥不得通过 Twofish（仅支持 16/24/32 字节）");
    }

    @Test
    void hpkeFivePrimitivesRoundTripAndRejectWrongAad() {
        HpkeCipher cipher = HpkeCipher.create("bc");
        byte[][] keys = cipher.generateKeyPair();
        assertEquals(32, keys[0].length, "公钥必须 32 字节（X25519）");
        assertEquals(32, keys[1].length, "私钥必须 32 字节");
        byte[][] encap = cipher.encap(keys[0], null);
        assertEquals(32, encap[0].length);
        assertEquals(32, encap[1].length);
        byte[] recovered = cipher.recoverKey(keys[1], encap[0], null);
        assertArrayEquals(encap[1], recovered, "KEM 开包恢复的对称密钥必须与封装侧逐字节一致");
        byte[] aad = "ctx".getBytes(StandardCharsets.UTF_8);
        byte[] sealed = cipher.seal(encap[1], aad, MESSAGE);
        assertArrayEquals(MESSAGE, cipher.open(recovered, aad, sealed), "AEAD 必须真实往返");
        assertThrows(RuntimeException.class,
                () -> cipher.open(recovered, "bad".getBytes(StandardCharsets.UTF_8), sealed),
                "错 AAD 必须被认证标签拒绝");
        HpkeFlow.SealedMessage flowMessage = CipherFlow.of("hpke").hpkeFlow()
                .receiverPk(keys[0]).aad(aad).seal(MESSAGE);
        byte[] flowOut = CipherFlow.of("hpke").hpkeFlow()
                .secretKey(keys[1]).enc(flowMessage.enc()).aad(aad).open(flowMessage.ciphertext());
        assertArrayEquals(MESSAGE, flowOut, "HpkeFlow 门面链必须真实往返");
    }

    @Test
    void sm2EncryptSignRoundTrip() {
        Sm2Cipher cipher = Sm2Cipher.create("bc");
        KeyPair keyPair = cipher.generateKeyPair();
        assertNotNull(keyPair.getPublic());
        assertNotNull(keyPair.getPrivate());
        byte[] ciphertext = cipher.encrypt(keyPair.getPublic().getEncoded(), MESSAGE);
        assertArrayEquals(MESSAGE, cipher.decrypt(keyPair.getPrivate().getEncoded(), ciphertext),
                "SM2 加密必须真实往返");
        byte[] signature = cipher.sign(keyPair.getPrivate().getEncoded(), MESSAGE);
        assertTrue(cipher.verify(keyPair.getPublic().getEncoded(), MESSAGE, signature),
                "合法签名必须验签通过");
        assertEquals(false, cipher.verify(keyPair.getPublic().getEncoded(),
                "tampered".getBytes(StandardCharsets.UTF_8), signature),
                "篡改数据验签必须失败");
    }

    @Test
    void sm4RoundTripsWith16ByteKey() {
        Sm4Cipher cipher = Sm4Cipher.create("bc");
        byte[] key = "0123456789abcdef".getBytes(StandardCharsets.UTF_8);
        byte[] ciphertext = cipher.encrypt(key, MESSAGE);
        assertArrayEquals(MESSAGE, cipher.decrypt(key, ciphertext), "16 字节密钥必须真实往返");
        assertEquals("hello-cipher",
                cipher.decryptToString(key, cipher.encryptToString(key, "hello-cipher")),
                "字符串模式（Base64）必须往返");
        assertThrows(RuntimeException.class, () -> cipher.encrypt(new byte[8], MESSAGE),
                "8 字节密钥不得通过 SM4（需 16 字节）");
    }

    @Test
    void rsaEncryptSignRoundTrip() {
        RsaCipher cipher = RsaCipher.create("bc");
        KeyPair keyPair = cipher.generateKeyPair();
        assertNotNull(keyPair.getPublic());
        assertNotNull(keyPair.getPrivate());
        byte[] ciphertext = cipher.encrypt(keyPair.getPublic().getEncoded(), MESSAGE);
        assertEquals(256, ciphertext.length, "2048 位 RSA 密文长度必须为 256 字节");
        assertArrayEquals(MESSAGE, cipher.decrypt(keyPair.getPrivate().getEncoded(), ciphertext),
                "RSA 加密必须真实往返");
        byte[] signature = cipher.sign(keyPair.getPrivate().getEncoded(), MESSAGE);
        assertTrue(cipher.verify(keyPair.getPublic().getEncoded(), MESSAGE, signature),
                "合法签名必须验签通过");
        assertEquals(false, cipher.verify(keyPair.getPublic().getEncoded(),
                "tampered".getBytes(StandardCharsets.UTF_8), signature),
                "篡改数据验签必须失败");
    }

    @Test
    void cipherFlowResolvesAlgorithimsAndRejectsUnknown() {
        assertEquals(BcDesedeCipher.class, CipherFlow.of("desede").desede().getClass());
        assertEquals(BcNoekeonCipher.class, CipherFlow.of("noekeon").noekeon().getClass());
        assertEquals(BcEciesCipher.class, CipherFlow.of("ecies").ecies().getClass());
        assertEquals(BcTwofishCipher.class, CipherFlow.of("twofish").twofish().getClass());
        assertEquals(BcHpkeCipher.class, CipherFlow.of("hpke").hpke().getClass());
        assertEquals(BcSm2Cipher.class, CipherFlow.of("sm2").sm2().getClass());
        assertEquals(BcSm4Cipher.class, CipherFlow.of("sm4").sm4().getClass());
        assertEquals(BcRsaCipher.class, CipherFlow.of("rsa").rsa().getClass());
        assertEquals("desede", CipherFlow.of("desede").algorithm());
        assertEquals("bc", CipherFlow.of("desede").provider());
        assertThrows(IllegalArgumentException.class, () -> CipherFlow.of("no-such-algo").resolve(),
                "未知算法必须显式失败，不得静默回落");
    }
}
