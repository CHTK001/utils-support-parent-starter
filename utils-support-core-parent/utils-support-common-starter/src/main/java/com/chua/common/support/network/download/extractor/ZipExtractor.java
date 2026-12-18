package com.chua.common.support.network.download.extractor;

import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * ZIP 压缩文件提取器（JDK 实现，支持未加密 ZIP）
 *
 * <p>本类是 {@link Extractor} SPI 的 {@code zip} 实现，**只依赖 JDK**（{@link ZipFile}）：
 * 上层不需要为「解压普通 ZIP」引入任何三方压缩库。解压前对所有条目做 Zip Slip 路径逃逸校验，
 * 任一条目越界则整体拒绝解压；条目数超过上限按 zip 炸弹拒绝。</p>
 *
 * <p><b>加密 ZIP 不在本类能力范围内</b>：{@code java.util.zip} 没有口令 API（既不能解 ZipCrypto
 * 也不能解 WinZip AES），遇到加密条目会抛 {@link ZipException} 并返回 {@code false}。
 * 需要密码解压时引入 {@code utils-support-zip4j-starter}（SPI 名 {@code zip4j}、
 * {@code order = 100}）；本类显式声明 {@code order = 0}，**优先级永远低于 zip4j 实现**，
 * {@link ExtractorFactory} 按 order 降序遍历候选，因此引入 zip4j 模块后调用方零改动即优先走它。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi(value = "zip", order = 0)
public class ZipExtractor implements Extractor {

    /**
     * 单个 ZIP 允许的最大条目数（防 zip 炸弹；与监控侧既有阈值一致）。
     */
    private static final int MAX_ENTRIES = 5000;

    /**
     * 条目拷贝缓冲大小。
     */
    private static final int BUFFER_SIZE = 8192;

    /**
     * 获取支持的扩展名列表
     *
     * @return 支持的扩展名数组，仅包含 ".zip"
     */
    @Override
    public String[] supportedExtensions() {
        return new String[]{".zip"};
    }

    /**
     * 从源 ZIP 文件中提取内容到目标目录
     *
     * @param sourceFile 源 ZIP 文件对象
     * @param targetDir  目标解压目录对象
     * @return 如果解压成功返回 true，否则返回 false
     */
    @Override
    public boolean extract(File sourceFile, File targetDir) {
        if (sourceFile == null || !sourceFile.exists()) {
            log.error("源文件不存在：{}", sourceFile);
            return false;
        }
        if (targetDir == null) {
            log.error("目标目录为空：{}", sourceFile.getName());
            return false;
        }

        Path targetPath = Paths.get(targetDir.getAbsolutePath()).normalize();
        try {
            Files.createDirectories(targetPath);
        } catch (IOException e) {
            log.error("创建目标目录失败：{}", targetDir, e);
            return false;
        }

        try (ZipFile zipFile = new ZipFile(sourceFile)) {
            List<ZipEntry> entries = new ArrayList<>();
            Enumeration<? extends ZipEntry> enumeration = zipFile.entries();
            while (enumeration.hasMoreElements()) {
                if (entries.size() >= MAX_ENTRIES) {
                    log.error("ZIP 条目数超过上限 {}，拒绝解压：{}", MAX_ENTRIES, sourceFile.getName());
                    return false;
                }
                entries.add(enumeration.nextElement());
            }

            // Zip Slip 校验：任一条目解析路径越出目标目录，整体拒绝（解压前拦截）
            for (ZipEntry entry : entries) {
                if (entry.isDirectory()) {
                    continue;
                }
                Path entryPath = targetPath.resolve(entry.getName()).normalize();
                if (!entryPath.startsWith(targetPath)) {
                    log.error("ZIP 条目路径越出目标目录，拒绝解压：{} -> {}", entry.getName(), entryPath);
                    return false;
                }
            }

            for (ZipEntry entry : entries) {
                Path entryPath = targetPath.resolve(entry.getName()).normalize();
                if (entry.isDirectory()) {
                    Files.createDirectories(entryPath);
                    continue;
                }
                Path parent = entryPath.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                try (InputStream in = zipFile.getInputStream(entry);
                     OutputStream out = Files.newOutputStream(entryPath)) {
                    byte[] buffer = new byte[BUFFER_SIZE];
                    int len;
                    while ((len = in.read(buffer)) != -1) {
                        out.write(buffer, 0, len);
                    }
                }
            }

            log.info("ZIP 解压完成：{} -> {}", sourceFile.getName(), targetDir.getAbsolutePath());
            return true;
        } catch (ZipException e) {
            log.error("ZIP 解压失败（可能已加密或使用不支持的编码；JDK 实现不支持密码，"
                    + "需要解密请引入 utils-support-zip4j-starter）：{}", sourceFile.getName(), e);
            return false;
        } catch (IOException e) {
            log.error("ZIP 解压失败：{}", sourceFile.getName(), e);
            return false;
        }
    }
}
