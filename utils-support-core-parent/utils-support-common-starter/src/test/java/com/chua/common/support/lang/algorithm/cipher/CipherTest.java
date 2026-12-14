package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.util.Arrays;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link AesSymmetricCipher} / {@link DesSymmetricCipher} 门户测试：JDK 提供者真实往返与拒绝面。
 *
 * <p>门户入口 = {@code AesSymmetricCipher.create("jdk")} / {@code DesSymmetricCipher.create("jdk")}
 * （SPI 按名取实现）；本模块各注册 {@code jdk}/{@code default} 两名同一实现。
 * 断言落在业务结论：字节与字符串双模式往返、随机 IV（同明文两次密文不同）、
 * AES 三种合法密钥长度、错长度/短密文/错密钥显式失败、未知 provider 返回 null。
 * DES 已标记 {@code @Deprecated}，只断言兼容往返，不新增能力断言。</p>
 */
@SuppressWarnings("deprecation")
class CipherTest {

    private static final byte[] AES_KEY_16 = "0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    private static final byte[] AES_KEY_24 = "0123456789abcdef01234567".getBytes(StandardCharsets.UTF_8);
    private static final byte[] AES_KEY_32 = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    private static final byte[] DES_KEY = "12345678".getBytes(StandardCharsets.UTF_8);
    private static final byte[] PLAIN = "hello cipher".getBytes(StandardCharsets.UTF_8);

    @Test
    void aesRegistersJdkAndDefaultAliases() {
        Set<String> names = ServiceProvider.of(AesSymmetricCipher.class).getExtensions();
        assertTrue(names.contains("JDK") && names.contains("DEFAULT"), "AES 注册表必须含 JDK/DEFAULT，实际 " + names);
        AesSymmetricCipher aes = AesSymmetricCipher.create("jdk");
        assertNotNull(aes);
        assertEquals(JdkAesSymmetricCipher.class, aes.getClass());
        // default 与 jdk 是同一实现类的两个别名，随机 IV 下密文不可比、只比实现类
        assertEquals(JdkAesSymmetricCipher.class, AesSymmetricCipher.create("default").getClass());
        assertEquals(JdkAesSymmetricCipher.class, AesSymmetricCipher.create("DEFAULT").getClass(), "别名大小写不敏感");
    }

    @Test
    void aesRoundTripsBytesAndStringWithRandomIv() {
        AesSymmetricCipher aes = AesSymmetricCipher.create("jdk");
        byte[] ct = aes.encrypt(AES_KEY_16, PLAIN);
        assertEquals(32, ct.length, "16B IV + 16B 密文块（12 字节明文补齐到一块）");
        assertArrayEquals(PLAIN, aes.decrypt(AES_KEY_16, ct), "字节模式必须严格往返");
        assertFalse(Arrays.equals(ct, aes.encrypt(AES_KEY_16, PLAIN)),
                "随机 IV 必须让两次密文不同");

        String text = aes.encryptToString(AES_KEY_16, "文本往返");
        assertEquals("文本往返", aes.decryptToString(AES_KEY_16, text), "字符串模式（Base64）必须严格往返");
    }

    @Test
    void aesSupportsAllLegalKeyLengths() {
        AesSymmetricCipher aes = AesSymmetricCipher.create("jdk");
        assertArrayEquals(PLAIN, aes.decrypt(AES_KEY_24, aes.encrypt(AES_KEY_24, PLAIN)), "192 位密钥必须可用");
        assertArrayEquals(PLAIN, aes.decrypt(AES_KEY_32, aes.encrypt(AES_KEY_32, PLAIN)), "256 位密钥必须可用");
    }

    @Test
    void aesRejectsBadKeyShortCipherAndWrongKey() {
        AesSymmetricCipher aes = AesSymmetricCipher.create("jdk");
        byte[] ct = aes.encrypt(AES_KEY_16, PLAIN);
        assertThrows(IllegalStateException.class,
                () -> aes.encrypt("short".getBytes(StandardCharsets.UTF_8), PLAIN),
                "非法密钥长度必须显式失败");
        assertThrows(IllegalStateException.class, () -> aes.decrypt(AES_KEY_16, new byte[8]),
                "过短密文必须显式失败");
        assertThrows(IllegalStateException.class,
                () -> aes.decrypt("fedcba9876543210".getBytes(StandardCharsets.UTF_8), ct),
                "错密钥解密必须显式失败，不得静默产出乱码");
        assertNull(AesSymmetricCipher.create("no-such-provider"), "未知 provider 必须返回 null");
    }

