package com.chua.common.support.network.download.extractor;

import com.chua.common.support.spi.ServiceProvider;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Extractor} 门户测试：工厂按名分发与四格式真实解压。
 *
 * <p>门户入口 = {@link ExtractorFactory#getExtractor(String)} /
 * {@link ExtractorFactory#extract(File, File, boolean, String)}（线程安全、已解压跳过）；
 * 源文件均为测试内真实生成的 zip/gz（{@link ZipOutputStream}/{@link GZIPOutputStream}），
 * 解压产物逐字节回读。断言落在「注册表、supports/baseName、zip 嵌套条目、gz 单文件、
 * Zip Slip 越界整体拒绝且不落盘、工厂建目录删源、未知格式回原文件、缺文件回 null」上。</p>
 */
class ExtractorTest {

    private static Path zipWithEntries(Path dir, String name, String... entryAndContent) throws Exception {
        Path zip = dir.resolve(name);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (int i = 0; i < entryAndContent.length; i += 2) {
                zos.putNextEntry(new ZipEntry(entryAndContent[i]));
                zos.write(entryAndContent[i + 1].getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return zip;
    }

    @Test
    void allExtractorsAreRegisteredAndFactoryResolves() {
        Set<String> names = ServiceProvider.of(Extractor.class).getExtensions();
        for (String expected : new String[]{"ZIP", "TAR", "TAR.GZ", "TGZ", "GZ", "BZ2", "TAR.BZ2", "TBZ2", "TBZ"}) {
            assertTrue(names.contains(expected), "注册表必须含 " + expected + "，实际 " + names);
        }
        Extractor zip = ExtractorFactory.getExtractor("sample.ZIP");
        assertNotNull(zip, "zip 文件名（大小写不敏感）必须命中解压器");
        assertEquals(ZipExtractor.class, zip.getClass());
        assertTrue(zip.supports("a.zip"));
        assertFalse(zip.supports("a.tar.gz"), "zip 解压器不得认领 tar.gz");
        assertEquals("sample", zip.getBaseName("sample.zip"));
        Extractor tarGz = ExtractorFactory.getExtractor("a.tar.gz");
        assertEquals(TarGzExtractor.class, tarGz.getClass(),
                ".tar.gz 必须命中 tar 感知实现（TarGzExtractor order=10 高于 GZipExtractor）");
        assertEquals("a", tarGz.getBaseName("a.tar.gz"), "tar.gz 的 baseName 必须剥掉双层扩展名");
        assertEquals("data.txt", ExtractorFactory.getExtractor("data.txt.gz").getBaseName("data.txt.gz"),
                "纯 .gz 仍只剥一层，不得被 tar.gz 实现抢走");
        assertNull(ExtractorFactory.getExtractor("x.rar"), "未知格式必须返回 null");
        assertFalse(ExtractorFactory.isSupported("x.rar"));
        assertTrue(ExtractorFactory.isSupported("x.tgz"));
    }

    @Test
    void zipExtractsNestedEntriesByContent(@TempDir Path dir) throws Exception {
        Path zip = zipWithEntries(dir, "sample.zip", "hello.txt", "hello zip", "sub/nested.txt", "nested");
        File out = dir.resolve("out-zip").toFile();
        assertTrue(ExtractorFactory.getExtractor("sample.zip").extract(zip.toFile(), out),
                "zip 解压必须成功");
        assertEquals("hello zip", Files.readString(out.toPath().resolve("hello.txt")));
        assertEquals("nested", Files.readString(out.toPath().resolve("sub").resolve("nested.txt")));
    }

    @Test
    void zipSlipIsRejectedBeforeAnyExtraction(@TempDir Path dir) throws Exception {
        Path evil = zipWithEntries(dir, "evil.zip", "../evil.txt", "evil");
        File out = dir.resolve("out-evil").toFile();
        assertFalse(ExtractorFactory.getExtractor("evil.zip").extract(evil.toFile(), out),
                "含 ../ 越界条目的 zip 必须整体拒绝返回 false");
        assertFalse(Files.exists(dir.resolve("evil.txt")), "越界文件不得落盘到目标外");
    }

    @Test
    void gzipExtractsSingleFileByContent(@TempDir Path dir) throws Exception {
        Path gz = dir.resolve("data.txt.gz");
        try (GZIPOutputStream g = new GZIPOutputStream(Files.newOutputStream(gz))) {
            g.write("gzipped-text".getBytes(StandardCharsets.UTF_8));
        }
        File out = dir.resolve("out-gz").toFile();
        assertTrue(ExtractorFactory.getExtractor("data.txt.gz").extract(gz.toFile(), out));
        assertEquals("gzipped-text", Files.readString(out.toPath().resolve("data.txt")));
    }

    @Test
    void factoryExtractCreatesBaseDirAndDeletesSourceWhenNotKept(@TempDir Path dir) throws Exception {
        Path zip = zipWithEntries(dir, "second.zip", "f.txt", "second");
        File extracted = ExtractorFactory.extract(zip.toFile(), dir.resolve("factory-out").toFile(), false, "second.zip");
        assertNotNull(extracted);
        assertEquals("second", extracted.getName(), "工厂必须按 baseName 建子目录");
        assertEquals("second", Files.readString(extracted.toPath().resolve("f.txt")));
        assertFalse(Files.exists(zip), "keepOriginal=false 时源文件必须被删");

        // 缺失源文件：返回 null 而不是抛错
        assertNull(ExtractorFactory.extract(dir.resolve("nope.zip").toFile(),
                dir.resolve("x").toFile(), true, "nope.zip"));
        // 未知格式：直接返回原文件（调用方自行处理）
        Path rar = dir.resolve("x.rar");
        Files.writeString(rar, "not-archive");
        assertEquals(rar.toFile(), ExtractorFactory.extract(rar.toFile(), dir.resolve("y").toFile(), true, "x.rar"));
    }

    @Test
    void entryCountAboveLimitIsRejected(@TempDir Path dir) throws Exception {
        Path bomb = dir.resolve("bomb.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(bomb))) {
            for (int i = 0; i < 5001; i++) {
                zos.putNextEntry(new ZipEntry("f" + i + ".txt"));
                zos.closeEntry();
            }
        }
        File out = dir.resolve("out-bomb").toFile();
        assertFalse(ExtractorFactory.getExtractor("bomb.zip").extract(bomb.toFile(), out),
                "条目数超过 5000 必须整体拒绝（防 zip 炸弹）");
        assertFalse(Files.exists(out.toPath().resolve("f0.txt")), "拒绝时不得写出任何条目");
    }

    @Test
    void emptyZipSucceeds(@TempDir Path dir) throws Exception {
        Path empty = dir.resolve("empty.zip");
        try (ZipOutputStream ignored = new ZipOutputStream(Files.newOutputStream(empty))) {
            // 仅写 EOCD，零条目
        }
        File out = dir.resolve("out-empty").toFile();
        assertTrue(ExtractorFactory.getExtractor("empty.zip").extract(empty.toFile(), out),
                "合法空 ZIP 必须成功（产物是空目录）");
        assertTrue(out.isDirectory());
    }

    @Test
    void explicitDirectoryEntriesAreCreated(@TempDir Path dir) throws Exception {
        Path zip = zipWithEntries(dir, "dirs.zip", "dir/", "", "dir/a.txt", "a");
        File out = dir.resolve("out-dirs").toFile();
        assertTrue(ExtractorFactory.getExtractor("dirs.zip").extract(zip.toFile(), out));
        assertTrue(Files.isDirectory(out.toPath().resolve("dir")), "显式目录条目必须建成目录");
        assertEquals("a", Files.readString(out.toPath().resolve("dir").resolve("a.txt")));
    }

    @Test
    void corruptZipReturnsFalseWithoutThrow(@TempDir Path dir) throws Exception {
        Path bad = dir.resolve("bad.zip");
        Files.writeString(bad, "not-a-zip-at-all");
        File out = dir.resolve("out-bad").toFile();
        assertFalse(ExtractorFactory.getExtractor("bad.zip").extract(bad.toFile(), out),
                "非 ZIP 内容的 .zip 必须返回 false，不得抛异常");
    }

    @Test
    void unicodeEntryNamesExtract(@TempDir Path dir) throws Exception {
        Path zip = zipWithEntries(dir, "unicode.zip", "文档/说明.txt", "中文内容");
        File out = dir.resolve("out-unicode").toFile();
        assertTrue(ExtractorFactory.getExtractor("unicode.zip").extract(zip.toFile(), out));
        assertEquals("中文内容", Files.readString(out.toPath().resolve("文档").resolve("说明.txt")));
    }

    @Test
    void targetOccupiedByRegularFileIsRejected(@TempDir Path dir) throws Exception {
        Path zip = zipWithEntries(dir, "occupied.zip", "a.txt", "a");
        Path occupied = dir.resolve("occupied");
        Files.writeString(occupied, "i-am-a-file");
        assertFalse(ExtractorFactory.getExtractor("occupied.zip").extract(zip.toFile(), occupied.toFile()),
                "目标被普通文件占用时必须返回 false（不得删掉调用方的文件）");
        assertEquals("i-am-a-file", Files.readString(occupied), "调用方文件必须原样保留");
    }

    @Test
    void exactlyMaxEntriesIsAccepted(@TempDir Path dir) throws Exception {
        Path boundary = dir.resolve("boundary.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(boundary))) {
            for (int i = 0; i < 5000; i++) {
                zos.putNextEntry(new ZipEntry("f" + i + ".txt"));
                zos.closeEntry();
            }
        }
        File out = dir.resolve("out-boundary").toFile();
        assertTrue(ExtractorFactory.getExtractor("boundary.zip").extract(boundary.toFile(), out),
                "正好 5000 条必须允许（上限是 >5000 才拒绝）");
        try (java.util.stream.Stream<Path> list = Files.list(out.toPath())) {
            assertEquals(5000L, list.count(), "5000 条必须全部落盘");
        }
    }

    @Test
    void concurrentExtractionOfSameFileIsSerialized(@TempDir Path dir) throws Exception {
        Path zip = zipWithEntries(dir, "conc.zip", "a.txt", "concurrent");
        File extractionDir = dir.resolve("factory-conc").toFile();
        int threads = 8;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        java.util.List<java.util.concurrent.Future<File>> futures = new java.util.ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() ->
                        ExtractorFactory.extract(zip.toFile(), extractionDir, true, "conc.zip")));
            }
            java.util.Set<String> results = new java.util.HashSet<>();
            for (java.util.concurrent.Future<File> future : futures) {
                File result = future.get(60, java.util.concurrent.TimeUnit.SECONDS);
                assertNotNull(result, "并发解压不得有线程拿到 null");
                results.add(result.getAbsolutePath());
            }
            assertEquals(1, results.size(), "同一压缩包的并发解压必须收敛到同一个产物目录");
        } finally {
            pool.shutdownNow();
        }
        assertEquals("concurrent",
                Files.readString(dir.resolve("factory-conc").resolve("conc").resolve("a.txt")),
                "并发后内容必须完好");
    }

    @Test
    void alreadyExtractedTargetIsSkipped(@TempDir Path dir) throws Exception {
        Path zip = zipWithEntries(dir, "skip.zip", "f.txt", "keep");
        File extractionDir = dir.resolve("factory-skip").toFile();
        File first = ExtractorFactory.extract(zip.toFile(), extractionDir, true, "skip.zip");
        assertNotNull(first);
        File second = ExtractorFactory.extract(zip.toFile(), extractionDir, true, "skip.zip");
        assertEquals(first.getAbsolutePath(), second.getAbsolutePath(), "第二次必须命中已解压跳过分支");
        assertTrue(Files.exists(zip), "keepOriginal=true 时源文件不得被删");
        assertEquals("keep", Files.readString(second.toPath().resolve("f.txt")));
    }

    @Test
    void unicodeTargetDirectoryWorks(@TempDir Path dir) throws Exception {
        Path zip = zipWithEntries(dir, "unicode-target.zip", "文档/说明.txt", "中文内容");
        File out = dir.resolve("中文目录").toFile();
        assertTrue(ExtractorFactory.getExtractor("unicode-target.zip").extract(zip.toFile(), out),
                "中文目标目录必须可创建并解压");
        assertEquals("中文内容", Files.readString(out.toPath().resolve("文档").resolve("说明.txt")));
    }

    @Test
    void factoryCleansPartialDirOnFailure(@TempDir Path dir) throws Exception {
        Path bad = dir.resolve("bad2.zip");
        Files.writeString(bad, "not-a-zip");
        File extractionDir = dir.resolve("factory-bad").toFile();
        assertNull(ExtractorFactory.extract(bad.toFile(), extractionDir, true, "bad2.zip"),
                "工厂在解压失败时必须返回 null");
        assertFalse(Files.exists(extractionDir.toPath().resolve("bad2")),
                "失败后必须清理按 baseName 建出的半解压目录");
    }

    @Test
    void tarAndTarGzExtractByContent(@TempDir Path dir) throws Exception {
        Path tar = dir.resolve("data.tar");
        writeTar(tar, "payload.txt".getBytes(StandardCharsets.US_ASCII),
                "tar-content".getBytes(StandardCharsets.UTF_8));

        File outTar = dir.resolve("out-tar").toFile();
        assertTrue(ExtractorFactory.getExtractor("data.tar").extract(tar.toFile(), outTar),
                "tar 必须能解压");
        assertEquals("tar-content", Files.readString(outTar.toPath().resolve("payload.txt")));

        // .tgz 由 TarGzExtractor 认领：gunzip + 解 tar，直接得到条目
        Path tgz = dir.resolve("data.tgz");
        try (GZIPOutputStream g = new GZIPOutputStream(Files.newOutputStream(tgz))) {
            g.write(Files.readAllBytes(tar));
        }
        File outTgz = dir.resolve("out-tgz").toFile();
        assertTrue(ExtractorFactory.getExtractor("data.tgz").extract(tgz.toFile(), outTgz),
                "tgz 必须能一次解到条目");
        assertEquals("tar-content", Files.readString(outTgz.toPath().resolve("payload.txt")));

        // .tar.gz 由 TarGzExtractor 认领（order=10）：gunzip + 解 tar，一次拿到条目，
        // 不再退化成「只 gunzip、产物是一个 data.tar」。
        Path tarGz = dir.resolve("data.tar.gz");
        try (GZIPOutputStream g = new GZIPOutputStream(Files.newOutputStream(tarGz))) {
            g.write(Files.readAllBytes(tar));
        }
        File outTarGz = dir.resolve("out-targz").toFile();
        assertTrue(ExtractorFactory.getExtractor("data.tar.gz").extract(tarGz.toFile(), outTarGz),
                "tar.gz 必须一次解到条目");
        assertEquals("tar-content", Files.readString(outTarGz.toPath().resolve("payload.txt")),
                "tar / tgz / tar.gz 三条链路内容必须一致");
        assertFalse(Files.exists(outTarGz.toPath().resolve("data.tar")), "不得再产出中间 tar 文件");
    }

    @Test
    void absolutePathEntriesAreRejected(@TempDir Path dir) throws Exception {
        // Windows 上 "/tmp/evil" 会解析成当前盘的根，C:\evil 直接是绝对路径；两者都不在目标目录下
        Path zip = zipWithEntries(dir, "absolute.zip", "/tmp/evil-abs.txt", "evil", "C:\\evil-drive.txt", "evil");
        File out = dir.resolve("out-absolute").toFile();
        assertFalse(ExtractorFactory.getExtractor("absolute.zip").extract(zip.toFile(), out),
                "绝对路径条目必须整体拒绝");
        assertFalse(Files.exists(Path.of(System.getProperty("java.io.tmpdir"), "evil-abs.txt")),
                "不得写到临时目录根");
    }

    @Test
    void backslashTraversalIsRejected(@TempDir Path dir) throws Exception {
        Path zip = zipWithEntries(dir, "backslash.zip", "..\\evil-bs.txt", "evil");
        File out = dir.resolve("out-backslash").toFile();
        assertFalse(ExtractorFactory.getExtractor("backslash.zip").extract(zip.toFile(), out),
                "反斜杠形式的 ../ 越界同样必须拒绝（Windows 上 \\ 是分隔符）");
        assertFalse(Files.exists(dir.resolve("evil-bs.txt")), "越界文件不得落到目标目录外");
    }

    @Test
    void harmlessDotSegmentsAreNormalized(@TempDir Path dir) throws Exception {
        Path zip = zipWithEntries(dir, "dots.zip", "a/../b.txt", "inside");
        File out = dir.resolve("out-dots").toFile();
        assertTrue(ExtractorFactory.getExtractor("dots.zip").extract(zip.toFile(), out),
                "仍在目标目录内的 ../ 必须被规整后放行，不能一概拒绝");
        assertEquals("inside", Files.readString(out.toPath().resolve("b.txt")),
                "条目必须规整成目标目录下的 b.txt");
        assertFalse(Files.exists(dir.resolve("a")), "不得留下中间目录");
    }

    @Test
    void tarUtf8EntryNamesExtract(@TempDir Path dir) throws Exception {
        Path tar = dir.resolve("utf8.tar");
        writeTar(tar, "文档/说明.txt".getBytes(StandardCharsets.UTF_8),
                "中文内容".getBytes(StandardCharsets.UTF_8));
        File out = dir.resolve("out-tar-utf8").toFile();
        assertTrue(ExtractorFactory.getExtractor("utf8.tar").extract(tar.toFile(), out),
                "UTF-8 条目名的 tar 必须能解压");
        assertEquals("中文内容", Files.readString(out.toPath().resolve("文档").resolve("说明.txt")),
                "UTF-8 条目名必须按原样落盘（不得逐字节当 char 解成乱码）");
    }

    @Test
    void tarLegacyNonUtf8NameFallsBackToLatin1(@TempDir Path dir) throws Exception {
        Path tar = dir.resolve("latin1.tar");
        byte[] name = new byte[]{'c', 'a', 'f', (byte) 0xE9, '.', 't', 'x', 't'};
        writeTar(tar, name, "legacy".getBytes(StandardCharsets.UTF_8));
        File out = dir.resolve("out-tar-latin1").toFile();
        assertTrue(ExtractorFactory.getExtractor("latin1.tar").extract(tar.toFile(), out),
                "非法 UTF-8 的旧包名必须回退 ISO-8859-1 而不是解压失败");
        assertEquals("legacy", Files.readString(out.toPath().resolve("café.txt")),
                "0xE9 必须按 ISO-8859-1 解成 é");
    }

    /**
     * 手写最小 ustar 包（单条目 + 两个结束空块），避免为一条测试引入 tar 库。
     *
     * @param nameBytes 条目名的原始字节（调用方自行决定 UTF-8 / 老编码）
     */
    private static void writeTar(Path target, byte[] nameBytes, byte[] payload) throws Exception {
        byte[] header = new byte[512];
        putBytes(header, 0, nameBytes);
        put(header, 100, "0000644");
        put(header, 108, "0000000");
        put(header, 116, "0000000");
        put(header, 124, String.format("%011o", payload.length));
        put(header, 136, "00000000000");
        for (int i = 148; i < 156; i++) {
            header[i] = ' ';
        }
        put(header, 156, "0");
        put(header, 257, "ustar");
        put(header, 263, "00");
        long sum = 0;
        for (byte b : header) {
            sum += (b & 0xFF);
        }
        put(header, 148, String.format("%06o", sum));
        header[154] = 0;
        header[155] = ' ';

        try (java.io.OutputStream out = Files.newOutputStream(target)) {
            out.write(header);
            out.write(payload);
            out.write(new byte[(512 - payload.length % 512) % 512]);
            out.write(new byte[512]);
            out.write(new byte[512]);
        }
    }

    private static void putBytes(byte[] buffer, int offset, byte[] value) {
        System.arraycopy(value, 0, buffer, offset, value.length);
    }

    private static void put(byte[] buffer, int offset, String value) {
        putBytes(buffer, offset, value.getBytes(StandardCharsets.US_ASCII));
    }

    @Test
    void bzip2ExtractsSingleFileByContent(@TempDir Path dir) throws Exception {
        Path bz2 = dir.resolve("data.txt.bz2");
        byte[] payload = "bzip2-text".getBytes(StandardCharsets.UTF_8);
        writeBzip2(bz2, payload);
        try (java.io.InputStream in = new com.chua.common.support.network.download.extractor.bzip2.Bzip2InputStream(
                Files.newInputStream(bz2))) {
            assertArrayEquals(payload, in.readAllBytes(), "自研 Bzip2InputStream 必须解出原始字节");
        }
        File out = dir.resolve("out-bz2").toFile();
        assertTrue(ExtractorFactory.getExtractor("data.txt.bz2").extract(bz2.toFile(), out),
                ".bz2 必须解出「去掉 .bz2」的单文件");
        assertEquals("bzip2-text", Files.readString(out.toPath().resolve("data.txt")));
    }

    @Test
    void bzip2MultiBlockAndLongRunsExtract(@TempDir Path dir) throws Exception {
        // 250KB（blockSize=1 → 100KB/块，至少 3 块） + 连续长游程，覆盖多块与 RLE1
        byte[] payload = new byte[250_000];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = i < 1000 ? (byte) 'x' : (byte) ('A' + (i % 26));
        }
        Path bz2 = dir.resolve("multi.bin.bz2");
        writeBzip2(bz2, payload, 1);
        File out = dir.resolve("out-multi").toFile();
        assertTrue(ExtractorFactory.getExtractor("multi.bin.bz2").extract(bz2.toFile(), out),
                "多块 bzip2 必须能解（含 combined CRC）");
        assertArrayEquals(payload, Files.readAllBytes(out.toPath().resolve("multi.bin")));
    }

    @Test
    void tarBz2ExtractsEntryByContent(@TempDir Path dir) throws Exception {
        Path tar = dir.resolve("payload.tar");
        writeTar(tar, "payload.txt".getBytes(StandardCharsets.US_ASCII),
                "tar-bz2".getBytes(StandardCharsets.UTF_8));
        Path tbz = dir.resolve("payload.tar.bz2");
        writeBzip2(tbz, Files.readAllBytes(tar));

        File out = dir.resolve("out-tbz").toFile();
        assertTrue(ExtractorFactory.getExtractor("payload.tar.bz2").extract(tbz.toFile(), out),
                "tar.bz2 必须一次解到条目");
        assertEquals("tar-bz2", Files.readString(out.toPath().resolve("payload.txt")));

        Path tbz2 = dir.resolve("payload.tbz2");
        Files.copy(tbz, tbz2);
        File out2 = dir.resolve("out-tbz2").toFile();
        assertTrue(ExtractorFactory.getExtractor("payload.tbz2").extract(tbz2.toFile(), out2),
                ".tbz2 别名走同一实现");
        assertEquals("tar-bz2", Files.readString(out2.toPath().resolve("payload.txt")));
    }

    @Test
    void corruptBzip2ReturnsFalseWithoutThrow(@TempDir Path dir) throws Exception {
        Path bad = dir.resolve("bad.bz2");
        Files.writeString(bad, "BZh9-not-a-real-stream");
        File out = dir.resolve("out-bad-bz2").toFile();
        assertFalse(ExtractorFactory.getExtractor("bad.bz2").extract(bad.toFile(), out),
                "损坏/伪造的 bzip2 必须返回 false");
    }

    private static void writeBzip2(Path target, byte[] data) throws Exception {
        try (BZip2CompressorOutputStream out =
                     new BZip2CompressorOutputStream(Files.newOutputStream(target))) {
            out.write(data);
        }
    }

    private static void writeBzip2(Path target, byte[] data, int blockSize) throws Exception {
        try (BZip2CompressorOutputStream out =
                     new BZip2CompressorOutputStream(Files.newOutputStream(target), blockSize)) {
            out.write(data);
        }
    }
}
