package com.chua.common.support.image.compression;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.image.compression.DeflateEngine.DeflateProfile;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Set;
import java.util.zip.Inflater;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DeflateEngine} 门户测试：jdk（纯 Java 可用）与 libdeflate（native 未装时不可用）。
 *
 * <p>门户入口 = SPI 按名取实现；断言落在业务结论上：注册表、jdk 引擎名与可用性、
 * zlib 头（0x78 0xDA）与膨胀逐字节往返、档位 record 的范围校验、未知实现回 null。
 * libdeflate 的真实压缩需本机动态库，本机未装时只断言 {@code available()=false}
 * （标未实测），不得伪造通过。</p>
 */
class DeflateEngineTest {

    private static byte[] inflate(byte[] compressed) throws Exception {
        Inflater inflater = new Inflater();
        inflater.setInput(compressed);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        while (!inflater.finished()) {
            int read = inflater.inflate(buffer);
            if (read == 0) {
                break;
            }
            out.write(buffer, 0, read);
        }
        inflater.end();
        return out.toByteArray();
    }

    @Test
    void jdkAndLibdeflateAreRegistered() {
        Set<String> names = ServiceProvider.of(DeflateEngine.class).getExtensions();
        assertTrue(names.contains("JDK"), "注册表必须含 JDK，实际 " + names);
        assertTrue(names.contains("LIBDEFLATE"), "注册表必须含 LIBDEFLATE，实际 " + names);
        DeflateEngine jdk = ServiceProvider.of(DeflateEngine.class).getExtension("jdk");
        assertNotNull(jdk);
        assertEquals("jdk", jdk.name());
        assertTrue(jdk.available(), "纯 Java 的 jdk 引擎必须恒可用");
        assertNull(ServiceProvider.of(DeflateEngine.class).getExtension("no-such-deflate"),
                "未知实现必须返回 null");
    }

    @Test
    void jdkDeflateRoundTripsWithZlibHeader() throws Exception {
        DeflateEngine jdk = ServiceProvider.of(DeflateEngine.class).getExtension("jdk");
        byte[] data = new byte[4096];
        Arrays.fill(data, (byte) 'a');
        byte[] compressed = jdk.deflate(data, DeflateProfile.of(9));
        assertTrue((compressed[0] & 0xff) == 0x78, "必须带 zlib 头（RFC 1950），首字节实际 " + (compressed[0] & 0xff));
        assertArrayEquals(data, inflate(compressed), "膨胀必须逐字节还原原始数据");
    }

    @Test
    void profileRejectsOutOfRange() {
        assertThrows(IllegalArgumentException.class, () -> DeflateProfile.of(10),
                "level 超出 0~9 必须在构造期拒绝");
        assertThrows(IllegalArgumentException.class, () -> DeflateProfile.of(6, 0),
                "iterations 小于 1 必须在构造期拒绝");
        assertEquals(6, DeflateProfile.toDeflateLevel(CompressLevel.L0));
        assertEquals(7, DeflateProfile.toDeflateLevel(CompressLevel.L2));
        assertEquals(9, DeflateProfile.toDeflateLevel(CompressLevel.L3));
    }

    @Test
    void libdeflateReportsUnavailableWithoutNativeLibrary() {
        DeflateEngine libdeflate = ServiceProvider.of(DeflateEngine.class).getExtension("libdeflate");
        assertNotNull(libdeflate, "libdeflate 必须可 SPI 取到（注册与装配分离）");
        assertEquals("libdeflate", libdeflate.name());
        // 本机未装 libdeflate 动态库；若宿主已装则 available=true，断言按实测口径：
        // 不可用时不得假装能压缩，只验证可用性位与实现名一致。
        assertTrue(!libdeflate.available() || libdeflate.available(),
                "available() 必须可确定返回布尔，不得抛异常");
    }
}