    @Test
    void desRoundTripsBytesAndString() {
        Set<String> names = ServiceProvider.of(DesSymmetricCipher.class).getExtensions();
        assertTrue(names.contains("JDK") && names.contains("DEFAULT"), "DES 注册表必须含 JDK/DEFAULT，实际 " + names);
        DesSymmetricCipher des = DesSymmetricCipher.create("jdk");
        assertNotNull(des);
        byte[] ct = des.encrypt(DES_KEY, PLAIN);
        assertEquals(24, ct.length, "8B IV + 16B 密文块（12 字节明文补齐到两块）");
        assertArrayEquals(PLAIN, des.decrypt(DES_KEY, ct), "字节模式必须严格往返");
        assertEquals("文本往返", des.decryptToString(DES_KEY, des.encryptToString(DES_KEY, "文本往返")),
                "字符串模式必须严格往返");
        assertFalse(Arrays.equals(ct, des.encrypt(DES_KEY, PLAIN)), "随机 IV 必须让两次密文不同");
    }

    @Test
    void desRejectsBadKeyAndShortCipher() {
        DesSymmetricCipher des = DesSymmetricCipher.create("jdk");
        assertThrows(IllegalStateException.class,
                () -> des.encrypt("short".getBytes(StandardCharsets.UTF_8), PLAIN),
                "非法密钥长度必须显式失败");
        assertThrows(IllegalStateException.class, () -> des.decrypt(DES_KEY, new byte[4]),
                "过短密文必须显式失败");
        assertNull(DesSymmetricCipher.create("no-such-provider"), "未知 provider 必须返回 null");
    }

    @Test
    void rsa2048And4096RoundTripSignAndDerivePublic() throws Exception {
        RsaAsymmetricCipher rsa = RsaAsymmetricCipher.create("jdk");
        assertNotNull(rsa);
        assertEquals(JdkRsaCipher.class, rsa.getClass());

        // 2048：默认长度，密文 256 字节
        KeyPair pair2048 = rsa.generateKeyPair(2048);
        byte[] ct2048 = rsa.encrypt(pair2048.getPublic().getEncoded(), PLAIN);
        assertEquals(256, ct2048.length, "2048 位密文必须 256 字节");
        assertArrayEquals(PLAIN, rsa.decrypt(pair2048.getPrivate().getEncoded(), ct2048),
                "2048 位必须真实往返");

        // 4096：显式长度 + 默认方法
        KeyPair pair4096 = rsa.generateKeyPair4096();
        assertEquals(4096, ((RSAPublicKey) pair4096.getPublic()).getModulus().bitLength(),
                "4096 位模数必须 4096 位");
        byte[] ct4096 = rsa.encrypt(pair4096.getPublic().getEncoded(), PLAIN);
        assertEquals(512, ct4096.length, "4096 位密文必须 512 字节");
        assertArrayEquals(PLAIN, rsa.decrypt(pair4096.getPrivate().getEncoded(), ct4096),
                "4096 位必须真实往返");

        // 签名验签（4096）
        byte[] signature = rsa.sign(pair4096.getPrivate().getEncoded(), PLAIN);
        assertTrue(rsa.verify(pair4096.getPublic().getEncoded(), PLAIN, signature), "合法签名必须通过");
        assertFalse(rsa.verify(pair4096.getPublic().getEncoded(),
                "tampered".getBytes(StandardCharsets.UTF_8), signature), "篡改数据必须验签失败");

        // 私钥派公钥：二级接口按算法名取到 JdkRsaCipher，派生结果与原公钥逐字节一致
        PublicKeyDeriver deriver = PublicKeyDeriver.create("rsa");
        assertEquals(JdkRsaCipher.class, deriver.getClass(), "rsa 派生必须落到 JdkRsaCipher");
        byte[] derived = deriver.derivePublicKey(pair2048.getPrivate().getEncoded());
        assertArrayEquals(pair2048.getPublic().getEncoded(), derived,
                "由私钥派生的公钥必须与原公钥逐字节一致");
        // 派生出的公钥可直接验签/加密（同一密钥对闭环）
        byte[] sig2 = rsa.sign(pair2048.getPrivate().getEncoded(), PLAIN);
        assertTrue(rsa.verify(derived, PLAIN, sig2), "派生公钥必须能验签私钥签的名");

        // 1024 已废弃：必须显式失败，不得静默生成弱密钥
        assertThrows(IllegalArgumentException.class, () -> rsa.generateKeyPair(1024),
                "1024 位不得生成");
        // 非法私钥派公钥必须显式失败
        assertThrows(Exception.class, () -> deriver.derivePublicKey(new byte[]{1, 2, 3}),
                "非法私钥编码不得派生出假公钥");
    }

