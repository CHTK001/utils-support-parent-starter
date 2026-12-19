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
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
    void writerToOutputStreamProducesReadableArchive(@TempDir Path dir) throws Exception {
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        try (ZipWriter writer = new ZipWriter(buffer)) {
            writer.level(6)
                    .add("stream-write".getBytes(StandardCharsets.UTF_8), "a.txt")
                    .add(bytes(4096, 77), "b.bin");
        }
        File zip = dir.resolve("stream.zip").toFile();
        Files.write(zip.toPath(), buffer.toByteArray());

        try (ZipReader reader = new ZipReader(zip)) {
            assertEquals(2, reader.entries().size(), "写到输出流的归档必须能被正常读取");
            assertEquals("stream-write",
                    new String(reader.readAll(reader.entries().get(0), null), StandardCharsets.UTF_8));
            assertArrayEquals(bytes(4096, 77), reader.readAll(reader.entries().get(1), null));
        }
        File out = dir.resolve("out-stream").toFile();
        assertTrue(ExtractorFactory.getExtractor("stream.zip").extract(zip, out), "门户也必须能解");
        assertEquals("stream-write", Files.readString(out.toPath().resolve("a.txt")));
    }

    @Test
    void streamReaderReadsEntriesSequentially(@TempDir Path dir) throws Exception {
        File zip = dir.resolve("seq.zip").toFile();
        try (ZipWriter writer = new ZipWriter(zip)) {
            writer.add("first".getBytes(StandardCharsets.UTF_8), "1.txt")
                    .add(bytes(8192, 88), "2.bin")
                    .addDirectory("dir");
        }
        java.util.List<String> seen = new java.util.ArrayList<>();
        try (ZipStreamReader reader = new ZipStreamReader(Files.newInputStream(zip.toPath()))) {
            ZipEntryMeta meta;
            while ((meta = reader.nextEntry()) != null) {
                if (meta.directory()) {
                    seen.add(meta.name());
                    continue;
                }
                java.io.ByteArrayOutputStream content = new java.io.ByteArrayOutputStream();
                byte[] chunk = new byte[1024];
                int read;
                while ((read = reader.read(chunk, 0, chunk.length)) > 0) {
                    content.write(chunk, 0, read);
                }
                seen.add(meta.name() + "=" + content.size());
                if ("2.bin".equals(meta.name())) {
                    assertArrayEquals(bytes(8192, 88), content.toByteArray());
                }
            }
        }
        assertEquals(java.util.List.of("1.txt=5", "2.bin=8192", "dir/"), seen, "顺序读必须按写入顺序给出全部条目");
    }

    @Test
    void crcMismatchIsDetected(@TempDir Path dir) throws Exception {
        File zip = dir.resolve("crc.zip").toFile();
        try (ZipWriter writer = new ZipWriter(zip)) {
            writer.level(0).add("hello-crc".getBytes(StandardCharsets.UTF_8), "a.txt");
        }
        byte[] raw = Files.readAllBytes(zip.toPath());
        int position = indexOf(raw, "hello-crc".getBytes(StandardCharsets.UTF_8));
        assertTrue(position > 0, "夹具里应能找到明文数据");
        raw[position] ^= 0x01;
        Files.write(zip.toPath(), raw);
        try (ZipReader reader = new ZipReader(zip)) {
            java.io.IOException failure = assertThrows(java.io.IOException.class,
                    () -> reader.readAll(reader.entries().get(0), null), "被篡改的数据必须被 CRC 拒绝");
            assertTrue(failure.getMessage().contains("CRC"), "报错要说明是 CRC 校验失败：" + failure.getMessage());
        }
    }

    private static int indexOf(byte[] data, byte[] pattern) {
        outer:
        for (int i = 0; i + pattern.length <= data.length; i++) {
            for (int j = 0; j < pattern.length; j++) {
                if (data[i + j] != pattern[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    @Test
    void zip64IsReadableByUsAndZip4j(@TempDir Path dir) throws Exception {
        File zip = dir.resolve("zip64.zip").toFile();
        byte[] payload = bytes(10_000, 99);
        try (ZipWriter writer = new ZipWriter(zip)) {
            writer.zip64(true).add(payload, "big.bin");
        }
        try (ZipReader reader = new ZipReader(zip)) {
            assertArrayEquals(payload, reader.readAll(reader.entries().get(0), null),
                    "自己写的 Zip64 必须自己能读");
        }
        File out = dir.resolve("out-zip64-zip4j").toFile();
        try (net.lingala.zip4j.ZipFile zipFile = new net.lingala.zip4j.ZipFile(zip)) {
            zipFile.extractAll(out.getAbsolutePath());
        }
        assertArrayEquals(payload, Files.readAllBytes(out.toPath().resolve("big.bin")),
                "Zip64 归档 zip4j 必须能读（格式正确性交叉验证）");
    }

    @Test
    void moreThan65kEntriesUseZip64Eocd(@TempDir Path dir) throws Exception {
        File zip = dir.resolve("many.zip").toFile();
        int count = 65_600;
        try (ZipWriter writer = new ZipWriter(zip)) {
            writer.level(0);
            for (int i = 0; i < count; i++) {
                writer.add(new byte[]{(byte) i}, "f" + i);
            }
        }
        try (ZipReader reader = new ZipReader(zip)) {
            assertEquals(count, reader.entries().size(), "超过 65535 条目必须走 Zip64 EOCD 且能读回");
            assertEquals(1, reader.readAll(reader.entries().get(12345), null).length);
        }
    }

    @Test
    void entryAndArchiveMetadataRoundTrip(@TempDir Path dir) throws Exception {
        File zip = dir.resolve("meta.zip").toFile();
        int dosTime = ZipFormat.dosDateTime(java.time.LocalDateTime.of(2024, 5, 6, 7, 8, 10));
        byte[] extra = {0x0A, 0x00, 0x02, 0x00, 0x41, 0x42};
        try (ZipWriter writer = new ZipWriter(zip)) {
            writer.comment("archive-comment");
            writer.add("meta".getBytes(StandardCharsets.UTF_8), "m.txt",
                    new ZipWriter.EntryOptions("entry-comment", dosTime, extra, 0x81A40000L));
        }
        try (ZipReader reader = new ZipReader(zip)) {
            ZipEntryMeta meta = reader.entries().get(0);
            assertEquals("m.txt", meta.name());
            assertEquals("entry-comment", meta.comment(), "条目注释必须回读");
            assertEquals(dosTime, meta.dosTime(), "DOS 时间必须回读");
            assertArrayEquals(extra, meta.extra(), "自定义 extra 必须回读");
            assertEquals(0x81A40000L, meta.externalAttributes(), "外部属性必须回读");
            assertEquals(0x81A4, meta.unixMode(), "Unix 权限位必须从外部属性能取到");
        }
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

    @Test
    void streamReaderReadsEncryptedStoreArchives(@TempDir Path dir) throws Exception {
        byte[] payload = "encrypted-stream-payload".getBytes(StandardCharsets.UTF_8);
        for (ZipWriter.Encryption encryption : new ZipWriter.Encryption[]{
                ZipWriter.Encryption.ZIP_CRYPTO, ZipWriter.Encryption.AES128,
                ZipWriter.Encryption.AES192, ZipWriter.Encryption.AES256}) {
            File zip = dir.resolve("enc-stream-" + encryption + ".zip").toFile();
            try (ZipWriter writer = new ZipWriter(zip)) {
                writer.level(0).password("pwd123", encryption).add(payload, "s.bin");
            }
            try (ZipStreamReader reader = new ZipStreamReader(Files.newInputStream(zip.toPath()), "pwd123")) {
                ZipEntryMeta meta = reader.nextEntry();
                assertNotNull(meta, encryption + " 必须能顺序读出条目头");
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buffer = new byte[1024];
                int read;
                while ((read = reader.read(buffer, 0, buffer.length)) > 0) {
                    out.write(buffer, 0, read);
                }
                assertArrayEquals(payload, out.toByteArray(), encryption + " 顺序读内容必须逐字节一致");
                org.junit.jupiter.api.Assertions.assertNull(reader.nextEntry(), encryption + " 读完必须到结尾");
            }
            org.junit.jupiter.api.Assertions.assertThrows(IOException.class, () -> {
                try (ZipStreamReader bad = new ZipStreamReader(Files.newInputStream(zip.toPath()), "wrong")) {
                    bad.nextEntry();
                    byte[] buffer = new byte[1024];
                    while (bad.read(buffer, 0, buffer.length) > 0) {
                        // 排空（若 nextEntry 未立即拒绝）
                    }
                }
            }, encryption + " 错误密码必须拒绝");
        }
    }

    /**
     * 标准的 ZIP 归档：STORE + DEFLATE 混用、中文名/目录/空条目/注释/extra/DOS 时间，
     * 既能被 JDK {@code ZipFile} 读回，也能经门户 {@link ExtractorFactory} 完整解压。
     */
    @Test
    void standardArchiveRoundTripThroughPortal(@TempDir Path dir) throws Exception {
        File zip = dir.resolve("standard.zip").toFile();
        byte[] text = "标准归档中文内容".getBytes(StandardCharsets.UTF_8);
        byte[] binary = bytes(160_000, 301);
        byte[] extra = {(byte) 0xCA, (byte) 0xFE, 0x04, 0x00, 0x01, 0x02, 0x03, 0x04};
        int dosTime = ZipFormat.dosDateTime(java.time.LocalDateTime.of(2024, 5, 6, 7, 8, 10));
        try (ZipWriter writer = new ZipWriter(zip)) {
            writer.comment("标准归档注释");
            writer.add(text, "说明.txt", new ZipWriter.EntryOptions("条目注释", dosTime, extra, 0x81A40000L,
                    ZipFormat.METHOD_STORE));
            writer.add(binary, "data/bin.bin", new ZipWriter.EntryOptions(null, null, null, 0,
                    ZipFormat.METHOD_DEFLATE));
            writer.add(new byte[0], "empty.txt");
        }
        try (java.util.zip.ZipFile jdk = new java.util.zip.ZipFile(zip)) {
            assertEquals("标准归档注释", jdk.getComment());
            assertEquals("说明.txt", jdk.getEntry("说明.txt").getName());
            assertEquals(ZipFormat.METHOD_STORE, jdk.getEntry("说明.txt").getMethod());
            assertEquals(ZipFormat.METHOD_DEFLATE, jdk.getEntry("data/bin.bin").getMethod());
            assertArrayEquals(text, jdk.getInputStream(jdk.getEntry("说明.txt")).readAllBytes());
            assertArrayEquals(binary, jdk.getInputStream(jdk.getEntry("data/bin.bin")).readAllBytes());
        }
        try (ZipReader reader = new ZipReader(zip)) {
            assertEquals(3, reader.entries().size());
            assertEquals("标准归档注释", reader.comment());
            ZipEntryMeta first = reader.entries().get(0);
            assertEquals("条目注释", first.comment());
            assertEquals(dosTime, first.dosTime());
            assertArrayEquals(extra, first.extra());
            assertEquals(ZipFormat.METHOD_STORE, first.actualMethod());
            assertArrayEquals(text, reader.readAll(first, null));
            assertArrayEquals(binary, reader.readAll(reader.entries().get(1), null));
            assertEquals(0, reader.readAll(reader.entries().get(2), null).length);
        }
        File out = dir.resolve("out-standard").toFile();
        assertTrue(ExtractorFactory.getExtractor("standard.zip").extract(zip, out), "标准归档必须能经门户解压");
        assertArrayEquals(text, Files.readAllBytes(out.toPath().resolve("说明.txt")));
        assertArrayEquals(binary, Files.readAllBytes(out.toPath().resolve("data").resolve("bin.bin")));
        assertEquals(0, Files.size(out.toPath().resolve("empty.txt")));
    }

    /**
     * 加密/解密：ZipCrypto 的 DEFLATE 流式顺序读（data descriptor 不被解密流吞掉）、
     * 错误密码/缺失密码拒绝、AES 认证码被篡改必须报错。
     */
    @Test
    void encryptedDeflatedStreamAndTamperDetection(@TempDir Path dir) throws Exception {
        byte[] payload = bytes(120_000, 77);

        // ZipCrypto + DEFLATE（data descriptor）：ZipStreamReader 顺序读
        File crypto = dir.resolve("crypto-deflate.zip").toFile();
        try (ZipWriter writer = new ZipWriter(crypto)) {
            writer.password("pwd123", ZipWriter.Encryption.ZIP_CRYPTO).add(payload, "c.bin");
        }
        try (ZipStreamReader reader = new ZipStreamReader(Files.newInputStream(crypto.toPath()), "pwd123")) {
            ZipEntryMeta meta = reader.nextEntry();
            assertNotNull(meta);
            assertEquals(ZipFormat.METHOD_DEFLATE, meta.actualMethod());
            assertArrayEquals(payload, readAllStream(reader), "ZipCrypto+DEFLATE 流式读必须逐字节一致");
            org.junit.jupiter.api.Assertions.assertNull(reader.nextEntry());
        }
        assertThrows(IOException.class, () -> {
            try (ZipStreamReader bad = new ZipStreamReader(Files.newInputStream(crypto.toPath()), "bad-password")) {
                bad.nextEntry();
                readAllStream(bad);
            }
        }, "ZipCrypto 错误密码必须被流式读拒绝");
        try (ZipReader reader = new ZipReader(crypto)) {
            assertThrows(IOException.class, () -> reader.readAll(reader.entries().get(0), null),
                    "缺少密码必须拒绝加密条目");
            assertThrows(IOException.class, () -> reader.readAll(reader.entries().get(0), "bad-password"),
                    "ZipCrypto 错误密码必须被 ZipReader 拒绝");
            assertArrayEquals(payload, reader.readAll(reader.entries().get(0), "pwd123"));
        }

        // AES：默认 DEFLATE 走 ZipReader；STORE 版本可做流式读并验证认证码篡改检测
        File aesDeflate = dir.resolve("aes-deflate.zip").toFile();
        try (ZipWriter writer = new ZipWriter(aesDeflate)) {
            writer.password("pwd123", ZipWriter.Encryption.AES256).add(payload, "a.bin");
        }
        try (ZipReader reader = new ZipReader(aesDeflate)) {
            assertArrayEquals(payload, reader.readAll(reader.entries().get(0), "pwd123"));
            assertThrows(IOException.class, () -> reader.readAll(reader.entries().get(0), "bad"),
                    "AES 错误密码必须拒绝");
        }

        File aesStore = dir.resolve("aes-store.zip").toFile();
        try (ZipWriter writer = new ZipWriter(aesStore)) {
            writer.level(0).password("pwd123", ZipWriter.Encryption.AES256).add(payload, "s.bin");
        }
        byte[] raw = Files.readAllBytes(aesStore.toPath());
        // 本地头 30 + 名字 5 + extra（AES 11）+ salt(16)+verifier(2)，翻密文中间一字节
        int dataStart = 30 + "s.bin".length() + 11 + 16 + 2;
        raw[dataStart + 10] ^= 0x01;
        File tampered = dir.resolve("aes-tampered.zip").toFile();
        Files.write(tampered.toPath(), raw);
        try (ZipReader reader = new ZipReader(tampered)) {
            IOException failure = assertThrows(IOException.class,
                    () -> reader.readAll(reader.entries().get(0), "pwd123"),
                    "AES 密文被篡改必须认证失败");
            assertTrue(failure.getMessage().contains("AES"), "报错应指出 AES 认证失败：" + failure.getMessage());
        }
    }

    /**
     * zip4j 写的 ZipCrypto（传统密码）加密归档，自研 ZipReader / ZipStreamReader / 门户都必须能读，
     * 错误密码必须拒绝。
     */
    @Test
    void zip4jZipCryptoEncryptedArchiveInterop(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("vault.txt");
        Files.writeString(source, "zip4j-standard-encrypted");
        File zip = dir.resolve("zip4j-standard.zip").toFile();
        ZipParameters parameters = new ZipParameters();
        parameters.setEncryptFiles(true);
        parameters.setEncryptionMethod(EncryptionMethod.ZIP_STANDARD);
        try (net.lingala.zip4j.ZipFile zipFile =
                     new net.lingala.zip4j.ZipFile(zip, "pwd123".toCharArray())) {
            zipFile.addFile(source.toFile(), parameters);
        }
        try (ZipReader reader = new ZipReader(zip)) {
            assertEquals(1, reader.entries().size());
            assertArrayEquals("zip4j-standard-encrypted".getBytes(StandardCharsets.UTF_8),
                    reader.readAll(reader.entries().get(0), "pwd123"));
            assertThrows(IOException.class, () -> reader.readAll(reader.entries().get(0), "wrong"));
        }
        try (ZipStreamReader reader = new ZipStreamReader(Files.newInputStream(zip.toPath()), "pwd123")) {
            assertEquals("vault.txt", reader.nextEntry().name());
            assertEquals("zip4j-standard-encrypted", new String(readAllStream(reader), StandardCharsets.UTF_8));
        }
        ZipExtractor extractor = (ZipExtractor) ExtractorFactory.getExtractor("zip4j-standard.zip");
        File out = dir.resolve("out-zip4j-standard").toFile();
        assertFalse(extractor.extract(zip, dir.resolve("out-zip4j-standard-bad").toFile(), "wrong"));
        assertTrue(extractor.extract(zip, out, "pwd123"));
        assertEquals("zip4j-standard-encrypted", Files.readString(out.toPath().resolve("vault.txt")));
    }

    /**
     * 分卷 + 加密（ZipCrypto / AES256）：ZipReader、门户解压正确密码成功、错误密码失败。
     */
    @Test
    void encryptedSplitArchivesRoundTrip(@TempDir Path dir) throws Exception {
        byte[] payload = bytes(150_000, 501);
        for (ZipWriter.Encryption encryption : new ZipWriter.Encryption[]{
                ZipWriter.Encryption.ZIP_CRYPTO, ZipWriter.Encryption.AES256}) {
            String name = "enc-split-" + encryption;
            File zip = dir.resolve(name + ".zip").toFile();
            try (ZipWriter writer = new ZipWriter(zip)) {
                writer.password("s3cret", encryption).splitSize(65536L).add(payload, "secret.bin");
            }
            assertTrue(Files.exists(dir.resolve(name + ".z01")), encryption + " 分卷必须产生 .z01");
            try (ZipReader reader = new ZipReader(zip)) {
                assertEquals(1, reader.entries().size(), encryption + " 分卷归档条目数");
                assertArrayEquals(payload, reader.readAll(reader.entries().get(0), "s3cret"),
                        encryption + " 分卷加密内容必须逐字节一致");
                assertThrows(IOException.class, () -> reader.readAll(reader.entries().get(0), "wrong"),
                        encryption + " 分卷错误密码必须拒绝");
            }
            ZipExtractor extractor = (ZipExtractor) ExtractorFactory.getExtractor(name + ".zip");
            assertFalse(extractor.extract(zip, dir.resolve("out-" + name + "-bad").toFile(), "wrong"),
                    encryption + " 分卷错误密码不得解压");
            File out = dir.resolve("out-" + name).toFile();
            assertTrue(extractor.extract(zip, out, "s3cret"), encryption + " 分卷正确密码必须解压");
            assertArrayEquals(payload, Files.readAllBytes(out.toPath().resolve("secret.bin")));
        }
    }

    /**
     * 分卷多条目（普通与强制 Zip64）：跨卷条目、目录、空条目、中文名、注释/extra/DOS 时间、
     * STORE/DEFLATE 混合，ZipReader 与门户解压结果一致。
     */
    @Test
    void splitArchiveWithMultipleEntriesAndZip64(@TempDir Path dir) throws Exception {
        byte[] small = "分卷小条目存明文".getBytes(StandardCharsets.UTF_8);
        byte[] big = bytes(200_000, 601);
        byte[] extra = {(byte) 0xCA, (byte) 0xFE, 0x04, 0x00, 0x0A, 0x0B, 0x0C, 0x0D};
        int dosTime = ZipFormat.dosDateTime(java.time.LocalDateTime.of(2024, 5, 6, 7, 8, 10));

        for (boolean zip64 : new boolean[]{false, true}) {
            String name = zip64 ? "split-meta-z64" : "split-meta";
            File zip = dir.resolve(name + ".zip").toFile();
            try (ZipWriter writer = new ZipWriter(zip)) {
                if (zip64) {
                    writer.zip64(true);
                }
                writer.comment("分卷归档注释");
                writer.splitSize(65536L);
                writer.add(small, "说明/小.txt", new ZipWriter.EntryOptions("分卷条目注释", dosTime, extra,
                        0x81A40000L, ZipFormat.METHOD_STORE));
                writer.addDirectory("目录/");
                writer.add(big, "目录/big.bin", new ZipWriter.EntryOptions(null, null, null, 0,
                        ZipFormat.METHOD_DEFLATE));
                writer.add(new byte[0], "空.txt");
            }
            assertTrue(Files.exists(dir.resolve(name + ".z01")), name + " 必须生成 .z01");
            assertTrue(Files.exists(dir.resolve(name + ".z02")), name + " 必须生成 .z02（跨三卷）");

            try (ZipReader reader = new ZipReader(zip)) {
                assertEquals(4, reader.entries().size(), name + " 条目数");
                assertEquals("分卷归档注释", reader.comment(), name + " 归档注释");
                ZipEntryMeta first = reader.entries().get(0);
                assertEquals("说明/小.txt", first.name());
                assertEquals("分卷条目注释", first.comment());
                assertEquals(dosTime, first.dosTime());
                byte[] storedExtra = first.extra();
                assertArrayEquals(extra, Arrays.copyOf(storedExtra, extra.length),
                        name + " 自定义 extra（Zip64 时会追加 Zip64 extra）");
                assertEquals(zip64 ? extra.length + 28 : extra.length, storedExtra.length,
                        name + " extra 总长度");
                assertEquals(0x81A40000L, first.externalAttributes());
                assertEquals(ZipFormat.METHOD_STORE, first.actualMethod());
                assertTrue(reader.entries().get(1).directory(), "目录条目必须被识别");
                assertEquals(ZipFormat.METHOD_DEFLATE, reader.entries().get(2).actualMethod());
                assertArrayEquals(small, reader.readAll(first, null), name + " 小条目内容");
                assertArrayEquals(big, reader.readAll(reader.entries().get(2), null), name + " 跨卷大条目内容");
                assertEquals(0, reader.readAll(reader.entries().get(3), null).length, name + " 空条目");
            }
            File out = dir.resolve("out-" + name).toFile();
            assertTrue(ExtractorFactory.getExtractor(name + ".zip").extract(zip, out),
                    name + " 分卷门户解压必须成功");
            assertArrayEquals(small, Files.readAllBytes(out.toPath().resolve("说明").resolve("小.txt")));
            assertArrayEquals(big, Files.readAllBytes(out.toPath().resolve("目录").resolve("big.bin")));
            assertEquals(0, Files.size(out.toPath().resolve("空.txt")));
        }
    }

    /**
     * 分卷参数边界：文件模式最小 64KB，输出流模式不可分卷。
     */
    @Test
    void splitArchiveConfigurationValidation(@TempDir Path dir) throws Exception {
        File zip = dir.resolve("invalid-split.zip").toFile();
        try (ZipWriter writer = new ZipWriter(zip)) {
            assertThrows(IllegalArgumentException.class, () -> writer.splitSize(1024L),
                    "小于 64KB 的分卷大小必须拒绝");
        }
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        try (ZipWriter writer = new ZipWriter(buffer)) {
            assertThrows(IllegalStateException.class, () -> writer.splitSize(65536L),
                    "写到输出流时不能分卷");
        }
    }

    /**
     * zip4j 写的 AES-128（AE-1）加密归档：ZipReader / ZipStreamReader 都要能读且错误密码拒绝。
     * （AES-192 的生成端 zip4j 2.11.6 自身报 Invalid AES key strength，无法做外部夹具。）
     */
    @Test
    void zip4jAes128EncryptedArchiveInterop(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("aes128.txt");
        Files.writeString(source, "aes-128-payload");
        File zip = dir.resolve("zip4j-aes128.zip").toFile();
        ZipParameters parameters = new ZipParameters();
        parameters.setEncryptFiles(true);
        parameters.setEncryptionMethod(EncryptionMethod.AES);
        parameters.setAesKeyStrength(AesKeyStrength.KEY_STRENGTH_128);
        try (net.lingala.zip4j.ZipFile zipFile =
                     new net.lingala.zip4j.ZipFile(zip, "pwd123".toCharArray())) {
            zipFile.addFile(source.toFile(), parameters);
        }
        try (ZipReader reader = new ZipReader(zip)) {
            ZipEntryMeta meta = reader.entries().get(0);
            assertEquals(1, meta.aesStrength(), "AES-128 强度标记应为 1（AE-1）");
            assertTrue(meta.aes(), "应识别为 AES 条目");
            assertArrayEquals("aes-128-payload".getBytes(StandardCharsets.UTF_8),
                    reader.readAll(meta, "pwd123"));
            assertThrows(IOException.class, () -> reader.readAll(meta, "wrong"));
        }
        try (ZipStreamReader reader = new ZipStreamReader(Files.newInputStream(zip.toPath()), "pwd123")) {
            assertEquals("aes128.txt", reader.nextEntry().name());
            assertEquals("aes-128-payload", new String(readAllStream(reader), StandardCharsets.UTF_8));
        }
        assertThrows(IOException.class, () -> {
            try (ZipStreamReader reader = new ZipStreamReader(Files.newInputStream(zip.toPath()), "wrong")) {
                reader.nextEntry();
                readAllStream(reader);
            }
        }, "AES-128 错误密码必须被流式读拒绝");
    }

    /**
     * ZipWriter 参数校验、终态与目录选项：非法等级/注释/密码、写入后禁止改配置、
     * finish 幂等、结束后禁止再写条目；addDirectory 自定义注释/extra/DOS 时间；
     * add(File) 自动条目名；符号链接外部属性识别。
     */
    @Test
    void writerValidationAndEdgeCases(@TempDir Path dir) throws Exception {
        byte[] extra = {(byte) 0xCA, (byte) 0xFE, 0x04, 0x00, 0x05, 0x06, 0x07, 0x08};
        int dosTime = ZipFormat.dosDateTime(java.time.LocalDateTime.of(2024, 5, 6, 7, 8, 10));
        File zip = dir.resolve("validation.zip").toFile();
        try (ZipWriter writer = new ZipWriter(zip)) {
            assertThrows(IllegalArgumentException.class, () -> writer.level(-2), "等级下越界必须拒绝");
            assertThrows(IllegalArgumentException.class, () -> writer.level(10), "等级上越界必须拒绝");
            assertThrows(IllegalArgumentException.class, () -> writer.password("", ZipWriter.Encryption.AES256),
                    "加密必须有密码");
            assertThrows(IllegalArgumentException.class, () -> writer.comment("c".repeat(65536)),
                    "归档注释超 65535 字节必须拒绝");
            writer.comment("校验归档");
            writer.addDirectory("目录", new ZipWriter.EntryOptions("目录注释", dosTime, extra, 0x41ED0000L));
            assertThrows(IllegalStateException.class, () -> writer.level(1), "写入后禁止改等级");
            assertThrows(IllegalStateException.class, () -> writer.password("p", ZipWriter.Encryption.ZIP_CRYPTO),
                    "写入后禁止改密码");
            assertThrows(IllegalStateException.class, () -> writer.zip64(true), "写入后禁止改 Zip64 开关");
            assertThrows(IllegalStateException.class, () -> writer.splitSize(65536L), "写入后禁止改分卷");
            writer.add("edge-data".getBytes(StandardCharsets.UTF_8), "a.txt");
            writer.finish();
            writer.finish(); // 幂等
            assertThrows(IOException.class, () -> writer.add("x".getBytes(StandardCharsets.UTF_8), "late.txt"),
                    "归档结束后不能再 add 条目");
        }
        try (ZipReader reader = new ZipReader(zip)) {
            assertEquals("校验归档", reader.comment());
            assertEquals(2, reader.entries().size());
            ZipEntryMeta dirMeta = reader.entries().get(0);
            assertEquals("目录/", dirMeta.name());
            assertTrue(dirMeta.directory());
            assertEquals("目录注释", dirMeta.comment());
            assertEquals(dosTime, dirMeta.dosTime());
            assertArrayEquals(extra, dirMeta.extra());
            assertEquals(0x41ED0000L, dirMeta.externalAttributes());
            assertEquals(0x41ED, dirMeta.unixMode());
            assertFalse(dirMeta.symbolicLink());
            assertArrayEquals("edge-data".getBytes(StandardCharsets.UTF_8),
                    reader.readAll(reader.entries().get(1), null));
        }

        // add(File) 自动条目名 + 符号链接外部属性识别（0xA000 文件类型）
        Path source = dir.resolve("auto-name.txt");
        Files.writeString(source, "auto");
        File fileZip = dir.resolve("auto-file.zip").toFile();
        try (ZipWriter writer = new ZipWriter(fileZip)) {
            writer.add(source.toFile());
            writer.add("target-path".getBytes(StandardCharsets.UTF_8), "link",
                    new ZipWriter.EntryOptions(null, null, null, 0xA1FF0000L));
        }
        try (ZipReader reader = new ZipReader(fileZip)) {
            assertEquals("auto-name.txt", reader.entries().get(0).name());
            assertArrayEquals("auto".getBytes(StandardCharsets.UTF_8),
                    reader.readAll(reader.entries().get(0), null));
            ZipEntryMeta link = reader.entries().get(1);
            assertEquals(0xA1FF, link.unixMode());
            assertTrue(link.symbolicLink(), "外部属性高 16 位 0xA000 必须识别为符号链接条目");
            assertEquals("ZipEntryMeta[link, method=8, size=11]", link.toString());
        }
    }

    /**
     * 读取端边界：ZipReader.open 无密码重载 / size() / entries() 只读 / close 幂等；
     * ZipStreamReader 长度为 0、带偏移读取、close 幂等。
     */
    @Test
    void readerEdgeCases(@TempDir Path dir) throws Exception {
        File zip = dir.resolve("reader-edges.zip").toFile();
        byte[] payload = "edge-stream-payload".getBytes(StandardCharsets.UTF_8);
        try (ZipWriter writer = new ZipWriter(zip)) {
            writer.add(payload, "edge.txt");
        }
        try (ZipReader reader = new ZipReader(zip)) {
            assertEquals(zip.length(), reader.size(), "size 必须等于逻辑流大小");
            assertThrows(UnsupportedOperationException.class, () -> reader.entries().clear(),
                    "entries 必须是只读视图");
            ZipEntryMeta meta = reader.entries().get(0);
            try (java.io.InputStream input = reader.open(meta)) {
                assertArrayEquals(payload, input.readAllBytes());
            }
        }
        try (ZipReader reader = new ZipReader(zip)) {
            reader.close();
            reader.close(); // 幂等
        }

        try (ZipStreamReader reader = new ZipStreamReader(Files.newInputStream(zip.toPath()))) {
            assertEquals("edge.txt", reader.nextEntry().name());
            byte[] empty = new byte[0];
            assertEquals(0, reader.read(empty, 0, 0), "length=0 必须返回 0");
            byte[] buffer = new byte[32];
            int first = reader.read(buffer, 5, 4);
            assertEquals(4, first);
            assertEquals("edge", new String(buffer, 5, 4, StandardCharsets.UTF_8));
            byte[] rest = readAllStream(reader);
            assertEquals(payload.length - 4, rest.length);
            assertArrayEquals(Arrays.copyOfRange(payload, 4, payload.length), rest);
            org.junit.jupiter.api.Assertions.assertNull(reader.nextEntry());
        }
        ZipStreamReader closable = new ZipStreamReader(Files.newInputStream(zip.toPath()));
        closable.close();
        closable.close(); // 幂等
    }

    /**
     * 路径逃逸：Windows 盘符绝对/相对路径与越界目录条目都必须整体拒绝，不得在目标外落盘。
     */
    @Test
    void zipSlipWindowsDrivePathIsRejected(@TempDir Path dir) throws Exception {
        File zip = dir.resolve("drive-evil.zip").toFile();
        String[] names = {"C:\\Windows\\Temp\\evil.txt", "C:drive-relative.txt"};
        for (String name : names) {
            try (ZipWriter writer = new ZipWriter(zip)) {
                writer.add("evil".getBytes(StandardCharsets.UTF_8), name);
            }
            File out = dir.resolve("out-drive-" + Math.abs(name.hashCode())).toFile();
            assertFalse(ExtractorFactory.getExtractor("drive-evil.zip").extract(zip, out),
                    "盘符路径必须拒绝解压：" + name);
            assertFalse(Files.exists(dir.resolve("evil.txt")), "不得在目标目录外落盘：" + name);
        }

        File dirEvil = dir.resolve("dir-evil.zip").toFile();
        try (ZipWriter writer = new ZipWriter(dirEvil)) {
            writer.addDirectory("../escape-dir");
        }
        File out = dir.resolve("out-dir-evil").toFile();
        assertFalse(ExtractorFactory.getExtractor("dir-evil.zip").extract(dirEvil, out),
                "越界目录条目必须拒绝，不能只在文件条目阶段检查");
        assertFalse(Files.exists(dir.resolve("escape-dir")), "越界目录不得创建");
    }

    /**
     * WinZip AES 三档强度（AE-1/2/3）写入与读取，以及 AES + DEFLATE 的本地头尺寸预写
     * （之前 AES+DEFLATE 使用 data descriptor，导致 ZipStreamReader 无法顺序读）。
     */
    @Test
    void aesStrengthAndDeflatedStreamRead(@TempDir Path dir) throws Exception {
        byte[] payload = bytes(150_000, 808);
        for (ZipWriter.Encryption encryption : new ZipWriter.Encryption[]{
                ZipWriter.Encryption.AES128, ZipWriter.Encryption.AES192, ZipWriter.Encryption.AES256}) {
            int expectedStrength = encryption == ZipWriter.Encryption.AES128 ? 1
                    : encryption == ZipWriter.Encryption.AES192 ? 2 : 3;
            File zip = dir.resolve("aes-deflate-" + encryption + ".zip").toFile();
            try (ZipWriter writer = new ZipWriter(zip)) {
                writer.password("pwd123", encryption).add(payload, "payload.bin");
            }
            byte[] raw = Files.readAllBytes(zip.toPath());
            int flags = (raw[6] & 0xFF) | ((raw[7] & 0xFF) << 8);
            assertEquals(0, flags & ZipFormat.FLAG_DESCRIPTOR,
                    encryption + " + DEFLATE 本地头必须预写尺寸（不能带 data descriptor）");
            try (ZipReader reader = new ZipReader(zip)) {
                ZipEntryMeta meta = reader.entries().get(0);
                assertEquals(ZipFormat.METHOD_AES, meta.method());
                assertEquals(ZipFormat.METHOD_DEFLATE, meta.actualMethod());
                assertEquals(expectedStrength, meta.aesStrength(), encryption + " AES 强度标记");
                assertArrayEquals(payload, reader.readAll(meta, "pwd123"));
                assertThrows(IOException.class, () -> reader.readAll(meta, "wrong"));
            }
            try (ZipStreamReader reader = new ZipStreamReader(Files.newInputStream(zip.toPath()), "pwd123")) {
                ZipEntryMeta meta = reader.nextEntry();
                assertEquals(expectedStrength, meta.aesStrength());
                assertArrayEquals(payload, readAllStream(reader),
                        encryption + " + DEFLATE 必须能被 ZipStreamReader 顺序解密读取");
                org.junit.jupiter.api.Assertions.assertNull(reader.nextEntry());
            }
            assertThrows(IOException.class, () -> {
                try (ZipStreamReader reader = new ZipStreamReader(Files.newInputStream(zip.toPath()), "wrong")) {
                    reader.nextEntry();
                    readAllStream(reader);
                }
            }, encryption + " 错误密码必须被流式读拒绝");
            if (encryption != ZipWriter.Encryption.AES192) {
                // zip4j 2.11.6 自身不支持 192 位 AES 生成/解密，只做 128/256 的外部交叉验证
                File out = dir.resolve("out-aes-deflate-" + encryption).toFile();
                try (net.lingala.zip4j.ZipFile zipFile =
                             new net.lingala.zip4j.ZipFile(zip, "pwd123".toCharArray())) {
                    zipFile.extractAll(out.getAbsolutePath());
                }
                assertArrayEquals(payload, Files.readAllBytes(out.toPath().resolve("payload.bin")),
                        "zip4j 必须能解自研 " + encryption + " + DEFLATE 归档");
            }
        }
    }

    /**
     * 无签名的 data descriptor（去掉 0x08074b50 四字节签名，规范允许）：ZipStreamReader 仍能顺序读。
     */
    @Test
    void streamReaderReadsUnsignedDataDescriptor(@TempDir Path dir) throws Exception {
        File zip = dir.resolve("unsigned-descriptor.zip").toFile();
        byte[] payload = "unsigned-descriptor-payload".getBytes(StandardCharsets.UTF_8);
        try (ZipWriter writer = new ZipWriter(zip)) {
            writer.add(payload, "u.txt");
        }
        byte[] raw = Files.readAllBytes(zip.toPath());
        int cd = indexOf(raw, new byte[]{0x50, 0x4b, 0x01, 0x02});
        assertTrue(cd >= 16, "应能找到中央目录起始");
        int descriptor = cd - 16;
        assertEquals(ZipFormat.DATA_DESCRIPTOR, ZipFormat.signature(raw, descriptor),
                "单条目 DEFLATE 归档的中央目录前 16 字节应是带签名的 data descriptor");
        byte[] noSignature = new byte[cd - 4];
        System.arraycopy(raw, 0, noSignature, 0, descriptor);
        System.arraycopy(raw, descriptor + 4, noSignature, descriptor, cd - descriptor - 4);

        try (ZipStreamReader reader = new ZipStreamReader(new java.io.ByteArrayInputStream(noSignature))) {
            ZipEntryMeta meta = reader.nextEntry();
            assertEquals("u.txt", meta.name());
            assertArrayEquals(payload, readAllStream(reader), "无签名描述符也必须正确收口并校验 CRC");
            org.junit.jupiter.api.Assertions.assertNull(reader.nextEntry());
        }
    }

    /**
     * 分卷缺卷（中间卷丢失）不得抛未受检异常：门户解压返回 false，ZipReader 明确报 IOException。
     */
    @Test
    void splitArchiveMissingVolumeFailsGracefully(@TempDir Path dir) throws Exception {
        File zip = dir.resolve("split-missing.zip").toFile();
        try (ZipWriter writer = new ZipWriter(zip)) {
            writer.splitSize(65536L).add(bytes(200_000, 909), "big.bin");
        }
        assertTrue(Files.exists(dir.resolve("split-missing.z02")), "夹具必须产生 .z02");
        Files.delete(dir.resolve("split-missing.z02"));
        File out = dir.resolve("out-split-missing").toFile();
        assertFalse(ExtractorFactory.getExtractor("split-missing.zip").extract(zip, out),
                "缺中间卷必须返回解压失败而不是成功/未受检异常");
        try {
            try (ZipReader reader = new ZipReader(zip)) {
                assertThrows(IOException.class, () -> reader.readAll(reader.entries().get(0), null),
                        "缺卷读取必须抛 IOException");
            }
        } catch (IOException expectedOnOpen) {
            // 打开时即发现缺卷也属于可读失败
        }
    }

    /**
     * 独立实现（Python cryptography 按 WinZip AES 规范手工生成：PBKDF2-HMAC-SHA1 1000 次 +
     * 小端计数器 AES-ECB-CTR + HMAC-SHA1 前 10 字节）生成的 AES-192（strength=2 / AE-3）夹具，
     * 自研 ZipReader / ZipStreamReader 必须能解密（补足 zip4j 不支持 192 位的外部交叉验证）。
     */
    @Test
    void independentAes192FixtureIsReadable(@TempDir Path dir) throws Exception {
        String expected = "independent AES-192 WinZip fixture 中文内容";
        byte[] archive = java.util.Base64.getDecoder().decode(
                "UEsDBDMAAQhjAEs6IVgAAAAASAAAAC8AAAAQAAsA54us56uLQUVTMTkyLnR4dAGZBwACAEFFAggAEBESExQVFhcYGRobSY6Fd8iC+YLWhpZyvY0Ysb0t9LgQXgAHY8Ox9R6L3PXtro8apcjTISYRrALR//2wEZOBzzvnkWNoCZPCUEsBAj8DMwABCGMASzohWAAAAABIAAAALwAAABAACwAAAAAAAAAAAAAAAAAAAOeLrOeri0FFUzE5Mi50eHQBmQcAAgBBRQIIAFBLBQYAAAAAAQABAEkAAACBAAAAAAA=");
        File zip = dir.resolve("independent-aes192.zip").toFile();
        Files.write(zip.toPath(), archive);
        byte[] plain = expected.getBytes(StandardCharsets.UTF_8);
        try (ZipReader reader = new ZipReader(zip)) {
            ZipEntryMeta meta = reader.entries().get(0);
            assertEquals("独立AES192.txt", meta.name());
            assertEquals(ZipFormat.METHOD_AES, meta.method());
            assertEquals(ZipFormat.METHOD_DEFLATE, meta.actualMethod());
            assertEquals(2, meta.aesStrength(), "AE-3 / AES-192 strength 字节应为 2");
            assertEquals(plain.length, meta.size());
            assertArrayEquals(plain, reader.readAll(meta, "pwd123"),
                    "独立生成的 AES-192 夹具必须能被 ZipReader 解密");
            assertThrows(IOException.class, () -> reader.readAll(meta, "wrong"),
                    "独立 AES-192 夹具错误密码必须拒绝");
        }
        try (ZipStreamReader reader = new ZipStreamReader(Files.newInputStream(zip.toPath()), "pwd123")) {
            ZipEntryMeta meta = reader.nextEntry();
            assertEquals("独立AES192.txt", meta.name());
            assertEquals(2, meta.aesStrength());
            assertArrayEquals(plain, readAllStream(reader),
                    "独立生成的 AES-192 夹具必须能被 ZipStreamReader 顺序解密");
            org.junit.jupiter.api.Assertions.assertNull(reader.nextEntry());
        }
        assertThrows(IOException.class, () -> {
            try (ZipStreamReader reader = new ZipStreamReader(Files.newInputStream(zip.toPath()), "wrong")) {
                reader.nextEntry();
                readAllStream(reader);
            }
        }, "独立 AES-192 夹具错误密码必须被流式读拒绝");
    }

    /**
     * 超过 4GB 的 64 位尺寸字段（Zip64 extra 的 8 字节未压缩尺寸）：修改夹具声明的未压缩尺寸为 5GB，
     * ZipReader / ZipStreamReader 必须正确解析 64 位 size 并按实际压缩数据读出（不按 32 位截断）。
     */
    @Test
    void zip64LargeSizeFieldsAreParsed(@TempDir Path dir) throws Exception {
        byte[] payload = "z64-size-payload".getBytes(StandardCharsets.UTF_8);
        long claimedSize = 5_000_000_000L;
        File base = dir.resolve("z64-size-base.zip").toFile();
        try (ZipWriter writer = new ZipWriter(base)) {
            writer.zip64(true).level(0).add(payload, "big.bin");
        }
        byte[] raw = Files.readAllBytes(base.toPath());
        int nameLen = ZipFormat.u16(raw, 26);
        int extraLen = ZipFormat.u16(raw, 28);
        int localExtra = 30 + nameLen;
        assertTrue(extraLen >= 20);
        assertEquals(ZipFormat.EXTRA_ZIP64, ZipFormat.u16(raw, localExtra));
        ZipFormat.putU64(raw, localExtra + 4, claimedSize);

        int cd = indexOf(raw, new byte[]{0x50, 0x4b, 0x01, 0x02});
        assertTrue(cd > 0);
        int cdNameLen = ZipFormat.u16(raw, cd + 28);
        int cdExtraLen = ZipFormat.u16(raw, cd + 30);
        assertTrue(cdExtraLen >= 28);
        int cdExtra = cd + 46 + cdNameLen;
        assertEquals(ZipFormat.EXTRA_ZIP64, ZipFormat.u16(raw, cdExtra));
        ZipFormat.putU64(raw, cdExtra + 4, claimedSize);
        File patched = dir.resolve("z64-size.zip").toFile();
        Files.write(patched.toPath(), raw);

        try (ZipReader reader = new ZipReader(patched)) {
            ZipEntryMeta meta = reader.entries().get(0);
            assertEquals(claimedSize, meta.size(), "Zip64 64 位未压缩尺寸不能被截断为 32 位");
            assertEquals(payload.length, meta.compressedSize());
            assertArrayEquals(payload, reader.readAll(meta, null));
        }
        try (ZipStreamReader reader = new ZipStreamReader(Files.newInputStream(patched.toPath()))) {
            ZipEntryMeta meta = reader.nextEntry();
            assertEquals(claimedSize, meta.size(), "流式读也必须解析本地 Zip64 extra 的 64 位尺寸");
            assertArrayEquals(payload, readAllStream(reader));
        }
        try (java.util.zip.ZipFile jdk = new java.util.zip.ZipFile(patched)) {
            assertEquals(claimedSize, jdk.getEntry("big.bin").getSize(), "JDK 也必须读到同一 64 位尺寸");
        }
    }

    /**
     * 超过 4GB 的条目定位（真实稀疏文件）：在 5GB 偏移处放置归档，ZipReader 与 JDK ZipFile 都要能定位并读取。
     * Windows 下用 fsutil 标记稀疏文件避免占 5GB 磁盘；非 Windows 由文件系统自动稀疏。
     */
    @Test
    void largeSparseOffsetArchiveIsReadable(@TempDir Path dir) throws Exception {
        byte[] payload = "sparse-offset-content".getBytes(StandardCharsets.UTF_8);
        File small = dir.resolve("small.zip").toFile();
        try (ZipWriter writer = new ZipWriter(small)) {
            writer.comment("稀疏偏移");
            writer.add(payload, "offset.txt");
        }
        byte[] zipBytes = Files.readAllBytes(small.toPath());
        long prefix = 5_000_000_000L; // > 4GB
        Path sparse = dir.resolve("sparse-offset.zip");
        Files.createFile(sparse);
        if (System.getProperty("os.name", "").toLowerCase().contains("win")) {
            Process process = new ProcessBuilder("fsutil", "sparse", "setflag", sparse.toString())
                    .redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int code = process.waitFor();
            org.junit.jupiter.api.Assumptions.assumeTrue(code == 0,
                    "当前环境无法设置稀疏文件（fsutil）：" + output);
        }
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(sparse.toFile(), "rw")) {
            raf.setLength(prefix + zipBytes.length);
            raf.seek(prefix);
            raf.write(zipBytes);
        }
        assertTrue(Files.size(sparse) > 5_000_000_000L, "稀疏文件长度必须超过 5GB");

        try (ZipReader reader = new ZipReader(sparse.toFile())) {
            assertEquals(1, reader.entries().size());
            assertEquals("稀疏偏移", reader.comment());
            assertArrayEquals(payload, reader.readAll(reader.entries().get(0), null),
                    "5GB 偏移处的条目必须能通过长整型偏移定位并读出");
        }
        try (java.util.zip.ZipFile jdk = new java.util.zip.ZipFile(sparse.toFile())) {
            assertEquals(payload.length, jdk.getEntry("offset.txt").getSize());
            assertArrayEquals(payload, jdk.getInputStream(jdk.getEntry("offset.txt")).readAllBytes(),
                    "JDK ZipFile 也能读取同一 5GB 偏移归档");
        }
    }

    private static byte[] readAllStream(ZipStreamReader reader) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = reader.read(buffer, 0, buffer.length)) > 0) {
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }
}
