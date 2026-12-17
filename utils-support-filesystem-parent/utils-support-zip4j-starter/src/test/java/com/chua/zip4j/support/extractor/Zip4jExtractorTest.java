package com.chua.zip4j.support.extractor;

import com.chua.common.support.network.download.extractor.Extractor;
import com.chua.common.support.network.download.extractor.ExtractorFactory;
import net.lingala.zip4j.model.ZipParameters;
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
}
