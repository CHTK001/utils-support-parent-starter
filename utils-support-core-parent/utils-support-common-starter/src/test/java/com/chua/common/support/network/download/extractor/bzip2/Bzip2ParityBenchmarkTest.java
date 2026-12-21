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
 * 自研 bzip2 解压（{@link Bzip2InputStream}）对 commons-compress 的基准验收。
 *
 * <p>基准件 = commons-compress 1.28.0 的 {@link BZip2CompressorInputStream}（{@literal test} 作用域，
 * 运行期零三方依赖）。口径：用 {@link BZip2CompressorOutputStream} 分别以 blockSize 1..9 生成夹具，
 * 同一 {@code byte[]} 交给两个顺序读器解压，断言<b>解压后内容逐字节一致</b>且各自到达 EOF；
 * 覆盖空输入 / 单块 / 多块 / 长游程（RUNA·RUNB + RLE1）/ 读块大小、// 吞吐 MB/s 只报数 + 宽松下界；
 * 并对 CRC 篡改 / 截断 / 坏头给出可读拒绝（不吞错、不挂死）。补偿 commons-compress 自身也校验
 * 流 CRC，故篡改用例只断言自研侧抛 {@link IOException}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class Bzip2ParityBenchmarkTest {

    private static byte[] buildBz2(byte[] payload, int blockSize) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (BZip2CompressorOutputStream writer = new BZip2CompressorOutputStream(out, blockSize)) {
            writer.write(payload);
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

    private static void assertParity(byte[] payload, int blockSize, String label) throws IOException {
        byte[] archive = buildBz2(payload, blockSize);
        assertArrayEquals(readAllRef(archive), readAllOurs(archive),
                label + " 自研与 commons-compress 解压结果必须逐字节一致");
        assertEquals(payload.length, readAllOurs(archive).length, label + " 长度一致");
    }

    @Test
    void emptyPayloadParityMatchesCommonsCompress() throws IOException {
        // 空输入 = BZh 头 + EOS 块，块 CRC 恒 0；两端都必须得 0 字节并正常 EOF
        assertParity(new byte[0], 1, "empty bz2");
    }

    @Test
    void singleBlockTextParityMatchesCommonsCompress() throws IOException {
        assertParity("bzip2 单块文本-流式内容-中文".getBytes(StandardCharsets.UTF_8), 1, "text");
    }

    @Test
    void multiBlockRandomParityMatchesCommonsCompress() throws IOException {
        // 随机数据不可压缩，blockSize=1 的 100KB 块 + 260KB 载荷 → 3 个块
        assertParity(bytes(260_000, 42), 1, "random x3 blocks");
        // blockSize=9 的 900KB 块 + 2MB 载荷 → 3 个块
        assertParity(bytes(2_000_000, 43), 9, "random x3 blocks bs9");
    }

    @Test
    void longRunsParityMatchesCommonsCompress() throws IOException {
        // 长游程驱动器：全同字节 + 低频交错模式，强吃 RUNA/RUNB 与 RLE1
        byte[] repetitive = new byte[600_000];
        Arrays.fill(repetitive, (byte) 'A');
        assertParity(repetitive, 1, "long run of A");

        byte[] mixed = new byte[900_000];
        for (int i = 0; i < mixed.length; i++) {
            mixed[i] = (i % 4096) < 4000 ? (byte) ((i / 4096) % 4 + 48) : 0;
        }
        assertParity(mixed, 9, "block-long run pattern");
    }

    @Test
    void tinyChunkReadMatchesWholeRead() throws IOException {
        byte[] payload = bytes(200_000, 7);
        byte[] archive = buildBz2(payload, 2);
        // 3 字节小步读（自研）必须与整块读（自研/基准）结果一致
        try (Bzip2InputStream ours = new Bzip2InputStream(new ByteArrayInputStream(archive))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] one = new byte[3];
            int n;
            while ((n = ours.read(one, 0, one.length)) > 0) {
                out.write(one, 0, n);
            }
            assertArrayEquals(payload, out.toByteArray(), "3 字节小步读必须与整块读一致");
        }
        assertArrayEquals(payload, readAllOurs(archive), "整块读一致");
        assertArrayEquals(payload, readAllRef(archive), "基准一致");
    }

    @Test
    void singleByteReadMatchesWholeRead() throws IOException {
        byte[] payload = bytes(50_000, 11);
        byte[] archive = buildBz2(payload, 1);
        try (Bzip2InputStream ours = new Bzip2InputStream(new ByteArrayInputStream(archive))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int b;
            while ((b = ours.read()) >= 0) {
                out.write(b);
            }
            assertArrayEquals(payload, out.toByteArray(), "逐字节 read() 必须与整块读一致");
        }
    }

    @Test
    void blockSizeExtremesParityMatchesCommonsCompress() throws IOException {
        byte[] payload = bytes(150_000, 23);
        assertParity(payload, 1, "bs=1");
        assertParity(payload, 9, "bs=9");
        assertParity(bytes(1_200_000, 24), 9, "bottom of bs9");
    }

    @Test
    void crcTamperIsRejected() throws IOException {
        byte[] payload = bytes(300_000, 55);
        byte[] archive = buildBz2(payload, 3);
        byte[] tampered = archive.clone();
        tampered[tampered.length / 2] ^= 0x01;
        assertThrows(IOException.class, () -> readAllOurs(tampered),
                "篡改压缩字节后块 CRC 必须报错，不得静默产出错误数据");
    }

    @Test
    void truncatedStreamIsRejected() throws IOException {
        byte[] archive = buildBz2(bytes(300_000, 66), 3);
        byte[] truncated = Arrays.copyOf(archive, archive.length - 8);
        assertThrows(IOException.class, () -> readAllOurs(truncated),
                "截断流必须报可读错误，不得挂死或返回半数据");
    }

    @Test
    void badHeaderIsRejected() {
        byte[] garbage = "XYZ12345-not-a-bzip2".getBytes(StandardCharsets.US_ASCII);
        assertThrows(IOException.class, () -> new Bzip2InputStream(new ByteArrayInputStream(garbage)),
                "缺少 BZh 头必须拒绝");
        byte[] badLevel = "BZh0xxxx".getBytes(StandardCharsets.US_ASCII);
        assertThrows(IOException.class, () -> new Bzip2InputStream(new ByteArrayInputStream(badLevel)),
                "块大小级别越界必须拒绝");
    }

    @Test
    void reportsStreamingThroughputWithLooseLowerBound() throws IOException {
        byte[] archive = buildBz2(bytes(8 * 1024 * 1024, 99), 9);
        double ourMbs = measureThroughput(() -> readAllOurs(archive));
        double refMbs = measureThroughput(() -> readAllRef(archive));
        System.out.printf("[bzip2-bench] 解压吞吐 MB/s：自研 Bzip2InputStream=%.1f，commons-compress=%.1f，比例=%.2f%n",
                ourMbs, refMbs, ourMbs / refMbs);
        // 宽松下界：只防逐字节 / 量级回归，不做严格性能断言
        assertTrue(ourMbs > 1.0, "自研 bzip2 解压吞吐过低（MB/s）：" + ourMbs);
        assertTrue(refMbs > 1.0, "commons-compress bzip2 解压吞吐过低（MB/s）：" + refMbs);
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
}
