package com.chua.common.support.network.download.extractor.bzip2;

import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 自研 bzip2 压缩（{@link Bzip2OutputStream}）与解压互操作验收。
 *
 * <p>口径：自研压缩结果同时交给自研 {@link Bzip2InputStream} 与 commons-compress 1.28.0
 * {@link BZip2CompressorInputStream} 解压，断言内容逐字节一致、到达 EOF；覆盖空流、单块、
 * 多块、长游程（RLE1 高倍展开）、blockSize 1..9、逐字节写入与压缩率/吞吐。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class Bzip2OutputStreamTest {

    private static byte[] compressOurs(byte[] payload, int level) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (Bzip2OutputStream stream = new Bzip2OutputStream(out, level)) {
            stream.write(payload);
        }
        return out.toByteArray();
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer, 0, buffer.length)) > 0) {
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static byte[] readAllOurs(byte[] archive) throws IOException {
        try (Bzip2InputStream in = new Bzip2InputStream(new ByteArrayInputStream(archive))) {
            return readAll(in);
        }
    }

    private static byte[] readAllRef(byte[] archive) throws IOException {
        try (BZip2CompressorInputStream in = new BZip2CompressorInputStream(new ByteArrayInputStream(archive))) {
            return readAll(in);
        }
    }

    private static void assertRoundTrip(byte[] payload, int level, String label) throws IOException {
        byte[] archive = compressOurs(payload, level);
        assertEquals((byte) ('0' + level), archive[3], label + " 级别字节必须是 BZh" + level);
        assertArrayEquals(payload, readAllOurs(archive), label + " 自研解码必须还原原文");
        assertArrayEquals(payload, readAllRef(archive), label + " commons-compress 解码必须还原原文");
    }

    @Test
    void emptyInputWritesHeaderAndEos() throws IOException {
        byte[] archive = compressOurs(new byte[0], 9);
        assertEquals(14, archive.length, "空 bzip2 流 = 4 字节头 + 6 字节 EOS + 4 字节 combined CRC");
        assertEquals('B', archive[0]);
        assertEquals('Z', archive[1]);
        assertEquals('h', archive[2]);
        assertEquals('9', archive[3]);
        assertEquals(0, readAllOurs(archive).length, "自研解码空流");
        assertEquals(0, readAllRef(archive).length, "commons-compress 解码空流");
    }

    @Test
    void singleBlockTextRoundTripInteroperates() throws IOException {
        byte[] payload = "bzip2 压缩-单块-中文-流式内容".getBytes(StandardCharsets.UTF_8);
        assertRoundTrip(payload, 1, "单块文本");
    }

    @Test
    void longRunExpandsBeyondLegacyDecoderBuffer() throws IOException {
        // RLE1 编码后 2MB 仅约 40KB → 单块；解码输出 2MB，超过旧固定 out 缓冲（900016）
        byte[] run = new byte[2_000_000];
        Arrays.fill(run, (byte) 'A');
        byte[] archive = compressOurs(run, 1);
        assertTrue(archive.length < run.length / 20, "长游程必须显著压缩");
        assertArrayEquals(run, readAllOurs(archive), "自研解码长游程");
        assertArrayEquals(run, readAllRef(archive), "commons-compress 解码长游程");
    }

    @Test
    void largeLongRunSingleBlockRoundTrip() throws IOException {
        byte[] run = new byte[4_000_000];
        Arrays.fill(run, (byte) 0x5A);
        byte[] archive = compressOurs(run, 9);
        assertArrayEquals(run, readAllOurs(archive), "自研解码 4MB 长游程");
        assertArrayEquals(run, readAllRef(archive), "commons-compress 解码 4MB 长游程");
    }

    @Test
    void multiBlockRandomRoundTripInteroperates() throws IOException {
        byte[] random = bytes(260_000, 42);
        assertRoundTrip(random, 1, "多块随机");
        assertRoundTrip(bytes(300_000, 43), 9, "随机单块 bs9");
    }

    @Test
    void allBlockLevelsRoundTrip() throws IOException {
        byte[] payload = mixed(120_000, 7);
        for (int level = 1; level <= 9; level++) {
            assertRoundTrip(payload, level, "level=" + level);
        }
    }

    @Test
    void allByteValuesAndRunsRoundTrip() throws IOException {
        byte[] payload = new byte[300_000];
        for (int i = 0; i < payload.length; i++) {
            // 480 字节同值块（覆盖全部 0..255）+ 32 字节零游程
            payload[i] = (i & 511) < 480 ? (byte) ((i >> 9) & 0xFF) : 0;
        }
        assertRoundTrip(payload, 3, "全字节值与游程");
    }

    @Test
    void singleByteAndChunkedWritesMatchBulk() throws IOException {
        byte[] payload = bytes(50_000, 11);

        ByteArrayOutputStream byteOut = new ByteArrayOutputStream();
        try (Bzip2OutputStream stream = new Bzip2OutputStream(byteOut, 2)) {
            for (byte b : payload) {
                stream.write(b & 0xFF);
            }
        }
        byte[] byteArchive = byteOut.toByteArray();
        assertArrayEquals(payload, readAllOurs(byteArchive), "逐字节写入自研解码");
        assertArrayEquals(payload, readAllRef(byteArchive), "逐字节写入 commons-compress 解码");

        ByteArrayOutputStream chunkOut = new ByteArrayOutputStream();
        try (Bzip2OutputStream stream = new Bzip2OutputStream(chunkOut, 2)) {
            for (int i = 0; i < payload.length; i += 7) {
                stream.write(payload, i, Math.min(7, payload.length - i));
            }
        }
        byte[] chunkArchive = chunkOut.toByteArray();
        assertArrayEquals(payload, readAllOurs(chunkArchive), "分块写入自研解码");
        assertArrayEquals(payload, readAllRef(chunkArchive), "分块写入 commons-compress 解码");
    }

    @Test
    void repetitivePayloadCompressesSmall() throws IOException {
        byte[] unit = "bzip2-compression-parity-payload;".getBytes(StandardCharsets.US_ASCII);
        byte[] payload = new byte[1_000_000];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = unit[i % unit.length];
        }
        byte[] archive = compressOurs(payload, 9);
        assertTrue(archive.length < payload.length / 20,
                "高重复载荷必须显著压缩：原 " + payload.length + " → " + archive.length);
        assertArrayEquals(payload, readAllOurs(archive), "自研解码压缩载荷");
        assertArrayEquals(payload, readAllRef(archive), "commons-compress 解码压缩载荷");
    }

    @Test
    void invalidBlockLevelIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new Bzip2OutputStream(new ByteArrayOutputStream(), 0));
        assertThrows(IllegalArgumentException.class,
                () -> new Bzip2OutputStream(new ByteArrayOutputStream(), 10));
    }

    @Test
    void writeAfterFinishIsRejectedAndCloseIsIdempotent() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Bzip2OutputStream stream = new Bzip2OutputStream(out, 1);
        stream.write(new byte[]{1, 2, 3});
        stream.finish();
        stream.finish();
        assertThrows(IOException.class, () -> stream.write(4));
        stream.close();
        stream.close();
        assertArrayEquals(new byte[]{1, 2, 3}, readAllOurs(out.toByteArray()), "finish 后内容仍可解码");
    }

    @Test
    void reportsCompressionThroughputWithLooseLowerBound() throws IOException {
        byte[] payload = mixed(512 * 1024, 99);
        double ourMbs = measureThroughput(() -> compressOurs(payload, 9));
        double refMbs = measureThroughput(() -> {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (BZip2CompressorOutputStream stream = new BZip2CompressorOutputStream(out, 9)) {
                stream.write(payload);
            }
            return out.toByteArray();
        });
        System.out.printf("[bzip2-compress-bench] 压缩吞吐 MB/s：自研 Bzip2OutputStream=%.1f，commons-compress=%.1f%n",
                ourMbs, refMbs);
        // 宽松下界：只防量级回归，不做严格性能断言
        assertTrue(ourMbs > 0.2, "自研 bzip2 压缩吞吐过低（MB/s）：" + ourMbs);
        assertTrue(refMbs > 0.2, "commons-compress bzip2 压缩吞吐过低（MB/s）：" + refMbs);
    }

    private interface IoCall {
        byte[] run() throws IOException;
    }

    private static double measureThroughput(IoCall call) throws IOException {
        call.run(); // 预热
        long start = System.nanoTime();
        byte[] data = call.run();
        long elapsed = System.nanoTime() - start;
        return data.length / (elapsed / 1_000_000_000.0) / (1024.0 * 1024.0);
    }

    private static byte[] bytes(int length, int seed) {
        byte[] data = new byte[length];
        new Random(seed).nextBytes(data);
        return data;
    }

    private static byte[] mixed(int length, int seed) {
        byte[] data = new byte[length];
        Random random = new Random(seed);
        int i = 0;
        while (i < length) {
            int mode = random.nextInt(3);
            int run = 1 + random.nextInt(mode == 0 ? 280 : 40);
            int count = Math.min(run, length - i);
            byte value = (byte) random.nextInt(256);
            Arrays.fill(data, i, i + count, value);
            i += count;
        }
        return data;
    }
}
