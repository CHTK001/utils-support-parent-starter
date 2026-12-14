package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * JDK 原生其余算法门户测试：ChaCha20 / ChaCha20-Poly1305 / Blowfish 对称、
 * ECDSA / Ed448 签名、PBKDF2 五档派生。
 *
 * <p>门户入口 = 各三级接口 {@code create("jdk")} 与 {@link CipherFlow}
 * 的算法名解析。断言落在业务结论：注册表、字节/字符串往返、错密钥/篡改密文
 * 显式失败、签名验签闭环、私钥派公钥逐字节一致、PBKDF2 与 JDK 直算逐字节一致、
 * 未知算法显式失败。不 mock 产品逻辑；密钥为固定测试字节。</p>
 */
class MoreAlgosPortalTest {

    private static final byte[] MESSAGE = "hello-more-algos".getBytes(StandardCharsets.UTF_8);
    private static final byte[] KEY32 = new byte[32];

    static {
        Arrays.fill(KEY32, (byte) 9);
    }

    @Test
    void jdkImplementationsAreRegistered() {
        assertTrue(ServiceProvider.of(ChaCha20SymmetricCipher.class).getExtensions().contains("JDK"),
                "ChaCha20 注册表必须含 JDK");
        assertTrue(ServiceProvider.of(ChaCha20Poly1305SymmetricCipher.class).getExtensions().contains("JDK"),
                "ChaCha20-Poly1305 注册表必须含 JDK");
        assertTrue(ServiceProvider.of(BlowfishSymmetricCipher.class).getExtensions().contains("JDK"),
                "Blowfish 注册表必须含 JDK");
        assertTrue(ServiceProvider.of(EcdsaSignatureCipher.class).getExtensions().contains("JDK"),
                "ECDSA 注册表必须含 JDK");
        assertTrue(ServiceProvider.of(Ed448SignatureCipher.class).getExtensions().contains("JDK"),
                "Ed448 注册表必须含 JDK");
        assertEquals(JdkChaCha20SymmetricCipher.class, ChaCha20SymmetricCipher.create("jdk").getClass());
        assertEquals(JdkChaCha20Poly1305SymmetricCipher.class,
                ChaCha20Poly1305SymmetricCipher.create("jdk").getClass());
        assertEquals(JdkBlowfishSymmetricCipher.class, BlowfishSymmetricCipher.create("jdk").getClass());
        assertEquals(JdkEcdsaSignatureCipher.class, EcdsaSignatureCipher.create("jdk").getClass());
        assertEquals(JdkEd448SignatureCipher.class, Ed448SignatureCipher.create("jdk").getClass());
    }

    @Test
    void chacha20RoundTripsAndRejectsBadKey() {
        ChaCha20SymmetricCipher cipher = ChaCha20SymmetricCipher.create("jdk");
        byte[] ct = cipher.encrypt(KEY32, MESSAGE);
        assertEquals(12 + MESSAGE.length, ct.length, "ChaCha20 密文必须为 nonce(12)+明文等长");
        assertArrayEquals(MESSAGE, cipher.decrypt(KEY32, ct), "ChaCha20 必须真实往返");
        assertFalse(Arrays.equals(ct, cipher.encrypt(KEY32, MESSAGE)), "随机 nonce 必须让两次密文不同");
        assertEquals("文本往返", cipher.decryptToString(KEY32, cipher.encryptToString(KEY32, "文本往返")),
                "字符串模式必须往返");
        assertThrows(IllegalArgumentException.class, () -> cipher.encrypt(new byte[16], MESSAGE),
                "16 字节密钥不得通过 ChaCha20（需 32 字节）");
        assertThrows(IllegalArgumentException.class, () -> cipher.decrypt(new byte[8], ct),
                "错长度密钥解密不得静默成功");
    }

