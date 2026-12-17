package com.chua.common.support.network.download.extractor;

import com.chua.common.support.spi.ServiceProvider;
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
        for (String expected : new String[]{"ZIP", "TAR", "TAR.GZ", "TGZ", "GZ"}) {
            assertTrue(names.contains(expected), "注册表必须含 " + expected + "，实际 " + names);
        }
        Extractor zip = ExtractorFactory.getExtractor("sample.ZIP");
        assertNotNull(zip, "zip 文件名（大小写不敏感）必须命中解压器");
        assertEquals(ZipExtractor.class, zip.getClass());
        assertTrue(zip.supports("a.zip"));
        assertFalse(zip.supports("a.tar.gz"), "zip 解压器不得认领 tar.gz");
        assertEquals("sample", zip.getBaseName("sample.zip"));
        assertEquals("a.tar", ExtractorFactory.getExtractor("a.tar.gz").getBaseName("a.tar.gz"),
                "tar.gz 的 baseName 必须剥掉双层扩展名");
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
}
