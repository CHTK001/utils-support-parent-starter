package com.chua.common.support.network.download.extractor.zip;

import net.lingala.zip4j.io.inputstream.ZipInputStream;
import net.lingala.zip4j.model.LocalFileHeader;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 零落盘流式解压的 zip4j 基准验收。
 *
 * <p>被测对象 = {@link ZipStreamReader}（自研零落盘顺序读，HEAD {@code 922c8bb8e} 已提交读路径零落盘）；
 * 基准件 = zip4j 2.11.6 的流式 {@code net.lingala.zip4j.io.inputstream.ZipInputStream}
 * （{@literal test} 作用域，仅本验收使用，运行期零三方依赖）。</p>
 *
 * <p>口径：用 {@link ZipWriter} 生成混合归档（store/deflate、UTF-8 名、目录/空条目、ZipCrypto + data
 * descriptor、AES-256、强制 Zip64），同一 {@code byte[]} 字节流分别交给两个顺序读器解条目，
 * 逐条目断言<b>名称 / CRC / 内容</b>一致；吞吐以 MB/s 报数并设宽松下界（防逐字节/O(n²) 回归，
 * 不设严格性能断言）。CRC 口径：描述符条目读完后 zip4j 的 {@code LocalFileHeader#getCrc()} 会回填真实值
 * （本地探针实证），故对全部条目断言「内容 CRC32 == zip4j 回填 CRC」，同时断言非描述符条目的
 * 自研 {@code ZipEntryMeta#crc()} 与内容 CRC32 一致。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ZipStreamParityBenchmarkTest {

    private static final String PASSWORD = "pwd123";

    private static byte[] bytes(int length, int seed) {
        byte[] data = new byte[length];
        new java.util.Random(seed).nextBytes(data);
        return data;
    }

    /**
     * 构造一份混合归档：store + deflate（data descriptor）+ 512KB 二进制 + 目录/空条目 + 中文名。
     */
    private static byte[] buildMixed(boolean zip64, ZipWriter.Encryption encryption, String password)
            throws IOException {
        byte[] stored = "stored-content-存储".getBytes(StandardCharsets.UTF_8);
        byte[] deflated = "deflated-流式内容-中文".getBytes(StandardCharsets.UTF_8);
        byte[] binary = bytes(500_000, 17);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipWriter writer = new ZipWriter(out)) {
            if (zip64) {
                writer.zip64(true);
            }
            if (encryption != null && encryption != ZipWriter.Encryption.NONE) {
                writer.password(password, encryption);
            }
            writer.add(stored, "0-stored.bin",
                    new ZipWriter.EntryOptions(null, null, null, 0, ZipFormat.METHOD_STORE));
            writer.add(deflated, "1-中文.txt");
            writer.add(binary, "2-binary.bin");
            writer.addDirectory("目录/");
            writer.add(new byte[0], "3-empty.bin");
        }
        return out.toByteArray();
    }

    @Test
    void plainMixedArchiveParityMatchesZip4j() throws Exception {
        assertParity(buildMixed(false, ZipWriter.Encryption.NONE, null), null, "plain");
    }

    @Test
    void zipCryptoParityMatchesZip4j() throws Exception {
        assertParity(buildMixed(false, ZipWriter.Encryption.ZIP_CRYPTO, PASSWORD), PASSWORD, "zipcrypto");
    }

    @Test
    void aes256ParityMatchesZip4j() throws Exception {
        assertParity(buildMixed(false, ZipWriter.Encryption.AES256, PASSWORD), PASSWORD, "aes256");
    }

    @Test
    void forcedZip64ParityMatchesZip4j() throws Exception {
        assertParity(buildMixed(true, ZipWriter.Encryption.NONE, null), null, "zip64");
    }

    /**
     * 同一字节流分别用自研 {@link ZipStreamReader} 与 zip4j {@link ZipInputStream} 顺序读，
     * 逐条目断言名称 / CRC / 内容一致。
     */
    private static void assertParity(byte[] archive, String password, String label) throws Exception {
        ZipStreamReader our;
        ZipInputStream ref;
        if (password == null) {
            our = new ZipStreamReader(new ByteArrayInputStream(archive));
            ref = new ZipInputStream(new ByteArrayInputStream(archive));
        } else {
            our = new ZipStreamReader(new ByteArrayInputStream(archive), password);
            ref = new ZipInputStream(new ByteArrayInputStream(archive), password.toCharArray());
        }
        try (our; ref) {
            ZipEntryMeta meta;
            LocalFileHeader header;
            int index = 0;
            while ((meta = our.nextEntry()) != null) {
                header = ref.getNextEntry();
                assertNotNull(header, label + " zip4j 缺少条目：" + meta.name());
                assertEquals(meta.name(), header.getFileName(),
                        label + " 条目名一致：index=" + index);
                byte[] ourContent = readAllStream(our);
                byte[] refContent = readAllZip4j(ref);
                assertArrayEquals(refContent, ourContent, label + " 内容一致：" + meta.name());
                long computed = crc32(ourContent);
                assertEquals(computed, header.getCrc(),
                        label + " zip4j 回填 CRC 与内容一致：" + meta.name());
                boolean descriptor = (meta.flags() & ZipFormat.FLAG_DESCRIPTOR) != 0;
                if (!descriptor) {
                    assertEquals(computed, meta.crc(),
                            label + " 自研本地头 CRC 与内容一致：" + meta.name());
                }
                index++;
            }
            header = ref.getNextEntry();
            assertNull(header, label + " zip4j 不应有多余条目（自研 index=" + index + "）");
        }
    }

    @Test
    void reportsStreamingThroughputWithLooseLowerBound() throws Exception {
        byte[] archive = buildLargeArchive();
        double ourMbs = measureOurBandwidth(archive);
        double refMbs = measureZip4jBandwidth(archive);
        System.out.printf("[zip4j-bench] 流式读吞吐 MB/s：自研 ZipStreamReader=%.1f，zip4j ZipInputStream=%.1f，"
                + "比例=%.2f%n", ourMbs, refMbs, ourMbs / refMbs);
        // 宽松下界：只防逐字节读 / O(n²) 这类量级回归，不做严格性能断言
        assertTrue(ourMbs > 1.0, "自研流式读吞吐过低（MB/s）：" + ourMbs);
        assertTrue(refMbs > 1.0, "zip4j 流式读吞吐过低（MB/s）：" + refMbs);
    }

    private static byte[] buildLargeArchive() throws IOException {
        byte[] random = bytes(24 * 1024 * 1024, 99);
        byte[] repetitive = new byte[24 * 1024 * 1024];
        Arrays.fill(repetitive, (byte) 'A');
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipWriter writer = new ZipWriter(out)) {
            writer.add(random, "data-random.bin",
                    new ZipWriter.EntryOptions(null, null, null, 0, ZipFormat.METHOD_STORE));
            writer.add(repetitive, "data-rep.bin");
        }
        return out.toByteArray();
    }

    private static double measureOurBandwidth(byte[] archive) throws Exception {
        long total = drainOur(archive);
        long start = System.nanoTime();
        total = drainOur(archive);
        long elapsed = System.nanoTime() - start;
        return total / (elapsed / 1_000_000_000.0) / (1024.0 * 1024.0);
    }

    private static double measureZip4jBandwidth(byte[] archive) throws Exception {
        long total = drainZip4j(archive);
        long start = System.nanoTime();
        total = drainZip4j(archive);
        long elapsed = System.nanoTime() - start;
        return total / (elapsed / 1_000_000_000.0) / (1024.0 * 1024.0);
    }

    private static long drainOur(byte[] archive) throws IOException {
        long total = 0;
        byte[] buf = new byte[8192];
        try (ZipStreamReader reader = new ZipStreamReader(new ByteArrayInputStream(archive))) {
            ZipEntryMeta meta;
            while ((meta = reader.nextEntry()) != null) {
                int r;
                while ((r = reader.read(buf, 0, buf.length)) > 0) {
                    total += r;
                }
            }
        }
        return total;
    }

    private static long drainZip4j(byte[] archive) throws IOException {
        long total = 0;
        byte[] buf = new byte[8192];
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(archive))) {
            LocalFileHeader header;
            while ((header = in.getNextEntry()) != null) {
                int r;
                while ((r = in.read(buf, 0, buf.length)) > 0) {
                    total += r;
                }
            }
        }
        return total;
    }

    private static byte[] readAllStream(ZipStreamReader reader) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = reader.read(buffer, 0, buffer.length)) > 0) {
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static byte[] readAllZip4j(ZipInputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer, 0, buffer.length)) > 0) {
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static long crc32(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data);
        return crc.getValue();
    }
}