    @Test
    void chacha20Poly1305RoundTripsAndRejectsTampering() {
        ChaCha20Poly1305SymmetricCipher cipher = ChaCha20Poly1305SymmetricCipher.create("jdk");
        byte[] ct = cipher.encrypt(KEY32, MESSAGE);
        assertEquals(12 + MESSAGE.length + 16, ct.length, "AEAD 密文必须含 16 字节标签");
        assertArrayEquals(MESSAGE, cipher.decrypt(KEY32, ct), "AEAD 必须真实往返");
        assertFalse(Arrays.equals(ct, cipher.encrypt(KEY32, MESSAGE)), "随机 nonce 必须让两次密文不同");

        byte[] tampered = ct.clone();
        tampered[tampered.length - 1] ^= 1;
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(KEY32, tampered),
                "篡改标签必须被 Poly1305 拒绝，不得静默解密成功");
        byte[] wrongKey = KEY32.clone();
        wrongKey[0] ^= 1;
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(wrongKey, ct),
                "错密钥必须被认证标签拒绝");
        assertThrows(IllegalArgumentException.class, () -> cipher.encrypt(new byte[16], MESSAGE),
                "16 字节密钥不得通过 ChaCha20-Poly1305（需 32 字节）");
    }

    @Test
    void blowfishRoundTripsAndRejectsShortCipher() {
        BlowfishSymmetricCipher cipher = BlowfishSymmetricCipher.create("jdk");
        byte[] key = "0123456789abcdef".getBytes(StandardCharsets.UTF_8);
        byte[] ct = cipher.encrypt(key, MESSAGE);
        assertEquals(32, ct.length, "8B IV + 24B 密文（16 字节明文补齐到三块）");
        assertArrayEquals(MESSAGE, cipher.decrypt(key, ct), "Blowfish 必须真实往返");
        assertEquals("文本往返", cipher.decryptToString(key, cipher.encryptToString(key, "文本往返")),
                "字符串模式必须往返");
        assertThrows(IllegalArgumentException.class, () -> cipher.decrypt(key, new byte[4]),
                "过短密文必须显式失败");
        assertThrows(IllegalStateException.class,
                () -> cipher.decrypt("fedcba9876543210".getBytes(StandardCharsets.UTF_8), ct),
                "错密钥解密必须显式失败，不得静默产出乱码");
    }

    @Test
    void ecdsaSignVerifyDeriveAndCurves() {
        EcdsaSignatureCipher cipher = EcdsaSignatureCipher.create("jdk");
        KeyPair pair = cipher.generateKeyPair();
        assertNotNull(pair.getPublic());
        assertNotNull(pair.getPrivate());

        byte[] signature = cipher.sign(pair.getPrivate().getEncoded(), MESSAGE);
        assertNotEquals(0, signature.length);
        assertTrue(cipher.verify(pair.getPublic().getEncoded(), MESSAGE, signature),
                "合法签名必须验签通过");
        assertEquals(false, cipher.verify(pair.getPublic().getEncoded(),
                "tampered".getBytes(StandardCharsets.UTF_8), signature), "篡改数据必须验签失败");

        PublicKeyDeriver deriver = PublicKeyDeriver.create("ecdsa");
        assertEquals(JdkEcdsaSignatureCipher.class, deriver.getClass());
        byte[] derived = deriver.derivePublicKey(pair.getPrivate().getEncoded());
        assertArrayEquals(pair.getPublic().getEncoded(), derived,
                "由私钥派生的公钥必须与原公钥逐字节一致");
        assertTrue(cipher.verify(derived, MESSAGE, signature), "派生公钥必须能验签");

        KeyPair p384 = cipher.generateKeyPair("secp384r1");
        byte[] sig384 = cipher.sign(p384.getPrivate().getEncoded(), MESSAGE, "SHA384withECDSA");
        assertTrue(cipher.verify(p384.getPublic().getEncoded(), MESSAGE, sig384, "SHA384withECDSA"),
                "secp384r1+SHA384 必须闭环");
        byte[] derived384 = deriver.derivePublicKey(p384.getPrivate().getEncoded());
        assertArrayEquals(p384.getPublic().getEncoded(), derived384,
                "secp384r1 派生公钥必须逐字节一致");

        KeyPair p521 = cipher.generateKeyPair("secp521r1");
        byte[] sig521 = cipher.sign(p521.getPrivate().getEncoded(), MESSAGE, "SHA512withECDSA");
        assertTrue(cipher.verify(p521.getPublic().getEncoded(), MESSAGE, sig521, "SHA512withECDSA"),
                "secp521r1+SHA512 必须闭环");

        PemPublicKeyConverter pemPub = PemPublicKeyConverter.create("ecdsa");
        assertTrue(cipher.verify(pemPub.importPublicPem(pemPub.toPublicPem(pair.getPublic().getEncoded()))
                .getEncoded(), MESSAGE, signature), "PEM 往返公钥必须能验签");
        assertThrows(Exception.class, () -> deriver.derivePublicKey(new byte[]{1, 2, 3}),
                "非法私钥编码不得派生出假公钥");
        assertThrows(Exception.class, () -> cipher.generateKeyPair("no-such-curve"),
                "未知曲线必须显式失败");
    }

    @Test
    void ed448SignDeriveAndPemRoundTrip() {
        Ed448SignatureCipher cipher = Ed448SignatureCipher.create("jdk");
        assertEquals(JdkEd448SignatureCipher.class, cipher.getClass());
        KeyPair pair = cipher.generateKeyPair();
        byte[] privateDer = pair.getPrivate().getEncoded();
        byte[] publicDer = pair.getPublic().getEncoded();
        assertEquals(73, privateDer.length, "Ed448 PKCS#8 必须 73 字节");
        assertEquals(69, publicDer.length, "Ed448 X.509 必须 69 字节");

        byte[] signature = cipher.sign(privateDer, MESSAGE);
        assertEquals(114, signature.length, "Ed448 签名必须 114 字节");
        assertTrue(cipher.verify(publicDer, MESSAGE, signature), "合法签名必须通过");
        assertEquals(false, cipher.verify(publicDer,
                "tampered".getBytes(StandardCharsets.UTF_8), signature), "篡改数据必须验签失败");

        PublicKeyDeriver deriver = PublicKeyDeriver.create("ed448");
        assertEquals(JdkEd448SignatureCipher.class, deriver.getClass());
        assumeTrue(bcShakeAvailable(),
                "BC SHAKEDigest 不在类路径，Ed448 私钥派公钥未实测（JDK SHAKE256 固定 64 字节）");
        byte[] derived = deriver.derivePublicKey(privateDer);
        assertArrayEquals(publicDer, derived, "由私钥派生的公钥必须逐字节一致");
        assertTrue(cipher.verify(derived, MESSAGE, signature), "派生公钥必须能验签");

        byte[] seed = new byte[57];
        Arrays.fill(seed, (byte) 3);
        PrivateKeyDeriver seedDeriver = PrivateKeyDeriver.create("ed448");
        assertEquals(JdkEd448SignatureCipher.class, seedDeriver.getClass());
        byte[] derivedPrivate = seedDeriver.derivePrivateKey(seed);
        assertArrayEquals(derivedPrivate, seedDeriver.derivePrivateKey(seed.clone()),
                "同种子必须派生同一私钥（确定性）");
        byte[] derivedPublic = deriver.derivePublicKey(derivedPrivate);
        byte[] seedSig = cipher.sign(derivedPrivate, MESSAGE);
        assertTrue(cipher.verify(derivedPublic, MESSAGE, seedSig), "种子派生密钥对必须能签名验签闭环");
        assertThrows(IllegalArgumentException.class, () -> seedDeriver.derivePrivateKey(new byte[32]),
                "非 57 字节种子必须显式失败");

        PemPublicKeyConverter pemPub = PemPublicKeyConverter.create("ed448");
        PemPrivateKeyConverter pemPriv = PemPrivateKeyConverter.create("ed448");
        assertTrue(cipher.verify(pemPub.importPublicPem(pemPub.toPublicPem(publicDer)).getEncoded(),
                MESSAGE, cipher.sign(pemPriv.importPrivatePem(pemPriv.toPrivatePem(privateDer)).getEncoded(), MESSAGE)),
                "PEM 往返后的密钥对必须能签名验签闭环");
        assertThrows(Exception.class, () -> deriver.derivePublicKey(publicDer),
                "把公钥当私钥派生必须显式失败");
    }

    private static boolean bcShakeAvailable() {
        try {
            Class.forName("org.bouncycastle.crypto.digests.SHAKEDigest");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    @Test
    void pbkdf2FiveProfilesMatchJdkDirectly() throws Exception {
        String[] algos = {"PBKDF2WithHmacSHA1", "PBKDF2WithHmacSHA224", "PBKDF2WithHmacSHA256",
                "PBKDF2WithHmacSHA384", "PBKDF2WithHmacSHA512"};
        byte[] salt = "salt-salt-salt".getBytes(StandardCharsets.UTF_8);
        char[] password = "password".toCharArray();
        for (String algo : algos) {
            Pbkdf2KeyDeriver deriver = Pbkdf2KeyDeriver.create(algo);
            assertNotNull(deriver, algo + " 别名必须命中");
            assertEquals(JdkPbkdf2KeyDeriver.class, deriver.getClass());
            assertEquals(algo, deriver.algorithm(), "algorithm() 必须回显本档 JCA 名");
            byte[] viaPortal = deriver.deriveKey("password".toCharArray(), salt, 4096, 256);
            javax.crypto.SecretKeyFactory factory = javax.crypto.SecretKeyFactory.getInstance(algo);
            byte[] direct = factory.generateSecret(
                    new javax.crypto.spec.PBEKeySpec(password.clone(), salt, 4096, 256)).getEncoded();
            assertArrayEquals(direct, viaPortal, algo + " 派生必须与 JDK 直算逐字节一致");
            assertEquals(32, viaPortal.length, algo + " 256 位输出必须 32 字节");
            assertArrayEquals(viaPortal, deriver.deriveKey("password", salt, 4096, 256),
                    algo + " 字符串重载必须一致");
        }

        Pbkdf2KeyDeriver byDefault = Pbkdf2KeyDeriver.create("PBKDF2WithHmacSHA256");
        assertEquals("PBKDF2WithHmacSHA256", byDefault.algorithm());

        assertEquals(null, Pbkdf2KeyDeriver.create("PBKDF2WithHmacNoSuch"));

        Pbkdf2KeyDeriver sha256 = Pbkdf2KeyDeriver.create("PBKDF2WithHmacSHA256");
        assertThrows(IllegalArgumentException.class,
                () -> sha256.deriveKey(new char[0], salt, 4096, 256), "空口令必须拒绝");
        assertThrows(IllegalArgumentException.class,
                () -> sha256.deriveKey(password, new byte[0], 4096, 256), "空盐必须拒绝");
        assertThrows(IllegalArgumentException.class,
                () -> sha256.deriveKey(password, salt, 0, 256), "零迭代必须拒绝");
        assertThrows(IllegalArgumentException.class,
                () -> sha256.deriveKey(password, salt, 4096, 0), "零长度必须拒绝");
    }

    @Test
    void cipherFlowResolvesNewAlgorithms() {
        assertEquals(JdkChaCha20SymmetricCipher.class,
                CipherFlow.of("chacha20").chacha20().getClass());
        assertEquals(JdkChaCha20Poly1305SymmetricCipher.class,
                CipherFlow.of("chacha20-poly1305").chacha20Poly1305().getClass());
        assertEquals(JdkBlowfishSymmetricCipher.class,
                CipherFlow.of("blowfish").blowfish().getClass());
        assertEquals(JdkEcdsaSignatureCipher.class, CipherFlow.of("ecdsa").ecdsa().getClass());
        assertEquals(JdkEd448SignatureCipher.class, CipherFlow.of("ed448").ed448().getClass());
        assertEquals(JdkPbkdf2KeyDeriver.class, CipherFlow.of("pbkdf2").pbkdf2().getClass());
        assertEquals(JdkChaCha20SymmetricCipher.class, CipherFlow.of("chacha20").resolve().getClass());
        assertEquals(JdkEd448SignatureCipher.class, CipherFlow.of("ed448").resolve().getClass());
        assertThrows(IllegalArgumentException.class, () -> CipherFlow.of("no-such-algo").resolve(),
                "未知算法必须显式失败，不得静默回落");
        ChaCha20Poly1305SymmetricCipher aead = CipherFlow.of("chacha20-poly1305").chacha20Poly1305();
        assertArrayEquals(MESSAGE, aead.decrypt(KEY32, aead.encrypt(KEY32, MESSAGE)),
                "Flow 取到的 AEAD 必须往返");
    }
}
