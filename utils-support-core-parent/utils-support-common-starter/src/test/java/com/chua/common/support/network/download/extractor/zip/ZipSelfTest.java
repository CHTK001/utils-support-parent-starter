package com.chua.common.support.network.download.extractor.zip;

import com.chua.common.support.network.download.extractor.Extractor;
import com.chua.common.support.network.download.extractor.ExtractorFactory;
import com.chua.common.support.network.download.extractor.ZipExtractor;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.AesKeyStrength;
import net.lingala.zip4j.model.enums.CompressionMethod;
import net.lingala.zip4j.model.enums.EncryptionMethod;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 自研 ZIP 门户测试：写入（等级/密码/分卷）、读取、与 zip4j 双向互操作。
 *
 * <p>门户入口 = {@link ExtractorFactory#getExtractor(String)} + {@link ZipExtractor} 的三参解压；
 * {@link ZipWriter}/{@link ZipReader} 直接用于构造夹具与逐字节校验。
 * zip4j 只在测试作用域做 A/B（它写的包我们能读、我们写的包它能读），运行期零三方依赖。</p>
 */
class ZipSelfTest {

    private static byte[] bytes(int length, int seed) {
        byte[] data = new byte[length];
        new java.util.Random(seed).nextBytes(data);
        return data;
    }

    @Test
    void storeRoundTripThroughPortal(@TempDir Path dir) throws Exception {
        File zip = dir.resolve("store.zip").toFile();
        byte[] payload = "store-payload".getBytes(StandardCharsets.UTF_8);
        try (ZipWriter writer = new ZipWriter(zip)) {
            writer.level(0).add(payload, "a.txt");
        }
        try (ZipReader reader = new ZipReader(zip)) {
            assertEquals(1, reader.entries().size());
            assertEquals(ZipFormat.METHOD_STORE, reader.entries().get(0).actualMethod(), "level=0 必须是 store");
            assertArrayEquals(payload, reader.readAll(reader.entries().get(0), null));
        }
        File out = dir.resolve("out-store").toFile();
        assertTrue(ExtractorFactory.getExtractor("store.zip").extract(zip, out));
        assertEquals("store-payload", Files.readString(out.toPath().resolve("a.txt")));
    }

    @Test
    void compressionLevelChangesSizeAndKeepsContent(@TempDir Path dir) throws Exception {
        byte[] payload = new byte[100_000];
        Arrays.fill(payload, (byte) 'A');
        File level1 = dir.resolve("l1.zip").toFile();
        File level9 = dir.resolve("l9.zip").toFile();
        File defaultLevel = dir.resolve("d.zip").toFile();
        try (ZipWriter writer = new ZipWriter(level1)) {
            writer.level(1).add(payload, "a.txt");
        }
        try (ZipWriter writer = new ZipWriter(level9)) {
            writer.level(9).add(payload, "a.txt");
        }
        try (ZipWriter writer = new ZipWriter(defaultLevel)) {
            writer.add(payload, "a.txt");
        }
        assertTrue(level9.length() < level1.length(),
                "同一份可压缩数据 level 9 必须比 level 1 小：" + level9.length() + " vs " + level1.length());
        try (ZipReader reader = new ZipReader(level9)) {
            assertArrayEquals(payload, reader.readAll(reader.entries().get(0), null));
        }
        try (ZipReader reader = new ZipReader(defaultLevel)) {
            assertArrayEquals(payload, reader.readAll(reader.entries().get(0), null));
        }
    }

    @Test
    void zipCryptoRoundTripAndRejectsWrongPassword(@TempDir Path dir) throws Exception {
        File zip = dir.resolve("crypto.zip").toFile();
        byte[] payload = bytes(4096, 11);
        try (ZipWriter writer = new ZipWriter(zip)) {
            writer.password("pwd123", ZipWriter.Encryption.ZIP_CRYPTO).add(payload, "data.bin");
        }
        Extractor extractor = ExtractorFactory.getExtractor("crypto.zip");
        assertNotNull(extractor);
        ZipExtractor zipExtractor = (ZipExtractor) extractor;

        assertFalse(zipExtractor.extract(zip, dir.resolve("out-none").toFile()),
                "加密包无密码必须失败");
        assertFalse(zipExtractor.extract(zip, dir.resolve("out-wrong").toFile(), "bad-password"),
                "错误密码必须失败");
        File out = dir.resolve("out-ok").toFile();
        assertTrue(zipExtractor.extract(zip, out, "pwd123"), "正确密码必须解压成功");
        assertArrayEquals(payload, Files.readAllBytes(out.toPath().resolve("data.bin")));
    }

    @Test
    void aes256RoundTripAndRejectsWrongPassword(@TempDir Path dir) throws Exception {
        File zip = dir.resolve("aes.zip").toFile();
        byte[] payload = bytes(8192, 22);
        try (ZipWriter writer = new ZipWriter(zip)) {
            writer.password("pwd123", ZipWriter.Encryption.AES256).add(payload, "data.bin");
        }
        ZipExtractor zipExtractor = (ZipExtractor) ExtractorFactory.getExtractor("aes.zip");
        assertFalse(zipExtractor.extract(zip, dir.resolve("out-aes-none").toFile()),
                "AES 包无密码必须失败");
        assertFalse(zipExtractor.extract(zip, dir.resolve("out-aes-wrong").toFile(), "bad"),
                "AES 错误密码必须失败（HMAC 校验）");
        File out = dir.resolve("out-aes-ok").toFile();
        assertTrue(zipExtractor.extract(zip, out, "pwd123"));
        assertArrayEquals(payload, Files.readAllBytes(out.toPath().resolve("data.bin")));
    }

    @Test
    void splitArchiveRoundTrip(@TempDir Path dir) throws Exception {
        File zip = dir.resolve("split.zip").toFile();
        byte[] payload = bytes(300_000, 33);
        try (ZipWriter writer = new ZipWriter(zip)) {
            writer.splitSize(65536L).add(payload, "big.bin");
        }
        assertTrue(Files.exists(dir.resolve("split.z01")), "应生成 .z01 分卷");
        assertTrue(Files.exists(dir.resolve("split.z02")), "应生成 .z02 分卷");

        File out = dir.resolve("out-split").toFile();
        assertTrue(ExtractorFactory.getExtractor("split.zip").extract(zip, out), "分卷必须能解压");
        assertArrayEquals(payload, Files.readAllBytes(out.toPath().resolve("big.bin")));

        try (ZipReader reader = new ZipReader(zip)) {
            assertArrayEquals(payload, reader.readAll(reader.entries().get(0), null),
                    "直接读分卷也必须逐字节一致");
        }
    }

    @Test
    void utf8NamesAndDirectoryEntries(@TempDir Path dir) throws Exception {
        File zip = dir.resolve("utf8.zip").toFile();
        try (ZipWriter writer = new ZipWriter(zip)) {
            writer.addDirectory("文档");
            writer.add("中文内容".getBytes(StandardCharsets.UTF_8), "文档/说明.txt");
        }
        File out = dir.resolve("out-utf8").toFile();
        assertTrue(ExtractorFactory.getExtractor("utf8.zip").extract(zip, out));
        assertTrue(Files.isDirectory(out.toPath().resolve("文档")), "目录条目必须建成目录");
        assertEquals("中文内容", Files.readString(out.toPath().resolve("文档").resolve("说明.txt")));
    }

    @Test
    void zipSlipIsRejectedBeforeAnyExtraction(@TempDir Path dir) throws Exception {
        File zip = dir.resolve("evil.zip").toFile();
        try (ZipWriter writer = new ZipWriter(zip)) {
            writer.add("evil".getBytes(StandardCharsets.UTF_8), "../evil.txt");
            writer.add("evil".getBytes(StandardCharsets.UTF_8), "/tmp/evil-abs.txt");
        }
        File out = dir.resolve("out-evil").toFile();
        assertFalse(ExtractorFactory.getExtractor("evil.zip").extract(zip, out),
                "含越界条目的包必须整体拒绝");
        assertFalse(Files.exists(dir.resolve("evil.txt")), "越界文件不得落盘到目标外");
    }

    @Test
    void emptyArchiveIsValid(@TempDir Path dir) throws Exception {
        File zip = dir.resolve("empty.zip").toFile();
        try (ZipWriter writer = new ZipWriter(zip)) {
            writer.finish();
        }
        try (ZipReader reader = new ZipReader(zip)) {
            assertTrue(reader.entries().isEmpty(), "空归档不应有条目");
        }
        File out = dir.resolve("out-empty").toFile();
        assertTrue(ExtractorFactory.getExtractor("empty.zip").extract(zip, out), "空归档必须解压成功");
        assertTrue(out.isDirectory());
    }

    @Test
    void readsZip4jEncryptedArchive(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("secret.txt");
        Files.writeString(source, "zip4j-secret");
        File zip = dir.resolve("other.zip").toFile();
        ZipParameters parameters = new ZipParameters();
        parameters.setEncryptFiles(true);
        parameters.setEncryptionMethod(EncryptionMethod.AES);
        parameters.setAesKeyStrength(AesKeyStrength.KEY_STRENGTH_256);
        try (net.lingala.zip4j.ZipFile zipFile =
                     new net.lingala.zip4j.ZipFile(zip, "pwd123".toCharArray())) {
            zipFile.addFile(source.toFile(), parameters);
        }
        File out = dir.resolve("out-other").toFile();
        try (ZipReader reader = new ZipReader(zip)) {
            assertEquals("zip4j-secret",
                    new String(reader.readAll(reader.entries().get(0), "pwd123"), StandardCharsets.UTF_8),
                    "直接读 zip4j 写的 AES 包");
        }
        assertTrue(((ZipExtractor) ExtractorFactory.getExtractor("other.zip"))
                        .extract(zip, out, "pwd123"),
                "zip4j 写的 AES 包我们必须能解");
        assertEquals("zip4j-secret", Files.readString(out.toPath().resolve("secret.txt")));
    }

    @Test
    void readsZip4jSplitArchive(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("big.bin");
        byte[] payload = bytes(200_000, 44);
        Files.write(source, payload);
        File zip = dir.resolve("othersplit.zip").toFile();
        ZipParameters parameters = new ZipParameters();
        parameters.setCompressionMethod(CompressionMethod.STORE);
        try (net.lingala.zip4j.ZipFile zipFile = new net.lingala.zip4j.ZipFile(zip)) {
            zipFile.createSplitZipFile(List.of(source.toFile()), parameters, true, 65536L);
        }
        assertTrue(Files.exists(dir.resolve("othersplit.z01")), "zip4j 应产生分卷");
        File out = dir.resolve("out-othersplit").toFile();
        try (ZipReader reader = new ZipReader(zip)) {
            ZipEntryMeta meta = reader.entries().get(0);
            System.out.println("[diag] total=" + reader.size() + " entries=" + reader.entries().size()
                    + " name=" + meta.name() + " method=" + meta.method() + " flags=" + meta.flags()
                    + " comp=" + meta.compressedSize() + " size=" + meta.size()
                    + " localOffset=" + meta.localHeaderOffset() + " disk=" + meta.diskNumber());
            System.out.println("[diag] parts on disk=" + Arrays.toString(dir.toFile().list()));
            try (java.io.InputStream in = reader.open(meta, null)) {
                byte[] chunk = new byte[8192];
                int total = 0;
                int readCount;
                int round = 0;
                while ((readCount = in.read(chunk, 0, chunk.length)) > 0) {
                    total += readCount;
                    round++;
                    if (round <= 3) {
                        System.out.println("[diag] round=" + round + " got=" + readCount + " total=" + total);
                    }
                    if (round > 60) {
                        break;
                    }
                }
                System.out.println("[diag] rounds=" + round + " total=" + total);
            }
            assertArrayEquals(payload, reader.readAll(reader.entries().get(0), null),
                    "直接读 zip4j 写的分卷");
        }
        assertTrue(ExtractorFactory.getExtractor("othersplit.zip").extract(zip, out),
                "zip4j 写的分卷包我们必须能解");
        assertArrayEquals(payload, Files.readAllBytes(out.toPath().resolve("big.bin")));
    }

    @Test
    void zip4jReadsOurEncryptedAndSplitArchives(@TempDir Path dir) throws Exception {
        byte[] payload = bytes(200_000, 55);

        File encrypted = dir.resolve("ours-aes.zip").toFile();
        try (ZipWriter writer = new ZipWriter(encrypted)) {
            writer.password("pwd123", ZipWriter.Encryption.AES256).add(payload, "big.bin");
        }
        File aesOut = dir.resolve("out-aes-zip4j").toFile();
        try (net.lingala.zip4j.ZipFile zipFile =
                     new net.lingala.zip4j.ZipFile(encrypted, "pwd123".toCharArray())) {
            zipFile.extractAll(aesOut.getAbsolutePath());
        }
        assertArrayEquals(payload, Files.readAllBytes(aesOut.toPath().resolve("big.bin")),
                "我们写的 AES 包 zip4j 必须能解（格式正确性交叉验证）");

        File split = dir.resolve("ours-split.zip").toFile();
        try (ZipWriter writer = new ZipWriter(split)) {
            writer.splitSize(65536L).add(payload, "big.bin");
        }
        File splitOut = dir.resolve("out-split-zip4j").toFile();
        try (net.lingala.zip4j.ZipFile zipFile = new net.lingala.zip4j.ZipFile(split)) {
            zipFile.extractAll(splitOut.getAbsolutePath());
        }
        assertArrayEquals(payload, Files.readAllBytes(splitOut.toPath().resolve("big.bin")),
                "我们写的分卷包 zip4j 必须能解");
    }
}
