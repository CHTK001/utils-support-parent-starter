package com.chua.jdk15on.support.crypto;

import com.chua.common.support.lang.algorithm.cipher.CipherFlow;
import com.chua.common.support.lang.algorithm.cipher.DesedeSymmetricCipher;
import com.chua.common.support.lang.algorithm.cipher.EciesHybridCipher;
import com.chua.common.support.lang.algorithm.cipher.Ed25519SignatureCipher;
import com.chua.common.support.lang.algorithm.cipher.HpkeFlow;
import com.chua.common.support.lang.algorithm.cipher.HpkeHybridCipher;
import com.chua.common.support.lang.algorithm.cipher.NoekeonSymmetricCipher;
import com.chua.common.support.lang.algorithm.cipher.PublicKeyDeriver;
import com.chua.common.support.lang.algorithm.cipher.RsaAsymmetricCipher;
import com.chua.common.support.lang.algorithm.cipher.Sm2AsymmetricCipher;
import com.chua.common.support.lang.algorithm.cipher.Sm4SymmetricCipher;
import com.chua.common.support.lang.algorithm.cipher.TwofishSymmetricCipher;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BC 密码门户测试：{@link DesedeSymmetricCipher}、{@link NoekeonSymmetricCipher}、
 * {@link EciesHybridCipher}、{@link TwofishSymmetricCipher}、{@link HpkeHybridCipher}、
 * {@link Sm2AsymmetricCipher}、{@link Sm4SymmetricCipher}、{@link RsaAsymmetricCipher}
 * 的 bc 实现真实往返。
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
        assertTrue(ServiceProvider.of(DesedeSymmetricCipher.class).getExtensions().contains("BC"),
                "DesedeSymmetricCipher 注册表必须含 BC");
        assertTrue(ServiceProvider.of(NoekeonSymmetricCipher.class).getExtensions().contains("BC"),
                "NoekeonSymmetricCipher 注册表必须含 BC");
        assertTrue(ServiceProvider.of(EciesHybridCipher.class).getExtensions().contains("BC"),
                "EciesHybridCipher 注册表必须含 BC");
        assertTrue(ServiceProvider.of(TwofishSymmetricCipher.class).getExtensions().contains("BC"),
                "TwofishSymmetricCipher 注册表必须含 BC");
        assertTrue(ServiceProvider.of(HpkeHybridCipher.class).getExtensions().contains("BC"),
                "HpkeHybridCipher 注册表必须含 BC");
        assertTrue(ServiceProvider.of(Sm2AsymmetricCipher.class).getExtensions().contains("BC"),
                "Sm2AsymmetricCipher 注册表必须含 BC");
        assertTrue(ServiceProvider.of(Sm4SymmetricCipher.class).getExtensions().contains("BC"),
                "Sm4SymmetricCipher 注册表必须含 BC");
        assertTrue(ServiceProvider.of(RsaAsymmetricCipher.class).getExtensions().contains("BC"),
                "RsaAsymmetricCipher 注册表必须含 BC");
        assertEquals(BcDesedeSymmetricCipher.class, DesedeSymmetricCipher.create("bc").getClass());
        assertEquals(BcNoekeonSymmetricCipher.class, NoekeonSymmetricCipher.create("bc").getClass());
        assertEquals(BcEciesHybridCipher.class, EciesHybridCipher.create("bc").getClass());
        assertEquals(BcTwofishSymmetricCipher.class, TwofishSymmetricCipher.create("bc").getClass());
        assertEquals(BcHpkeHybridCipher.class, HpkeHybridCipher.create("bc").getClass());
        assertEquals(BcSm2AsymmetricCipher.class, Sm2AsymmetricCipher.create("bc").getClass());
        assertEquals(BcSm4SymmetricCipher.class, Sm4SymmetricCipher.create("bc").getClass());
        assertEquals(BcRsaAsymmetricCipher.class, RsaAsymmetricCipher.create("bc").getClass());
    }

    @Test
    void desedeRoundTripsWith24ByteKey() {
        DesedeSymmetricCipher cipher = DesedeSymmetricCipher.create("bc");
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
        DesedeSymmetricCipher desede = DesedeSymmetricCipher.create("bc");
        byte[] shortKey = new byte[8];
        assertThrows(RuntimeException.class, () -> desede.encrypt(shortKey, MESSAGE),
                "8 字节密钥不得通过 3DES（需 24 字节）");
        NoekeonSymmetricCipher noekeon = NoekeonSymmetricCipher.create("bc");
        byte[] longKey = new byte[32];
        assertThrows(RuntimeException.class, () -> noekeon.encrypt(longKey, MESSAGE),
                "32 字节密钥不得通过 Noekeon（需 16 字节）");
    }

    @Test
    void noekeonRoundTripsWith16ByteKey() {
        NoekeonSymmetricCipher cipher = NoekeonSymmetricCipher.create("bc");
        byte[] key = new byte[16];
        Arrays.fill(key, (byte) 3);
        byte[] ciphertext = cipher.encrypt(key, MESSAGE);
        assertArrayEquals(MESSAGE, cipher.decrypt(key, ciphertext), "16 字节密钥必须真实往返");
        assertEquals("hello-cipher", cipher.decryptToString(key, cipher.encryptToString(key, "hello-cipher")));
    }

    @Test
    void eciesRoundTripsAndRejectsTampering() {
        EciesHybridCipher cipher = EciesHybridCipher.create("bc");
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
        TwofishSymmetricCipher cipher = TwofishSymmetricCipher.create("bc");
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
        HpkeHybridCipher cipher = HpkeHybridCipher.create("bc");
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
        Sm2AsymmetricCipher cipher = Sm2AsymmetricCipher.create("bc");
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
        Sm4SymmetricCipher cipher = Sm4SymmetricCipher.create("bc");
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
        RsaAsymmetricCipher cipher = RsaAsymmetricCipher.create("bc");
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

        // 4096 位：密文 512 字节且真实往返（慢生成，单次调用）
        KeyPair pair4096 = cipher.generateKeyPair(4096);
        byte[] ct4096 = cipher.encrypt(pair4096.getPublic().getEncoded(), MESSAGE);
        assertEquals(512, ct4096.length, "4096 位 RSA 密文长度必须为 512 字节");
        assertArrayEquals(MESSAGE, cipher.decrypt(pair4096.getPrivate().getEncoded(), ct4096),
                "4096 位 RSA 必须真实往返");
        // 1024 已废弃：必须显式失败
        assertThrows(IllegalArgumentException.class, () -> cipher.generateKeyPair(1024),
                "1024 位不得生成");

        // 由私钥派生公钥（BC 实现同时实现 PublicKeyDeriver）
        PublicKeyDeriver deriver = (PublicKeyDeriver) cipher;
        byte[] derived = deriver.derivePublicKey(pair4096.getPrivate().getEncoded());
        assertArrayEquals(pair4096.getPublic().getEncoded(), derived,
                "由私钥派生的公钥必须与原公钥逐字节一致");
        byte[] sig4096 = cipher.sign(pair4096.getPrivate().getEncoded(), MESSAGE);
        assertTrue(cipher.verify(derived, MESSAGE, sig4096), "派生公钥必须能验签私钥签的名");
    }

    @Test
    void ed25519SignsWithJdkAndDerivesPublicKey() {
        // Ed25519 的 JDK 实现在 common-starter（别名 jdk）；BC 模块只验证门面解析与派生闭环，
        // 不在本模块再实现一遍 Ed25519（同一能力两份实现 = S0）。
        Ed25519SignatureCipher cipher = Ed25519SignatureCipher.create("jdk");
        assertNotNull(cipher);
        KeyPair pair = cipher.generateKeyPair();
        byte[] signature = cipher.sign(pair.getPrivate().getEncoded(), MESSAGE);
        assertEquals(64, signature.length, "Ed25519 签名必须 64 字节");
        assertTrue(cipher.verify(pair.getPublic().getEncoded(), MESSAGE, signature),
                "合法签名必须验签通过");
        byte[] derived = PublicKeyDeriver.create("ed25519")
                .derivePublicKey(pair.getPrivate().getEncoded());
        assertArrayEquals(pair.getPublic().getEncoded(), derived,
                "由私钥派生的公钥必须与原公钥逐字节一致");
        assertTrue(cipher.verify(derived, MESSAGE, signature), "派生公钥必须能验签");
    }

    @Test
    void cipherFlowResolvesAlgorithimsAndRejectsUnknown() {
        assertEquals(BcDesedeSymmetricCipher.class, CipherFlow.of("desede").desede().getClass());
        assertEquals(BcNoekeonSymmetricCipher.class, CipherFlow.of("noekeon").noekeon().getClass());
        assertEquals(BcEciesHybridCipher.class, CipherFlow.of("ecies").ecies().getClass());
        assertEquals(BcTwofishSymmetricCipher.class, CipherFlow.of("twofish").twofish().getClass());
        assertEquals(BcHpkeHybridCipher.class, CipherFlow.of("hpke").hpke().getClass());
        assertEquals(BcSm2AsymmetricCipher.class, CipherFlow.of("sm2").sm2().getClass());
        assertEquals(BcSm4SymmetricCipher.class, CipherFlow.of("sm4").sm4().getClass());
        assertEquals(BcRsaAsymmetricCipher.class, CipherFlow.of("rsa").rsa().getClass());
        assertEquals("desede", CipherFlow.of("desede").algorithm());
        assertEquals("bc", CipherFlow.of("desede").provider());
        assertThrows(IllegalArgumentException.class, () -> CipherFlow.of("no-such-algo").resolve(),
                "未知算法必须显式失败，不得静默回落");
    }
}
