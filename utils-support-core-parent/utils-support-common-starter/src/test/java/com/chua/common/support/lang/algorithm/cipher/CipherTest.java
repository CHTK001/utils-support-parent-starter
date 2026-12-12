package com.chua.common.support.lang.algorithm.cipher;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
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
 * {@link AesCipher} / {@link DesCipher} 门户测试：JDK 提供者真实往返与拒绝面。
 *
 * <p>门户入口 = {@code AesCipher.create("jdk")} / {@code DesCipher.create("jdk")}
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
        Set<String> names = ServiceProvider.of(AesCipher.class).getExtensions();
        assertTrue(names.contains("JDK") && names.contains("DEFAULT"), "AES 注册表必须含 JDK/DEFAULT，实际 " + names);
        AesCipher aes = AesCipher.create("jdk");
        assertNotNull(aes);
        assertEquals(JdkAesCipher.class, aes.getClass());
        // default 与 jdk 是同一实现类的两个别名，随机 IV 下密文不可比、只比实现类
        assertEquals(JdkAesCipher.class, AesCipher.create("default").getClass());
        assertEquals(JdkAesCipher.class, AesCipher.create("DEFAULT").getClass(), "别名大小写不敏感");
    }

    @Test
    void aesRoundTripsBytesAndStringWithRandomIv() {
        AesCipher aes = AesCipher.create("jdk");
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
        AesCipher aes = AesCipher.create("jdk");
        assertArrayEquals(PLAIN, aes.decrypt(AES_KEY_24, aes.encrypt(AES_KEY_24, PLAIN)), "192 位密钥必须可用");
        assertArrayEquals(PLAIN, aes.decrypt(AES_KEY_32, aes.encrypt(AES_KEY_32, PLAIN)), "256 位密钥必须可用");
    }

    @Test
    void aesRejectsBadKeyShortCipherAndWrongKey() {
        AesCipher aes = AesCipher.create("jdk");
        byte[] ct = aes.encrypt(AES_KEY_16, PLAIN);
        assertThrows(IllegalStateException.class,
                () -> aes.encrypt("short".getBytes(StandardCharsets.UTF_8), PLAIN),
                "非法密钥长度必须显式失败");
        assertThrows(IllegalStateException.class, () -> aes.decrypt(AES_KEY_16, new byte[8]),
                "过短密文必须显式失败");
        assertThrows(IllegalStateException.class,
                () -> aes.decrypt("fedcba9876543210".getBytes(StandardCharsets.UTF_8), ct),
                "错密钥解密必须显式失败，不得静默产出乱码");
        assertNull(AesCipher.create("no-such-provider"), "未知 provider 必须返回 null");
    }

    @Test
    void desRoundTripsBytesAndString() {
        Set<String> names = ServiceProvider.of(DesCipher.class).getExtensions();
        assertTrue(names.contains("JDK") && names.contains("DEFAULT"), "DES 注册表必须含 JDK/DEFAULT，实际 " + names);
        DesCipher des = DesCipher.create("jdk");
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
        DesCipher des = DesCipher.create("jdk");
        assertThrows(IllegalStateException.class,
                () -> des.encrypt("short".getBytes(StandardCharsets.UTF_8), PLAIN),
                "非法密钥长度必须显式失败");
        assertThrows(IllegalStateException.class, () -> des.decrypt(DES_KEY, new byte[4]),
                "过短密文必须显式失败");
        assertNull(DesCipher.create("no-such-provider"), "未知 provider 必须返回 null");
    }
}
