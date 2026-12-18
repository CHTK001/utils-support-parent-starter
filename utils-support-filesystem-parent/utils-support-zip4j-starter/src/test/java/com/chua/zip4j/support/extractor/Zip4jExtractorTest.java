package com.chua.zip4j.support.extractor;

import com.chua.common.support.network.download.extractor.Extractor;
import com.chua.common.support.network.download.extractor.ExtractorFactory;
import com.chua.common.support.spi.ServiceProvider;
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
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Extractor} 门户测试（zip4j 实现）：工厂优先级、普通 ZIP、加密 ZIP、Zip Slip。
 *
 * <p>门户入口 = {@link ExtractorFactory#getExtractor(String)}；本模块与 common 的 JDK 实现
 * 同时认领 {@code .zip}，因此断言「引入本模块后工厂命中 zip4j 实现」是优先级口径的真实证据。
 * 加密 ZIP 由测试内真实生成（{@link net.lingala.zip4j.ZipFile} + {@link ZipParameters}），
 * 解压产物逐字节回读；不使用 mock。</p>
 */
class Zip4jExtractorTest {

    @Test
    void sameAliasOverridesJdkImplementation() {
        Extractor byName = ServiceProvider.of(Extractor.class).getExtension("zip");
        assertNotNull(byName, "别名 zip 必须能取到实例");
        assertEquals(Zip4jExtractor.class, byName.getClass(),
                "同一别名 zip 下由 order=100 的本实现覆盖 order=0 的 JDK 实现");
        assertTrue(ServiceProvider.of(Extractor.class).getExtensions().contains("ZIP"),
                "注册表必须含 ZIP");
        assertFalse(ServiceProvider.of(Extractor.class).getExtensions().contains("ZIP4J"),
                "不得再把加密能力单列成 ZIP4J 别名（同名覆盖即可）");
    }

    @Test
    void factoryPrefersZip4jImplementationForZipFiles() {
        Extractor extractor = ExtractorFactory.getExtractor("sample.ZIP");
        assertNotNull(extractor, "zip 文件名必须命中解压器");
        assertEquals(Zip4jExtractor.class, extractor.getClass(),
                "引入本模块后 .zip 必须优先命中 zip4j 实现（order 高于 common 的 JDK 实现）");
        assertEquals("sample", extractor.getBaseName("sample.zip"));
    }

    @Test
    void plainZipExtractsNestedEntriesByContent(@TempDir Path dir) throws Exception {
        Path zip = dir.resolve("plain.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            zos.putNextEntry(new ZipEntry("hello.txt"));
            zos.write("hello zip4j".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("sub/nested.txt"));
            zos.write("nested".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }

        File out = dir.resolve("out-plain").toFile();
        assertTrue(ExtractorFactory.getExtractor("plain.zip").extract(zip.toFile(), out));
        assertEquals("hello zip4j", Files.readString(out.toPath().resolve("hello.txt")));
        assertEquals("nested", Files.readString(out.toPath().resolve("sub").resolve("nested.txt")));
    }

    @Test
    void encryptedZipRequiresPassword(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("secret.txt");
        Files.writeString(source, "top-secret");
        Path zip = dir.resolve("secret.zip");
        ZipParameters parameters = new ZipParameters();
        parameters.setEncryptFiles(true);
        parameters.setEncryptionMethod(EncryptionMethod.ZIP_STANDARD);
        try (net.lingala.zip4j.ZipFile zipFile =
                     new net.lingala.zip4j.ZipFile(zip.toFile(), "pwd123".toCharArray())) {
            zipFile.addFile(source.toFile(), parameters);
        }

        Extractor extractor = ExtractorFactory.getExtractor("secret.zip");
        assertNotNull(extractor);
        File outWithoutPassword = dir.resolve("out-nopwd").toFile();
        assertFalse(extractor.extract(zip.toFile(), outWithoutPassword),
                "加密 ZIP 未给密码必须失败，不能产出半解压结果");

        File outWithPassword = dir.resolve("out-pwd").toFile();
        assertTrue(((Zip4jExtractor) extractor).extract(zip.toFile(), outWithPassword, "pwd123"),
                "给出正确密码必须解压成功");
        assertEquals("top-secret", Files.readString(outWithPassword.toPath().resolve("secret.txt")));
    }

    @Test
    void zipSlipIsRejectedBeforeAnyExtraction(@TempDir Path dir) throws Exception {
        Path evil = dir.resolve("evil.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(evil))) {
            zos.putNextEntry(new ZipEntry("../evil.txt"));
            zos.write("evil".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }

        File out = dir.resolve("out-evil").toFile();
        assertFalse(ExtractorFactory.getExtractor("evil.zip").extract(evil.toFile(), out),
                "含 ../ 越界条目的 zip 必须整体拒绝");
        assertFalse(Files.exists(dir.resolve("evil.txt")), "越界文件不得落盘到目标外");
    }

    @Test
    void wrongPasswordIsRejected(@TempDir Path dir) throws Exception {
        Path zip = encryptedZip(dir, "wrongpwd.zip", EncryptionMethod.ZIP_STANDARD, "pwd123");
        Extractor extractor = ExtractorFactory.getExtractor("wrongpwd.zip");
        File out = dir.resolve("out-wrong").toFile();
        assertFalse(((Zip4jExtractor) extractor).extract(zip.toFile(), out, "bad-password"),
                "错误口令必须返回 false，不得抛异常或产出半解压结果");
        if (out.isDirectory()) {
            try (java.util.stream.Stream<Path> list = Files.list(out.toPath())) {
                assertEquals(0L, list.count(), "错误口令不得把任何条目写到目标目录");
            }
        }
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
    void unicodeEntryNamesExtract(@TempDir Path dir) throws Exception {
        Path zip = dir.resolve("unicode.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            zos.putNextEntry(new ZipEntry("文档/说明.txt"));
            zos.write("中文内容".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        File out = dir.resolve("out-unicode").toFile();
        assertTrue(ExtractorFactory.getExtractor("unicode.zip").extract(zip.toFile(), out));
        assertEquals("中文内容", Files.readString(out.toPath().resolve("文档").resolve("说明.txt")));
    }

    @Test
    void splitArchiveExtractsByContent(@TempDir Path dir) throws Exception {
        byte[] payload = new byte[200_000];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i % 251);
        }
        Path source = dir.resolve("big.bin");
        Files.write(source, payload);

        Path split = dir.resolve("split.zip");
        ZipParameters parameters = new ZipParameters();
        parameters.setCompressionMethod(CompressionMethod.STORE);
        try (net.lingala.zip4j.ZipFile zipFile = new net.lingala.zip4j.ZipFile(split.toFile())) {
            zipFile.createSplitZipFile(java.util.Collections.singletonList(source.toFile()),
                    parameters, true, 65536L);
        }
        assertTrue(Files.exists(dir.resolve("split.z01")), "分卷包必须产生 .z01 分片");

        File out = dir.resolve("out-split").toFile();
        assertTrue(ExtractorFactory.getExtractor("split.zip").extract(split.toFile(), out),
                "分卷 ZIP（.z01 + .zip）必须能解压");
        byte[] got = Files.readAllBytes(out.toPath().resolve("big.bin"));
        assertTrue(java.util.Arrays.equals(payload, got), "分卷解压内容必须逐字节一致（长度 " + got.length + "）");
    }

    @Test
    void aesEncryptedZipExtractsWithPassword(@TempDir Path dir) throws Exception {
        Path zip = encryptedZip(dir, "aes.zip", EncryptionMethod.AES, "pwd123");
        Extractor extractor = ExtractorFactory.getExtractor("aes.zip");
        File out = dir.resolve("out-aes").toFile();
        assertTrue(((Zip4jExtractor) extractor).extract(zip.toFile(), out, "pwd123"),
                "WinZip AES 加密包给出正确口令必须解压成功");
        assertEquals("top-secret", Files.readString(out.toPath().resolve("secret.txt")));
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
    void corruptZipReturnsFalseWithoutThrow(@TempDir Path dir) throws Exception {
        Path bad = dir.resolve("bad.zip");
        Files.writeString(bad, "not-a-zip-at-all");
        File out = dir.resolve("out-bad").toFile();
        assertFalse(ExtractorFactory.getExtractor("bad.zip").extract(bad.toFile(), out),
                "非 ZIP 内容的 .zip 必须返回 false，不得抛异常");
    }

    private static Path encryptedZip(Path dir, String name, EncryptionMethod method, String password)
            throws Exception {
        Path source = dir.resolve("secret.txt");
        Files.writeString(source, "top-secret");
        Path zip = dir.resolve(name);
        ZipParameters parameters = new ZipParameters();
        parameters.setEncryptFiles(true);
        parameters.setEncryptionMethod(method);
        if (method == EncryptionMethod.AES) {
            parameters.setAesKeyStrength(AesKeyStrength.KEY_STRENGTH_256);
        }
        try (net.lingala.zip4j.ZipFile zipFile = new net.lingala.zip4j.ZipFile(zip.toFile(), password.toCharArray())) {
            zipFile.addFile(source.toFile(), parameters);
        }
        return zip;
    }
}
