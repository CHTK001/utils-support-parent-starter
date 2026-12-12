package com.chua.common.support.network.sip;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SipStreamCompressor} 门户测试：默认 GZIP 回落与流压缩真实往返。
 *
 * <p>门户入口 = SPI {@code getExtension(name)}。内嵌默认实现 {@code Gzip}
 * 已补 {@code META-INF/extensions} 索引（别名 {@code gzip}）：
 * 空名与未知名回落默认实现、按名 {@code gzip} 取到默认实现；zstd 实现按名
 * {@code zstd-sip-stream-compressor} 取用需原生库（C 级），缺失时失败信息
 * 可定位。本类断言：注册表含 GZIP、默认回落、真实压缩后解压逐字节一致。</p>
 */
class SipStreamCompressorTest {

    private static byte[] payload() {
        return "SIP tunnel payload 0123456789".repeat(20).getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void gzipDefaultIsRegisteredAndReachable() {
        Set<String> names = ServiceProvider.of(SipStreamCompressor.class).getExtensions();
        assertTrue(names.contains("GZIP"), "注册表必须含 GZIP，实际 " + names);
        SipStreamCompressor byName = ServiceProvider.of(SipStreamCompressor.class).getExtension("gzip");
        assertNotNull(byName, "按名 gzip 必须取到默认实现");
        assertEquals(SipStreamCompressor.Gzip.class, byName.getClass());
        assertEquals("gzip", byName.name());
    }

    @Test
    void unknownNameFallsBackToGzipDefault() {
        SipStreamCompressor fallback = ServiceProvider.of(SipStreamCompressor.class).getExtension("no-such-sip");
        assertNotNull(fallback, "未知名必须回落默认实现，不得返回 null");
        assertEquals(SipStreamCompressor.Gzip.class, fallback.getClass());
        SipStreamCompressor empty = ServiceProvider.of(SipStreamCompressor.class).getExtension("");
        assertNotNull(empty, "空名必须回落默认实现");
        assertEquals(SipStreamCompressor.Gzip.class, empty.getClass());
    }

    @Test
    void gzipRoundTripIsLossless() throws Exception {
        SipStreamCompressor compressor = ServiceProvider.of(SipStreamCompressor.class).getExtension("");
        assertNotNull(compressor);
        byte[] plain = payload();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (var out = compressor.wrap(baos)) {
            out.write(plain);
            out.flush();
        }
        assertTrue(baos.size() < plain.length,
                "压缩后必须更小，实际 " + baos.size() + " vs " + plain.length);
        byte[] back = compressor.unwrap(new ByteArrayInputStream(baos.toByteArray())).readAllBytes();
        assertArrayEquals(plain, back, "压缩解压必须逐字节一致");
        assertTrue(Arrays.equals(plain, back));
    }

    @Test
    void zstdByNameIsReachableOrFailsLocatably() {
        try {
            SipStreamCompressor zstd = ServiceProvider.of(SipStreamCompressor.class)
                    .getExtension("zstd-sip-stream-compressor");
            if (zstd != null) {
                assertEquals("zstd-sip-stream-compressor", zstd.name());
            }
        } catch (LinkageError e) {
            String hint = e.getClass().getSimpleName() + ": " + e.getMessage();
            assertTrue(hint.contains("zstd") || hint.contains("Zstd") || hint.contains("NoClassDefFound"),
                    "缺原生库时失败信息必须可定位，实际 " + hint);
        }
    }
}