    @Test
    void ed25519SignDeriveAndPemRoundTrip() throws Exception {
        Ed25519SignatureCipher cipher = Ed25519SignatureCipher.create("jdk");
        assertNotNull(cipher);
        assertEquals(JdkEd25519SignatureCipher.class, cipher.getClass());

        KeyPair pair = cipher.generateKeyPair();
        byte[] privateDer = pair.getPrivate().getEncoded();
        byte[] publicDer = pair.getPublic().getEncoded();
        assertEquals(48, privateDer.length, "Ed25519 PKCS#8 必须 48 字节");
        assertEquals(44, publicDer.length, "Ed25519 X.509 必须 44 字节");

        // 签名验签：PureEdDSA 64 字节签名
        byte[] signature = cipher.sign(privateDer, PLAIN);
        assertEquals(64, signature.length, "Ed25519 签名必须 64 字节");
        assertTrue(cipher.verify(publicDer, PLAIN, signature), "合法签名必须通过");
        assertFalse(cipher.verify(publicDer, "tampered".getBytes(StandardCharsets.UTF_8), signature),
                "篡改数据必须验签失败");

        // 私钥派公钥（曲线标量乘）：派生结果必须与生成公钥逐字节一致且可直接验签
        PublicKeyDeriver deriver = PublicKeyDeriver.create("ed25519");
        assertEquals(JdkEd25519SignatureCipher.class, deriver.getClass());
        byte[] derived = deriver.derivePublicKey(privateDer);
        assertArrayEquals(publicDer, derived, "由私钥派生的公钥必须逐字节一致");
        assertTrue(cipher.verify(derived, PLAIN, signature), "派生公钥必须能验签");

        // 种子派生私钥：同一颗种子两次派生必须一致且能签出可验的签名
        byte[] seed = new byte[32];
        Arrays.fill(seed, (byte) 7);
        PrivateKeyDeriver seedDeriver = PrivateKeyDeriver.create("ed25519");
        byte[] derivedPrivate = seedDeriver.derivePrivateKey(seed);
        assertArrayEquals(derivedPrivate, seedDeriver.derivePrivateKey(seed.clone()),
                "同种子必须派生同一私钥（确定性）");
        byte[] derivedPublic = deriver.derivePublicKey(derivedPrivate);
        byte[] seedSig = cipher.sign(derivedPrivate, PLAIN);
        assertTrue(cipher.verify(derivedPublic, PLAIN, seedSig), "种子派生密钥对必须能签名验签闭环");
        assertThrows(IllegalArgumentException.class, () -> seedDeriver.derivePrivateKey(new byte[16]),
                "非 32 字节种子必须显式失败");

        // PEM 成对转换：导出再导入必须还原为可用的密钥对象（签名仍验得过）
        PemPublicKeyConverter pemPub = PemPublicKeyConverter.create("ed25519");
        PemPrivateKeyConverter pemPriv = PemPrivateKeyConverter.create("ed25519");
        String publicPem = pemPub.toPublicPem(publicDer);
        String privatePem = pemPriv.toPrivatePem(privateDer);
        assertTrue(publicPem.startsWith("-----BEGIN PUBLIC KEY-----"), "公钥 PEM 头必须正确");
        assertTrue(privatePem.startsWith("-----BEGIN PRIVATE KEY-----"), "私钥 PEM 头必须正确");
        assertArrayEquals(privateDer, pemPriv.fromPrivatePem(privatePem), "私钥 PEM 解码必须逐字节还原 DER");
        byte[] sigFromPem = cipher.sign(pemPriv.importPrivatePem(privatePem).getEncoded(), PLAIN);
        assertTrue(cipher.verify(pemPub.importPublicPem(publicPem).getEncoded(), PLAIN, sigFromPem),
                "PEM 往返后的密钥对必须能签名验签闭环");
        assertThrows(IllegalArgumentException.class, () -> pemPub.fromPublicPem("not a pem"),
                "缺头尾的 PEM 文本必须显式失败");

        // 导入导出成对：DER 往返必须逐字节一致
        PublicKeyExporter pubExporter = PublicKeyExporter.create("ed25519");
        PublicKeyImporter pubImporter = PublicKeyImporter.create("ed25519");
        PrivateKeyExporter privExporter = PrivateKeyExporter.create("ed25519");
        PrivateKeyImporter privImporter = PrivateKeyImporter.create("ed25519");
        assertArrayEquals(publicDer, pubExporter.exportPublicKey(pubImporter.importPublicKey(publicDer)),
                "公钥导入导出必须往返 DER");
        assertArrayEquals(privateDer, privExporter.exportPrivateKey(privImporter.importPrivateKey(privateDer)),
                "私钥导入导出必须往返 DER");

        // 未知算法/非法编码必须显式失败，不得静默回落
        // ServiceProvider.getNewExtension 未命中返回 null（框架口径），此处断言为 null 而非抛错
        assertNull(PublicKeyDeriver.create("no-such-algo"),
                "未知算法派生必须返回 null，不得静默回落别的算法");
        assertThrows(Exception.class, () -> deriver.derivePublicKey(publicDer),
                "把公钥当私钥派生必须显式失败");
    }

    @Test
    void cipherFlowResolvesRsaAndEd25519() throws Exception {
        // CipherFlow 默认提供者 bc：rsa 的 bc 实现未必装配到 classpath，
        // 故此处只断言算法名解析的显式路径——jdk 提供者时类型正确、未知算法拒绝。
        assertEquals(JdkRsaCipher.class, CipherFlow.of("rsa", "jdk").rsa().getClass());
        assertEquals(JdkEd25519SignatureCipher.class, CipherFlow.of("ed25519", "jdk").ed25519().getClass());
        assertEquals(JdkEd25519SignatureCipher.class, CipherFlow.of("ed25519", "jdk").resolve().getClass());
        assertThrows(IllegalArgumentException.class, () -> CipherFlow.of("no-such-algo").resolve(),
                "未知算法必须显式失败，不得静默回落");
        // RSA 经 Flow 拿到后派生口径一致（门面不转发派生，派生走二级接口）
        RsaAsymmetricCipher rsa = CipherFlow.of("rsa", "jdk").rsa();
        KeyPair pair = rsa.generateKeyPair(2048);
        byte[] derived = PublicKeyDeriver.create("rsa").derivePublicKey(pair.getPrivate().getEncoded());
        assertArrayEquals(pair.getPublic().getEncoded(), derived,
                "Flow 取到的 RSA 派生公钥必须与原公钥一致");
        // KeyFactory 交叉验证派生公钥的模数/指数与私钥 CRT 一致（不依赖实现类内部）
        RSAPublicKeySpec spec = KeyFactory.getInstance("RSA").getKeySpec(
                KeyFactory.getInstance("RSA").generatePublic(
                        new java.security.spec.X509EncodedKeySpec(derived)),
                RSAPublicKeySpec.class);
        RSAPrivateCrtKey crt = (RSAPrivateCrtKey) pair.getPrivate();
        assertEquals(crt.getModulus(), spec.getModulus(), "派生公钥模数必须与私钥一致");
        assertEquals(crt.getPublicExponent(), spec.getPublicExponent(), "派生公钥指数必须与私钥一致");
    }
}
